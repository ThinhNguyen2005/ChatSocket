package com.chat.loadtest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EchoServerComparisonTest {

    private static final Pattern RAW_IPV4 = Pattern.compile("(?<!\\d)127\\.0\\.0\\.1(?!\\d)");

    @Test
    void allThreeModesEchoUtf8UppercaseAndMaskLogs(@TempDir Path tempDir) throws Exception {
        for (EchoServer.Mode mode : EchoServer.Mode.values()) {
            Path logFile = tempDir.resolve("echo-" + mode.name().toLowerCase() + ".jsonl");
            Path metricsFile = tempDir.resolve("metrics-" + mode.name().toLowerCase() + ".json");

            EchoServer.Options options = new EchoServer.Options(
                    "127.0.0.1", 0, mode, 128, 3000, logFile, metricsFile, false
            );
            try (EchoServer.RunningEchoServer server = EchoServer.start(options);
                 Socket socket = new Socket("127.0.0.1", server.getPort());
                 BufferedReader in = new BufferedReader(
                         new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(
                         new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

                socket.setSoTimeout(3000);
                out.println("Xin chào lập trình mạng");
                assertEquals("XIN CHÀO LẬP TRÌNH MẠNG", in.readLine(), "UTF-8 echo mismatch for " + mode);
                out.println("exit");
            }

            assertTrue(Files.exists(logFile), "JSON log should be created for " + mode);
            assertTrue(Files.exists(metricsFile), "Metrics summary should be created for " + mode);
            String logText = Files.readString(logFile, StandardCharsets.UTF_8);
            assertTrue(logText.contains("ECHO_MSG"), "JSON log should contain ECHO_MSG event for " + mode);
            assertFalse(RAW_IPV4.matcher(logText).find(), "Raw IPv4 must be masked in JSON log for " + mode);
        }
    }

    @Test
    void sequentialModeBlocksSecondClientUntilFirstDisconnects() throws Exception {
        EchoServer.Options options = new EchoServer.Options(
                "127.0.0.1", 0, EchoServer.Mode.SEQUENTIAL, 64, 3000, null, null, false
        );
        try (EchoServer.RunningEchoServer server = EchoServer.start(options);
             Socket first = new Socket("127.0.0.1", server.getPort());
             BufferedReader firstIn = new BufferedReader(
                     new InputStreamReader(first.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter firstOut = new PrintWriter(
                     new OutputStreamWriter(first.getOutputStream(), StandardCharsets.UTF_8), true)) {

            first.setSoTimeout(3000);
            firstOut.println("first-client");
            assertEquals("FIRST-CLIENT", firstIn.readLine());

            // Keep first client connected; second client must time out waiting for echo
            try (Socket second = new Socket("127.0.0.1", server.getPort());
                 BufferedReader secondIn = new BufferedReader(
                         new InputStreamReader(second.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter secondOut = new PrintWriter(
                         new OutputStreamWriter(second.getOutputStream(), StandardCharsets.UTF_8), true)) {

                second.setSoTimeout(300);
                secondOut.println("second-client");
                assertThrows(SocketTimeoutException.class, secondIn::readLine);

                // Once first client disconnects, second client is accepted and served
                firstOut.println("exit");
                first.close();

                second.setSoTimeout(3000);
                assertEquals("SECOND-CLIENT", secondIn.readLine());
            }
        }
    }

    @Test
    void threadPerClientAndVirtualThreadsHandleConcurrentLoadWithoutErrors() throws Exception {
        for (EchoServer.Mode mode : List.of(EchoServer.Mode.THREAD_PER_CLIENT, EchoServer.Mode.VIRTUAL_THREADS)) {
            EchoServer.Options options = new EchoServer.Options(
                    "127.0.0.1", 0, mode, 256, 4000, null, null, false
            );
            try (EchoServer.RunningEchoServer server = EchoServer.start(options)) {
                // Abrupt disconnect before load test should not harm server
                try (Socket abrupt = new Socket("127.0.0.1", server.getPort())) {
                    abrupt.setSoLinger(true, 0);
                }

                EchoLoadTestRunner.Config config = new EchoLoadTestRunner.Config(
                        "127.0.0.1",
                        server.getPort(),
                        25,
                        5,
                        10L,
                        100L,
                        3000,
                        3000,
                        0.0,
                        mode.name()
                );
                LoadTestResult result = EchoLoadTestRunner.run(config);
                assertEquals(25, result.getCompletedClients(), "All clients should complete in " + mode);
                assertEquals(0, result.getFailedClients(), "No failed clients expected in " + mode);
                assertEquals(125L, result.getTotalMessagesAcked(), "All echo messages should be acked in " + mode);
                assertEquals(0.0, result.getClientErrorRatePct(), 0.001);
            }
        }
    }
}
