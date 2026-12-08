package com.chat.server.network;

import com.chat.client.network.HttpUploadClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class HttpFileServerIntegrationTest {

    @Test
    void sanitizesVietnameseAndUnsafeFileNames() {
        assertEquals("Bao_cao_Dang_Nghia.pdf", HttpFileServer.sanitizeFileName("Báo cáo Đặng Nghĩa.pdf"));
        assertEquals("secret.txt", HttpFileServer.sanitizeFileName("../../secret.txt"));
        assertEquals("secret.txt", HttpFileServer.sanitizeFileName("..\\..\\secret.txt"));
        String encoded = URLEncoder.encode("Báo cáo Đặng Nghĩa.pdf", StandardCharsets.UTF_8);
        assertEquals("Bao_cao_Dang_Nghia.pdf", HttpFileServer.sanitizeFileName(encoded));
        assertEquals("unknown_file", HttpFileServer.sanitizeFileName("   "));
        assertEquals("unknown_file", HttpFileServer.sanitizeFileName(null));
    }

    @Test
    @Timeout(10)
    void uploadsAndDownloadsVietnameseFileAndUsesLanHostHeader(@TempDir Path uploadDir, @TempDir Path clientDir)
            throws Exception {
        try (var server = new HttpFileServer("0.0.0.0", 0, uploadDir)) {
            server.start();
            int port = server.getPort();
            assertTrue(port > 0);

            String expectedContent = "Nội dung tiếng Việt UTF-8 123";
            Path sourceFile = clientDir.resolve("Báo cáo Nghĩa.txt");
            Files.writeString(sourceFile, expectedContent, StandardCharsets.UTF_8);

            String uploadedUrl = HttpUploadClient.uploadFile(
                    sourceFile.toFile(), "http://127.0.0.1:" + port + "/upload");
            assertNotNull(uploadedUrl);
            assertTrue(uploadedUrl.endsWith("_Bao_cao_Nghia.txt"), "Unexpected URL: " + uploadedUrl);

            String fileName = uploadedUrl.substring(uploadedUrl.indexOf("/files/") + 7);
            HttpClient http = HttpClient.newHttpClient();
            HttpResponse<String> getResponse = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/files/" + fileName)).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, getResponse.statusCode());
            assertEquals(expectedContent, getResponse.body());

            // Verify LAN Host header is reflected in returned URL instead of localhost
            try (Socket raw = new Socket("127.0.0.1", port)) {
                byte[] payload = "hello".getBytes(StandardCharsets.UTF_8);
                String req = "POST /upload HTTP/1.1\r\n"
                        + "Host: 192.168.1.50:" + port + "\r\n"
                        + "X-File-Name: lan_test.txt\r\n"
                        + "Content-Length: " + payload.length + "\r\n"
                        + "Connection: close\r\n\r\n";
                OutputStream os = raw.getOutputStream();
                os.write(req.getBytes(StandardCharsets.US_ASCII));
                os.write(payload);
                os.flush();

                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(raw.getInputStream(), StandardCharsets.UTF_8));
                String statusLine = reader.readLine();
                assertNotNull(statusLine);
                assertTrue(statusLine.contains("200"), statusLine);
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) {
                    // skip headers
                }
                String body = reader.readLine();
                assertNotNull(body);
                assertTrue(body.startsWith("http://192.168.1.50:" + port + "/files/"), body);
                assertTrue(body.endsWith("_lan_test.txt"), body);
            }
        }
    }

    @Test
    @Timeout(10)
    void blocksPathTraversalOnDownload(@TempDir Path uploadDir) throws Exception {
        try (var server = new HttpFileServer("127.0.0.1", 0, uploadDir)) {
            server.start();
            HttpClient http = HttpClient.newHttpClient();
            HttpResponse<String> resp = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + "/files/..%2Fpom.xml"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertTrue(resp.statusCode() == 403 || resp.statusCode() == 404,
                    "Unexpected status code: " + resp.statusCode());
        }
    }
}
