package com.chat.loadtest;

import com.chat.server.logging.IpMasker;
import com.chat.server.logging.ServerMetricsSampler;
import com.chat.server.logging.StructuredJsonLogger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Lab 5.3 TCP Echo Server implementing all three textbook concurrency models:
 * 1) SEQUENTIAL        - handles one client at a time on the accept thread (Lab 2.1 base)
 * 2) THREAD_PER_CLIENT - spawns one platform OS thread per client connection (Lab 2.1 extended)
 * 3) VIRTUAL_THREADS   - dispatches each client onto a Java 21 virtual thread (Lab 4.1 / Code PL.6)
 */
public final class EchoServer {

    public enum Mode {
        SEQUENTIAL,
        THREAD_PER_CLIENT,
        VIRTUAL_THREADS;

        public static Mode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return VIRTUAL_THREADS;
            }
            return switch (raw.strip().toLowerCase(Locale.ROOT)) {
                case "sequential", "seq" -> SEQUENTIAL;
                case "thread_per_client", "thread-per-client", "platform", "threaded" -> THREAD_PER_CLIENT;
                case "virtual_threads", "virtual-threads", "virtual", "async" -> VIRTUAL_THREADS;
                default -> throw new IllegalArgumentException("Unknown EchoServer mode: " + raw);
            };
        }
    }

    public record Options(
            String host,
            int port,
            Mode mode,
            int backlog,
            int soTimeoutMs,
            Path jsonLogPath,
            Path metricsOutPath,
            boolean stopOnStdinEof
    ) {
        public static Options parseArgs(String[] args) {
            String host = "127.0.0.1";
            int port = 9000;
            Mode mode = Mode.VIRTUAL_THREADS;
            int backlog = 2048;
            int soTimeoutMs = 10_000;
            Path jsonLogPath = null;
            Path metricsOutPath = null;
            boolean stopOnStdinEof = false;

            if (args != null) {
                for (int i = 0; i < args.length; i++) {
                    String arg = args[i];
                    switch (arg) {
                        case "--host" -> host = requireValue(args, ++i, "--host");
                        case "--port" -> port = Integer.parseInt(requireValue(args, ++i, "--port"));
                        case "--mode" -> mode = Mode.parse(requireValue(args, ++i, "--mode"));
                        case "--backlog" -> backlog = Integer.parseInt(requireValue(args, ++i, "--backlog"));
                        case "--so-timeout-ms" -> soTimeoutMs = Integer.parseInt(requireValue(args, ++i, "--so-timeout-ms"));
                        case "--log-json" -> jsonLogPath = Path.of(requireValue(args, ++i, "--log-json"));
                        case "--metrics-out" -> metricsOutPath = Path.of(requireValue(args, ++i, "--metrics-out"));
                        case "--stop-on-stdin-eof" -> stopOnStdinEof = true;
                        default -> throw new IllegalArgumentException("Unknown argument: " + arg);
                    }
                }
            }
            return new Options(host, port, mode, Math.max(50, backlog), Math.max(0, soTimeoutMs),
                    jsonLogPath, metricsOutPath, stopOnStdinEof);
        }

        private static String requireValue(String[] args, int index, String flag) {
            if (index >= args.length) {
                throw new IllegalArgumentException("Missing value for " + flag);
            }
            return args[index];
        }
    }

    public static void main(String[] args) throws Exception {
        Options options = Options.parseArgs(args);
        try (RunningEchoServer server = start(options)) {
            Runtime.getRuntime().addShutdownHook(new Thread(server::close, "echo-server-shutdown"));
            System.out.println("SERVER_READY port=" + server.getPort() + " mode=" + options.mode().name());
            System.out.flush();

            if (options.stopOnStdinEof()) {
                Thread stdinWatcher = new Thread(() -> {
                    try {
                        while (System.in.read() != -1) {
                            // wait until parent process closes stdin
                        }
                    } catch (IOException ignored) {
                    } finally {
                        server.close();
                    }
                }, "echo-stdin-eof-watcher");
                stdinWatcher.setDaemon(true);
                stdinWatcher.start();
            }

            server.awaitAcceptLoop();
        }
    }

    public static RunningEchoServer start(Options options) throws IOException {
        InetAddress bindAddress = InetAddress.getByName(options.host());
        ServerSocket serverSocket = new ServerSocket(options.port(), options.backlog(), bindAddress);
        serverSocket.setReuseAddress(true);

        StructuredJsonLogger logger = options.jsonLogPath() == null
                ? null
                : new StructuredJsonLogger(options.jsonLogPath(), options.mode().name());
        ServerMetricsSampler sampler = (options.metricsOutPath() == null && logger == null)
                ? null
                : new ServerMetricsSampler(logger, options.metricsOutPath(), options.mode().name(), 100L);

        ExecutorService virtualPool = options.mode() == Mode.VIRTUAL_THREADS
                ? Executors.newVirtualThreadPerTaskExecutor()
                : null;

        RunningEchoServer running = new RunningEchoServer(
                serverSocket,
                options,
                virtualPool,
                logger,
                sampler
        );
        if (logger != null) {
            logger.logEvent("ECHO_SERVER_STARTED", "server", options.host(), 0L,
                    "port=" + running.getPort() + ",mode=" + options.mode().name());
        }
        running.startAcceptLoop();
        return running;
    }

    public static final class RunningEchoServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final Options options;
        private final ExecutorService virtualPool;
        private final StructuredJsonLogger logger;
        private final ServerMetricsSampler sampler;
        private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
        private final Set<Thread> platformWorkers = ConcurrentHashMap.newKeySet();
        private final AtomicLong connectionSeq = new AtomicLong(0);
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final java.util.concurrent.CountDownLatch closeDone = new java.util.concurrent.CountDownLatch(1);
        private final Thread acceptThread;

        private RunningEchoServer(
                ServerSocket serverSocket,
                Options options,
                ExecutorService virtualPool,
                StructuredJsonLogger logger,
                ServerMetricsSampler sampler
        ) {
            this.serverSocket = serverSocket;
            this.options = options;
            this.virtualPool = virtualPool;
            this.logger = logger;
            this.sampler = sampler;
            this.acceptThread = Thread.ofPlatform()
                    .name("echo-accept-" + options.mode().name().toLowerCase(Locale.ROOT))
                    .priority(Thread.MAX_PRIORITY)
                    .unstarted(this::acceptLoop);
        }

        private void startAcceptLoop() {
            acceptThread.start();
        }

        public int getPort() {
            return serverSocket.getLocalPort();
        }

        public Mode getMode() {
            return options.mode();
        }

        public void awaitAcceptLoop() throws InterruptedException {
            acceptThread.join();
        }

        private void acceptLoop() {
            while (!closed.get() && !serverSocket.isClosed()) {
                try {
                    Socket socket = serverSocket.accept();
                    long id = connectionSeq.incrementAndGet();
                    switch (options.mode()) {
                        case SEQUENTIAL -> handleClient(socket, id);
                        case THREAD_PER_CLIENT -> dispatchPlatformThread(socket, id);
                        case VIRTUAL_THREADS -> dispatchVirtualThread(socket, id);
                    }
                } catch (SocketException e) {
                    if (closed.get() || serverSocket.isClosed()) {
                        break;
                    }
                    logError("server", "0.0.0.0", "ACCEPT_ERROR: " + e.getMessage());
                } catch (IOException e) {
                    if (!closed.get()) {
                        logError("server", "0.0.0.0", "ACCEPT_IO_ERROR: " + e.getMessage());
                    }
                }
            }
        }

        private void dispatchPlatformThread(Socket socket, long id) {
            try {
                Thread worker = Thread.ofPlatform()
                        .name("echo-platform-worker-" + id)
                        .unstarted(() -> {
                            try {
                                handleClient(socket, id);
                            } finally {
                                platformWorkers.remove(Thread.currentThread());
                            }
                        });
                platformWorkers.add(worker);
                worker.start();
            } catch (OutOfMemoryError | RuntimeException e) {
                logError("conn-" + id, remoteIp(socket), "THREAD_SPAWN_FAILED: " + e.getMessage());
                closeQuietly(socket);
            }
        }

        private void dispatchVirtualThread(Socket socket, long id) {
            try {
                virtualPool.execute(() -> handleClient(socket, id));
            } catch (RuntimeException e) {
                logError("conn-" + id, remoteIp(socket), "VTHREAD_REJECTED: " + e.getMessage());
                closeQuietly(socket);
            }
        }

        private void handleClient(Socket socket, long id) {
            String connId = "conn-" + id;
            String rawIp = remoteIp(socket);
            activeSockets.add(socket);
            if (sampler != null) {
                sampler.onConnectionOpened();
            }
            if (logger != null) {
                logger.logEvent("CLIENT_CONNECTED", connId, rawIp, 0L, options.mode().name());
            }

            try (socket) {
                socket.setTcpNoDelay(true);
                if (options.soTimeoutMs() > 0) {
                    socket.setSoTimeout(options.soTimeoutMs());
                }
                try (BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter out = new PrintWriter(
                             new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

                    String line;
                    while (!closed.get() && (line = in.readLine()) != null) {
                        long startNs = System.nanoTime();
                        if ("exit".equalsIgnoreCase(line) || "quit".equalsIgnoreCase(line)) {
                            break;
                        }
                        String response = line.toUpperCase(Locale.ROOT);
                        out.println(response);
                        if (out.checkError()) {
                            logError(connId, rawIp, "WRITE_ERROR");
                            break;
                        }
                        long micros = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - startNs);
                        if (logger != null) {
                            logger.logEvent("ECHO_MSG", connId, rawIp, micros, "len=" + line.length());
                        }
                    }
                }
            } catch (SocketTimeoutException e) {
                logError(connId, rawIp, "READ_TIMEOUT: " + e.getMessage());
            } catch (IOException e) {
                if (!closed.get()) {
                    logError(connId, rawIp, "CLIENT_IO_ERROR: " + e.getMessage());
                }
            } finally {
                activeSockets.remove(socket);
                if (sampler != null) {
                    sampler.onConnectionClosed();
                }
                if (logger != null) {
                    logger.logEvent("CLIENT_DISCONNECTED", connId, rawIp, 0L, null);
                }
            }
        }

        private void logError(String connId, String rawIp, String detail) {
            if (logger != null) {
                logger.logEvent("CLIENT_ERROR", connId, rawIp, 0L, IpMasker.maskSensitiveText(detail));
            }
        }

        private static String remoteIp(Socket socket) {
            return socket != null && socket.getInetAddress() != null
                    ? socket.getInetAddress().getHostAddress()
                    : "unknown";
        }

        private static void closeQuietly(Socket socket) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                try {
                    closeDone.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            try {
                try {
                    serverSocket.close();
                } catch (IOException ignored) {
                }
                for (Socket s : activeSockets) {
                    closeQuietly(s);
                }
                if (virtualPool != null) {
                    virtualPool.shutdownNow();
                    try {
                        virtualPool.awaitTermination(3, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                for (Thread worker : platformWorkers) {
                    try {
                        worker.join(200L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                try {
                    acceptThread.join(2000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (sampler != null) {
                    sampler.close();
                }
                if (logger != null) {
                    logger.logEvent("ECHO_SERVER_STOPPED", "server", options.host(), 0L, options.mode().name());
                    logger.close();
                }
            } finally {
                closeDone.countDown();
            }
        }
    }
}
