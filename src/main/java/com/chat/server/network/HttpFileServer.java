package com.chat.server.network;

import com.chat.common.protocol.LanMulticast;
import com.chat.common.protocol.NetworkConstants;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public class HttpFileServer implements AutoCloseable {
    private static final String UPLOAD_DIR = "server_files";
    private static final List<String> VIRTUAL_INTERFACE_MARKERS = List.of(
            "vmware", "vmnet", "virtualbox", "vbox", "hyper-v", "vethernet",
            "wsl", "docker", "tailscale", "zerotier", "tap", "tun"
    );

    private final String bindHost;
    private final String publicHost;
    private final int port;
    private final Path uploadDir;
    private int boundPort;
    private HttpServer server;

    public HttpFileServer() {
        this(NetworkConstants.DEFAULT_HOST, NetworkConstants.HTTP_FILE_PORT, Path.of(UPLOAD_DIR));
    }

    public HttpFileServer(String host, int port) {
        this(host, port, Path.of(UPLOAD_DIR));
    }

    public HttpFileServer(String host, int port, Path uploadDir) {
        String normalized = (host == null || host.isBlank()) ? NetworkConstants.DEFAULT_HOST : host.trim();
        this.bindHost = normalized;
        this.publicHost = isLoopbackOrWildcard(normalized)
                ? NetworkConstants.DEFAULT_CLIENT_HOST
                : normalized;
        this.port = port < 0 ? NetworkConstants.HTTP_FILE_PORT : port;
        this.uploadDir = (uploadDir == null ? Path.of(UPLOAD_DIR) : uploadDir).toAbsolutePath().normalize();
    }

    public void start() throws IOException {
        Files.createDirectories(uploadDir);
        InetSocketAddress bindAddress = (NetworkConstants.DEFAULT_HOST.equals(bindHost) || "::".equals(bindHost))
                ? new InetSocketAddress(port)
                : new InetSocketAddress(bindHost, port);
        server = HttpServer.create(bindAddress, 0);
        boundPort = server.getAddress().getPort();
        server.createContext("/upload", new UploadHandler(publicHost, boundPort, uploadDir));
        server.createContext("/files/", new StaticFileHandler(uploadDir));
        server.start();
        System.out.println("HTTP File Server started on " + bindHost + ":" + boundPort);
    }

    public int getPort() {
        return boundPort > 0 ? boundPort : port;
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    static String sanitizeFileName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "unknown_file";
        }
        String decoded = safeUrlDecode(rawName);
        int lastSlash = Math.max(decoded.lastIndexOf('/'), decoded.lastIndexOf('\\'));
        if (lastSlash >= 0) {
            decoded = decoded.substring(lastSlash + 1);
        }
        String mapped = decoded.replace('đ', 'd').replace('Đ', 'D');
        String ascii = Normalizer.normalize(mapped, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        String safe = ascii.replaceAll("[^a-zA-Z0-9.\\-_]", "_").replaceAll("^\\.+", "");
        return safe.isBlank() ? "unknown_file" : safe;
    }

    static String resolvePublicHost(HttpExchange exchange, String configuredHost) {
        if (exchange != null) {
            String headerHost = extractHostFromHeader(exchange.getRequestHeaders().getFirst("Host"));
            if (headerHost != null && !isLoopbackOrWildcard(headerHost)) {
                return headerHost;
            }
            InetSocketAddress localAddr = exchange.getLocalAddress();
            if (localAddr != null && localAddr.getAddress() instanceof Inet4Address ipv4
                    && !ipv4.isLoopbackAddress() && !ipv4.isAnyLocalAddress()) {
                return ipv4.getHostAddress();
            }
        }
        if (configuredHost != null && !configuredHost.isBlank() && !isLoopbackOrWildcard(configuredHost)) {
            return configuredHost.trim();
        }
        String lanIp = detectBestLanIpv4();
        return lanIp != null ? lanIp : NetworkConstants.DEFAULT_CLIENT_HOST;
    }

    private static String safeUrlDecode(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ignored) {
            return raw;
        }
    }

    private static String extractHostFromHeader(String hostHeader) {
        if (hostHeader == null || hostHeader.isBlank()) {
            return null;
        }
        String trimmed = hostHeader.trim();
        if (trimmed.startsWith("[")) {
            int close = trimmed.indexOf(']');
            return close > 1 ? trimmed.substring(1, close) : trimmed;
        }
        int firstColon = trimmed.indexOf(':');
        if (firstColon >= 0 && firstColon == trimmed.lastIndexOf(':')) {
            return trimmed.substring(0, firstColon);
        }
        return trimmed;
    }

    private static boolean isLoopbackOrWildcard(String host) {
        if (host == null || host.isBlank()) {
            return true;
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        return "localhost".equals(h)
                || "127.0.0.1".equals(h)
                || "::1".equals(h)
                || "0:0:0:0:0:0:0:1".equals(h)
                || "0.0.0.0".equals(h)
                || "::".equals(h);
    }

    private static String detectBestLanIpv4() {
        try {
            Inet4Address configured = LanMulticast.configuredAddress();
            if (configured != null) {
                return configured.getHostAddress();
            }
            String virtualFallback = null;
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp()) {
                    continue;
                }
                boolean isVirtual = isVirtualInterface(nic);
                for (InterfaceAddress binding : nic.getInterfaceAddresses()) {
                    InetAddress addr = binding.getAddress();
                    if (addr instanceof Inet4Address ipv4 && !ipv4.isLoopbackAddress() && !ipv4.isLinkLocalAddress()) {
                        if (!isVirtual) {
                            return ipv4.getHostAddress();
                        }
                        if (virtualFallback == null) {
                            virtualFallback = ipv4.getHostAddress();
                        }
                    }
                }
            }
            return virtualFallback;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static boolean isVirtualInterface(NetworkInterface nic) {
        if (nic.isVirtual()) {
            return true;
        }
        String combined = (nic.getName() + " " + nic.getDisplayName()).toLowerCase(Locale.ROOT);
        for (String marker : VIRTUAL_INTERFACE_MARKERS) {
            if (combined.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    static class UploadHandler implements HttpHandler {
        private final String configuredHost;
        private final int port;
        private final Path uploadRoot;

        UploadHandler(String configuredHost, int port, Path uploadRoot) {
            this.configuredHost = configuredHost;
            this.port = port;
            this.uploadRoot = uploadRoot.toAbsolutePath().normalize();
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                try {
                    String originalName = exchange.getRequestHeaders().getFirst("X-File-Name");
                    String safeName = sanitizeFileName(originalName);
                    String fileName = UUID.randomUUID().toString().substring(0, 8) + "_" + safeName;
                    Path destination = uploadRoot.resolve(fileName).normalize();
                    if (!destination.startsWith(uploadRoot)) {
                        exchange.sendResponseHeaders(403, -1);
                        return;
                    }

                    try (InputStream is = exchange.getRequestBody()) {
                        Files.copy(is, destination, StandardCopyOption.REPLACE_EXISTING);
                    }

                    String resolvedHost = resolvePublicHost(exchange, configuredHost);
                    String formattedHost = resolvedHost.contains(":") ? "[" + resolvedHost + "]" : resolvedHost;
                    String fileUrl = "http://" + formattedHost + ":" + port + "/files/" + fileName;
                    byte[] response = fileUrl.getBytes(StandardCharsets.UTF_8);

                    exchange.sendResponseHeaders(200, response.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(response);
                    }
                    System.out.println("[HttpServer] File uploaded: " + fileName);
                } catch (Exception e) {
                    e.printStackTrace();
                    exchange.sendResponseHeaders(500, -1);
                }
            } else {
                exchange.sendResponseHeaders(405, -1);
            }
        }
    }

    static class StaticFileHandler implements HttpHandler {
        private final Path uploadRoot;

        StaticFileHandler(Path uploadRoot) {
            this.uploadRoot = uploadRoot.toAbsolutePath().normalize();
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String requestPath = exchange.getRequestURI().getRawPath();
            int prefixIndex = requestPath == null ? -1 : requestPath.indexOf("/files/");
            if (prefixIndex < 0) {
                sendText(exchange, 404, "File not found");
                return;
            }
            String rawRelative = requestPath.substring(prefixIndex + 7);
            String decodedRelative = safeUrlDecode(rawRelative);
            if (decodedRelative.isBlank()) {
                sendText(exchange, 404, "File not found");
                return;
            }

            Path resolved = uploadRoot.resolve(decodedRelative).normalize();
            if (!resolved.startsWith(uploadRoot)) {
                sendText(exchange, 403, "Forbidden");
                return;
            }

            if (Files.exists(resolved) && !Files.isDirectory(resolved)) {
                String contentType = Files.probeContentType(resolved);
                if (contentType == null) {
                    contentType = "application/octet-stream";
                }
                String dispositionType = contentType.startsWith("image/") ? "inline" : "attachment";
                String fileName = resolved.getFileName().toString().replace("\"", "");
                exchange.getResponseHeaders().set("Content-Disposition", dispositionType + "; filename=\"" + fileName + "\"");
                exchange.getResponseHeaders().set("Content-Type", contentType);

                exchange.sendResponseHeaders(200, Files.size(resolved));
                try (OutputStream os = exchange.getResponseBody()) {
                    Files.copy(resolved, os);
                }
            } else {
                sendText(exchange, 404, "File not found");
            }
        }

        private static void sendText(HttpExchange exchange, int status, String message) throws IOException {
            byte[] response = message.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, response.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(response);
            }
        }
    }
}
