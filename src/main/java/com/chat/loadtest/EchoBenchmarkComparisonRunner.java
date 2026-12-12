package com.chat.loadtest;

import com.chat.server.logging.IpMasker;
import com.chat.server.logging.ServerMetricsSampler;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Lab 5.3 controlled 3-version TCP Echo Server benchmark runner:
 * Compares SEQUENTIAL vs THREAD_PER_CLIENT vs VIRTUAL_THREADS across 100 / 500 / 1,000 concurrent clients
 * in isolated child server JVMs so CPU, Heap, and Platform Thread metrics reflect only the server process.
 */
public final class EchoBenchmarkComparisonRunner {

    private static final int[] CLIENT_TIERS = {100, 500, 1000};
    private static final int MESSAGES_PER_CLIENT = 10;
    private static final long INTERVAL_MS = 100L;
    private static final long HOLD_MS = 2000L;
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int READ_TIMEOUT_MS = 2000;
    private static final double RAMP_UP_MS_PER_CLIENT = 1.0;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public static void main(String[] args) throws Exception {
        Path logsDir = Path.of("logs");
        Path benchmarksDir = Path.of("docs", "benchmarks");
        Files.createDirectories(logsDir);
        Files.createDirectories(benchmarksDir);

        EchoServer.Mode[] modes = {
                EchoServer.Mode.SEQUENTIAL,
                EchoServer.Mode.THREAD_PER_CLIENT,
                EchoServer.Mode.VIRTUAL_THREADS
        };

        List<LoadTestResult> allRuns = new ArrayList<>();
        for (EchoServer.Mode mode : modes) {
            for (int clients : CLIENT_TIERS) {
                System.out.printf("%n=== Running EchoServer [%s] with %d concurrent TCP clients ===%n",
                        mode.name(), clients);
                LoadTestResult result = runSingleScenario(mode, clients, logsDir);
                allRuns.add(result);
                LoadTestRunner.printConsoleSummary(result);
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generatedAt", Instant.now().toString());
        payload.put("environment", buildEnvironmentInfo());
        payload.put("scenario", Map.of(
                "protocol", "TCP UTF-8 line-based Echo (toUpperCase)",
                "modes", List.of("SEQUENTIAL", "THREAD_PER_CLIENT", "VIRTUAL_THREADS"),
                "clientTiers", CLIENT_TIERS,
                "messagesPerClient", MESSAGES_PER_CLIENT,
                "messageIntervalMs", INTERVAL_MS,
                "sessionHoldMs", HOLD_MS,
                "connectTimeoutMs", CONNECT_TIMEOUT_MS,
                "readTimeoutMs", READ_TIMEOUT_MS,
                "rampUpMsPerClient", RAMP_UP_MS_PER_CLIENT
        ));
        payload.put("runs", allRuns);

        Path summaryPath = benchmarksDir.resolve("echo-benchmark-summary.json");
        LoadTestRunner.writeResultJson(summaryPath, payload);

        Path sampleLogPath = benchmarksDir.resolve("echo-server-events-masked.jsonl");
        exportMaskedSampleEvents(
                logsDir.resolve("echo-sequential-1000.jsonl"),
                logsDir.resolve("echo-thread_per_client-1000.jsonl"),
                logsDir.resolve("echo-virtual_threads-1000.jsonl"),
                sampleLogPath
        );

        printMarkdownComparison(allRuns);
        System.out.println("\nSaved Echo benchmark summary to: " + summaryPath.toAbsolutePath());
        System.out.println("Saved masked Echo JSONL sample to: " + sampleLogPath.toAbsolutePath());
    }

    private static LoadTestResult runSingleScenario(
            EchoServer.Mode mode,
            int clients,
            Path logsDir
    ) throws Exception {
        String tag = mode.name().toLowerCase(Locale.ROOT) + "-" + clients;
        Path serverLogPath = logsDir.resolve("echo-" + tag + ".jsonl");
        Path serverMetricsPath = logsDir.resolve("echo-metrics-" + tag + ".json");
        Path loadResultPath = logsDir.resolve("echo-loadtest-" + tag + ".json");

        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = resolveClasspath();

        List<String> cmd = List.of(
                javaBin,
                "-Xmx512m",
                "-cp", classpath,
                "com.chat.loadtest.EchoServer",
                "--host", "127.0.0.1",
                "--port", "0",
                "--mode", mode.name().toLowerCase(Locale.ROOT),
                "--backlog", "2048",
                "--so-timeout-ms", "5000",
                "--stop-on-stdin-eof",
                "--log-json", serverLogPath.toString(),
                "--metrics-out", serverMetricsPath.toString()
        );

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process serverProcess = pb.start();

        int boundPort = -1;
        StringBuilder startupLog = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(serverProcess.getInputStream(), StandardCharsets.UTF_8))) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (System.nanoTime() < deadline) {
                String line = reader.readLine();
                if (line == null) {
                    break;
                }
                startupLog.append(line).append('\n');
                if (line.startsWith("SERVER_READY ")) {
                    boundPort = extractPort(line);
                    break;
                }
            }

            if (boundPort <= 0) {
                throw new IllegalStateException("EchoServer failed to become ready for " + tag
                        + ". Output:\n" + startupLog);
            }

            Thread drainThread = new Thread(() -> {
                try {
                    while (reader.readLine() != null) {
                        // keep child stdout drained
                    }
                } catch (IOException ignored) {
                }
            }, "echo-stdout-drain-" + tag);
            drainThread.setDaemon(true);
            drainThread.start();

            EchoLoadTestRunner.Config loadConfig = new EchoLoadTestRunner.Config(
                    "127.0.0.1",
                    boundPort,
                    clients,
                    MESSAGES_PER_CLIENT,
                    INTERVAL_MS,
                    HOLD_MS,
                    CONNECT_TIMEOUT_MS,
                    READ_TIMEOUT_MS,
                    RAMP_UP_MS_PER_CLIENT,
                    mode.name()
            );

            LoadTestResult result = EchoLoadTestRunner.run(loadConfig);

            // Signal graceful shutdown via stdin EOF so server writes final metrics JSON & flushes logs
            serverProcess.getOutputStream().close();
            if (!serverProcess.waitFor(10, TimeUnit.SECONDS)) {
                serverProcess.destroyForcibly();
                serverProcess.waitFor(3, TimeUnit.SECONDS);
            }
            drainThread.join(1000L);

            if (Files.exists(serverMetricsPath)) {
                String metricsJson = Files.readString(serverMetricsPath, StandardCharsets.UTF_8);
                ServerMetricsSampler.Summary summary = GSON.fromJson(metricsJson, ServerMetricsSampler.Summary.class);
                result.attachServerMetrics(summary);
            }
            LoadTestRunner.writeResultJson(loadResultPath, result);
            return result;
        } finally {
            if (serverProcess.isAlive()) {
                serverProcess.destroyForcibly();
            }
        }
    }

    private static String resolveClasspath() {
        ClassLoader cl = EchoBenchmarkComparisonRunner.class.getClassLoader();
        if (cl instanceof URLClassLoader ucl) {
            List<String> entries = new ArrayList<>();
            for (URL url : ucl.getURLs()) {
                try {
                    entries.add(Path.of(url.toURI()).toString());
                } catch (Exception ignored) {
                }
            }
            if (!entries.isEmpty()) {
                return String.join(File.pathSeparator, entries);
            }
        }
        return System.getProperty("java.class.path");
    }

    private static int extractPort(String readyLine) {
        for (String token : readyLine.split("\\s+")) {
            if (token.startsWith("port=")) {
                return Integer.parseInt(token.substring("port=".length()));
            }
        }
        return -1;
    }

    private static void exportMaskedSampleEvents(
            Path sequentialLog,
            Path threadPerClientLog,
            Path virtualLog,
            Path outPath
    ) throws IOException {
        List<String> sample = new ArrayList<>();
        collectRepresentativeLines(sequentialLog, sample, 30);
        collectRepresentativeLines(threadPerClientLog, sample, 30);
        collectRepresentativeLines(virtualLog, sample, 30);
        Files.write(outPath, sample, StandardCharsets.UTF_8);
    }

    private static void collectRepresentativeLines(Path source, List<String> out, int limit) throws IOException {
        if (!Files.exists(source)) {
            return;
        }
        List<String> lines = Files.readAllLines(source, StandardCharsets.UTF_8);
        int added = 0;
        int metaCount = 0;
        int errorCount = 0;
        for (String line : lines) {
            if (added >= limit) break;
            if ((line.contains("ECHO_SERVER_") || line.contains("METRICS_SNAPSHOT")) && metaCount < 10) {
                out.add(IpMasker.maskSensitiveText(line));
                metaCount++;
                added++;
            } else if (line.contains("ERROR") && errorCount < 10) {
                out.add(IpMasker.maskSensitiveText(line));
                errorCount++;
                added++;
            }
        }
        for (String line : lines) {
            if (added >= limit) break;
            if (!line.contains("METRICS_SNAPSHOT") && !line.contains("ECHO_SERVER_") && !line.contains("ERROR")) {
                out.add(IpMasker.maskSensitiveText(line));
                added++;
            }
        }
    }

    private static Map<String, Object> buildEnvironmentInfo() {
        Map<String, Object> env = new LinkedHashMap<>();
        env.put("osName", System.getProperty("os.name"));
        env.put("osArch", System.getProperty("os.arch"));
        env.put("javaVersion", System.getProperty("java.version"));
        env.put("javaVendor", System.getProperty("java.vendor"));
        env.put("availableProcessors", Runtime.getRuntime().availableProcessors());
        return env;
    }

    private static void printMarkdownComparison(List<LoadTestResult> runs) {
        System.out.println("\n=== BẢNG SO SÁNH 3 PHIÊN BẢN ECHO SERVER (LAB 5.3) ===");
        System.out.println("| Phiên bản Echo Server | Clients | Ok/Total | Lỗi Client (%) | Lỗi Msg (%) | Thông lượng (msg/s) | p50 (ms) | p95 (ms) | p99 (ms) | CPU Avg/Peak (%) | Heap Avg/Peak (MB) | Peak Platform Threads |");
        System.out.println("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|");
        for (LoadTestResult r : runs) {
            System.out.printf(
                    "| %s | %d | %d/%d | %.2f | %.2f | %.1f | %.2f | %.2f | %.2f | %.1f / %.1f | %.1f / %.1f | %d |%n",
                    r.getExecutorLabel(),
                    r.getTargetClients(),
                    r.getCompletedClients(),
                    r.getTargetClients(),
                    r.getClientErrorRatePct(),
                    r.getOverallOperationErrorRatePct(),
                    r.getThroughputMsgPerSec(),
                    r.getP50Ms(),
                    r.getP95Ms(),
                    r.getP99Ms(),
                    r.getServerCpuAvgPct(),
                    r.getServerCpuPeakPct(),
                    r.getServerHeapAvgMb(),
                    r.getServerHeapPeakMb(),
                    r.getServerPlatformThreadsPeak()
            );
        }
    }
}
