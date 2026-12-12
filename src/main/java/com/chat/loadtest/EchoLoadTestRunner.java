package com.chat.loadtest;

import com.chat.server.logging.IpMasker;

import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Multi-client load generator for Lab 5.3 TCP Echo Server benchmarks (100 / 500 / 1,000 clients).
 */
public final class EchoLoadTestRunner {

    public record Config(
            String host,
            int port,
            int clients,
            int messagesPerClient,
            long intervalMs,
            long holdMs,
            int connectTimeoutMs,
            int readTimeoutMs,
            double rampUpMsPerClient,
            String modeLabel
    ) {
    }

    public static LoadTestResult run(Config config) throws InterruptedException {
        AtomicInteger connectedClients = new AtomicInteger(0);
        AtomicInteger completedClients = new AtomicInteger(0);
        AtomicInteger failedClients = new AtomicInteger(0);
        AtomicLong totalSent = new AtomicLong(0);
        AtomicLong totalAcked = new AtomicLong(0);
        Queue<Long> rttSamplesNanos = new ConcurrentLinkedQueue<>();
        ConcurrentHashMap<String, AtomicLong> errorCounts = new ConcurrentHashMap<>();

        CountDownLatch doneLatch = new CountDownLatch(config.clients());
        long suiteStartNs = System.nanoTime();
        long rampWindowNs = Math.round(config.clients() * Math.max(0.0, config.rampUpMsPerClient()) * 1_000_000.0);

        try (ExecutorService clientPool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < config.clients(); i++) {
                final int clientIndex = i;
                clientPool.execute(() -> {
                    try {
                        if (rampWindowNs > 0 && config.clients() > 1) {
                            long staggerNs = (rampWindowNs * clientIndex) / config.clients();
                            long waitNs = (suiteStartNs + staggerNs) - System.nanoTime();
                            if (waitNs > 1_000_000L) {
                                TimeUnit.NANOSECONDS.sleep(waitNs);
                            }
                        }
                        runSingleClient(clientIndex, config, connectedClients, completedClients,
                                failedClients, totalSent, totalAcked, rttSamplesNanos, errorCounts);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        failedClients.incrementAndGet();
                        incrementError(errorCounts, "INTERRUPTED");
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }

            long maxWaitMs = Math.max(15_000L,
                    Math.round(config.clients() * Math.max(1.0, config.rampUpMsPerClient()))
                            + config.connectTimeoutMs()
                            + config.holdMs()
                            + ((long) config.messagesPerClient() * (config.intervalMs() + config.readTimeoutMs()))
                            + 10_000L);
            doneLatch.await(maxWaitMs, TimeUnit.MILLISECONDS);
        }

        long durationNs = Math.max(1L, System.nanoTime() - suiteStartNs);
        long durationMs = TimeUnit.NANOSECONDS.toMillis(durationNs);
        double durationSec = durationNs / 1_000_000_000.0;

        long[] rtts = new long[rttSamplesNanos.size()];
        int idx = 0;
        for (Long sample : rttSamplesNanos) {
            if (sample != null && idx < rtts.length) {
                rtts[idx++] = sample;
            }
        }
        LatencyStats latencyStats = LatencyStats.fromNanos(rtts);

        long expectedMessages = (long) config.clients() * config.messagesPerClient();
        long acked = totalAcked.get();
        long failedMessages = Math.max(0L, expectedMessages - acked);
        double clientErrorRatePct = config.clients() > 0
                ? (failedClients.get() * 100.0) / config.clients()
                : 0.0;
        double overallOpErrorRatePct = expectedMessages > 0
                ? (failedMessages * 100.0) / expectedMessages
                : 0.0;
        double throughput = durationSec > 0.0 ? (acked / durationSec) : 0.0;

        Map<String, Long> breakdown = new TreeMap<>();
        errorCounts.forEach((k, v) -> breakdown.put(k, v.get()));

        return new LoadTestResult(
                config.modeLabel(),
                IpMasker.maskIp(config.host()),
                config.port(),
                config.clients(),
                config.messagesPerClient(),
                expectedMessages,
                config.holdMs(),
                config.readTimeoutMs(),
                Instant.now().toString(),
                connectedClients.get(),
                completedClients.get(),
                failedClients.get(),
                clientErrorRatePct,
                totalSent.get(),
                acked,
                failedMessages,
                overallOpErrorRatePct,
                durationMs,
                throughput,
                latencyStats,
                breakdown
        );
    }

    private static void runSingleClient(
            int clientIndex,
            Config config,
            AtomicInteger connectedClients,
            AtomicInteger completedClients,
            AtomicInteger failedClients,
            AtomicLong totalSent,
            AtomicLong totalAcked,
            Queue<Long> rttSamplesNanos,
            ConcurrentHashMap<String, AtomicLong> errorCounts
    ) {
        String phase = "CONNECT";
        long sessionStartNs = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(config.host(), config.port()), config.connectTimeoutMs());
            socket.setSoTimeout(config.readTimeoutMs());
            connectedClients.incrementAndGet();

            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(
                         new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

                phase = "ECHO";
                for (int seq = 0; seq < config.messagesPerClient(); seq++) {
                    String payload = "echo-client-" + clientIndex + "-msg-" + seq;
                    String expected = payload.toUpperCase(Locale.ROOT);

                    long sendStartNs = System.nanoTime();
                    out.println(payload);
                    if (out.checkError()) {
                        throw new IOException("Stream write error");
                    }
                    totalSent.incrementAndGet();

                    String reply = in.readLine();
                    long rttNs = System.nanoTime() - sendStartNs;
                    if (reply == null) {
                        throw new EOFException("Server closed connection before echo reply");
                    }
                    if (!expected.equals(reply)) {
                        throw new IOException("Unexpected echo payload");
                    }
                    totalAcked.incrementAndGet();
                    rttSamplesNanos.add(rttNs);

                    if (config.intervalMs() > 0 && seq + 1 < config.messagesPerClient()) {
                        Thread.sleep(config.intervalMs());
                    }
                }

                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sessionStartNs);
                long remainingHoldMs = config.holdMs() - elapsedMs;
                if (remainingHoldMs > 0) {
                    Thread.sleep(remainingHoldMs);
                }
                out.println("exit");
                completedClients.incrementAndGet();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failedClients.incrementAndGet();
            incrementError(errorCounts, "INTERRUPTED");
        } catch (Exception e) {
            failedClients.incrementAndGet();
            incrementError(errorCounts, classifyError(phase, e));
        }
    }

    private static String classifyError(String phase, Throwable e) {
        if (e instanceof SocketTimeoutException) {
            return "CONNECT".equals(phase) ? "CONNECT_TIMEOUT" : "READ_TIMEOUT";
        }
        if (e instanceof ConnectException) {
            return "CONNECT_REFUSED";
        }
        if (e instanceof EOFException) {
            return "SERVER_EOF";
        }
        if (e instanceof SocketException) {
            String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
            if (msg.contains("reset") || msg.contains("aborted")) {
                return "CONNECTION_RESET";
            }
            return "SOCKET_ERROR";
        }
        return phase + "_" + e.getClass().getSimpleName().toUpperCase(Locale.ROOT);
    }

    private static void incrementError(ConcurrentHashMap<String, AtomicLong> errorCounts, String code) {
        errorCounts.computeIfAbsent(code, k -> new AtomicLong(0)).incrementAndGet();
    }
}
