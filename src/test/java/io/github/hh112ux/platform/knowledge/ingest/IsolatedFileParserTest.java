package io.github.hh112ux.platform.knowledge.ingest;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.hh112ux.platform.common.ApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

@Timeout(15)
class IsolatedFileParserTest {
    private static final int MAGIC = 0x41495031;
    private static final int INVALID = -1, TOO_LARGE = -2, BUSY = -3, TIMEOUT = -4, FAILED = -5;

    @TempDir
    Path directory;

    @Test
    void rejectsInvalidInputBeforeLaunchingChild() {
        var launches = new AtomicInteger();
        var metrics = new SimpleMeterRegistry();
        var parser = new IsolatedFileParser(properties("", Duration.ofSeconds(1), 2, 64), metrics, () -> {
            launches.incrementAndGet();
            throw new AssertionError("No child should be launched");
        });
        assertError(parser, "INVALID_FILENAME", () -> parser.parse(null, new byte[]{65}));
        assertError(parser, "INVALID_FILENAME", () -> parser.parse("../hidden.txt", new byte[]{65}));
        assertError(parser, "UNSUPPORTED_KNOWLEDGE_FILE", () -> parser.parse("archive.bin", new byte[]{65}));
        assertError(parser, "INVALID_KNOWLEDGE_FILE", () -> parser.parse("empty.txt", new byte[0]));
        assertError(parser, "KNOWLEDGE_FILE_TOO_LARGE",
                () -> parser.parse("large.txt", new byte[KnowledgeFileParser.MAX_FILE_BYTES + 1]));
        assertEquals(0, launches.get());
        assertEquals(2.0, metrics.get("knowledge.parser.available").gauge().value());
        assertNull(metrics.find("knowledge.parser.duration").timer());
    }

    @Test
    void parsesThroughFreshChildProcessAndPropagatesParserErrors() {
        var metrics = new SimpleMeterRegistry();
        var parser = new IsolatedFileParser(properties("", Duration.ofSeconds(10), 1, 128), metrics);
        var parsed = parser.parse("note.md", "# 隔离解析".getBytes(UTF_8));
        assertEquals("text/markdown", parsed.mediaType());
        assertEquals("# 隔离解析", parsed.text());
        assertError(parser, "INVALID_KNOWLEDGE_FILE", () -> parser.parse("broken.pdf", "not pdf".getBytes(UTF_8)));
        assertEquals(1.0, metrics.get("knowledge.parser.duration").tag("result", "success").timer().count());
        assertEquals(1.0, metrics.get("knowledge.parser.duration")
                .tag("result", "INVALID_KNOWLEDGE_FILE").timer().count());
        assertEquals(1.0, metrics.get("knowledge.parser.available").gauge().value());
    }

    @Test
    void timesOutBlockedPipeWriteKillsChildReleasesSlotAndRecovers() throws Exception {
        var started = new CountDownLatch(1);
        var launches = new AtomicInteger();
        var hang = new FakeProcess(null, 0, true, 64 * 1024);
        var metrics = new SimpleMeterRegistry();
        var parser = new IsolatedFileParser(properties("", Duration.ofMillis(300), 1, 64), metrics, () -> {
            if (launches.incrementAndGet() == 1) {
                started.countDown();
                return hang;
            }
            return new FakeProcess(successResponse("recovered"), 0, false, 64 * 1024);
        });
        byte[] large = new byte[256 * 1024];
        Arrays.fill(large, (byte) 'a');
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> assertThrows(ApiException.class, () -> parser.parse("large.txt", large)));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertError(parser, "PARSER_BUSY", () -> parser.parse("second.txt", new byte[]{65}));
            assertEquals("PARSER_TIMEOUT", first.get(3, TimeUnit.SECONDS).code());
            assertTrue(hang.destroyed.await(1, TimeUnit.SECONDS));
            assertTrue(!hang.isAlive());
            assertEquals(1.0, metrics.get("knowledge.parser.rejected").counter().count());
            assertEquals(1.0, metrics.get("knowledge.parser.available").gauge().value());
            assertEquals(1.0, metrics.get("knowledge.parser.duration")
                    .tag("result", "PARSER_TIMEOUT").timer().count());
            assertEquals("recovered", parser.parse("recovered.txt", new byte[]{65}).text());
        }
    }

    @Test
    void killsChildThatDoesNotExitAfterSendingAResponse() throws Exception {
        var child = new FakeProcess(successResponse("too late"), 0, true, 64 * 1024);
        var parser = new IsolatedFileParser(properties("", Duration.ofMillis(300), 1, 64), new SimpleMeterRegistry(),
                () -> child);
        assertError(parser, "PARSER_TIMEOUT", () -> parser.parse("slow.txt", new byte[]{65}));
        assertTrue(child.destroyed.await(1, TimeUnit.SECONDS));
        assertTrue(!child.isAlive());
    }

    @Test
    void mapsChildStartupCrashAndMalformedResponsesToUnavailable() throws Exception {
        var metrics = new SimpleMeterRegistry();
        var failedStart = new IsolatedFileParser(properties("", Duration.ofSeconds(1), 1, 64), metrics,
                () -> { throw new IOException("missing executable"); });
        assertError(failedStart, "PARSER_UNAVAILABLE", () -> failedStart.parse("a.txt", new byte[]{65}));
        assertEquals(1.0, metrics.get("knowledge.parser.available").gauge().value());

        byte[][] responses = {
                null,
                rawResponse(MAGIC, 0),
                rawResponse(0x12345678, 1),
                rawResponse(MAGIC, FAILED),
                rawResponse(MAGIC, 0),
                rawResponse(MAGIC, 3 * KnowledgeFileParser.MAX_TEXT + 1),
                rawResponseWithPayload(MAGIC, new byte[]{(byte) 0xff}),
                rawResponseWithPayload(MAGIC, "   ".getBytes(UTF_8)),
                rawResponseWithPayload(MAGIC, new byte[]{65, 0, 66})
        };
        int[] exits = {0, 0, 0, 0, 0, 0, 0, 0, 0, 7};
        for (int index = 0; index < exits.length; index++) {
            byte[] response = index < responses.length ? responses[index] : successResponse("exit failure");
            var child = new FakeProcess(response, exits[index], false, 64 * 1024);
            var parserMetrics = new SimpleMeterRegistry();
            var parser = new IsolatedFileParser(properties("", Duration.ofSeconds(1), 1, 64), parserMetrics, () -> child);
            assertError(parser, "PARSER_UNAVAILABLE", () -> parser.parse("a.txt", new byte[]{65}));
            assertEquals(1.0, parserMetrics.get("knowledge.parser.available").gauge().value());
        }
    }

    @Test
    void protocolFramesRequestsAndMapsKnownErrors() throws Exception {
        var output = new ByteArrayOutputStream();
        ParserProtocol.exchange("md", new byte[]{1, 2}, new ByteArrayInputStream(successResponse("hello")), output);
        var request = new DataInputStream(new ByteArrayInputStream(output.toByteArray()));
        assertEquals(MAGIC, request.readInt());
        assertEquals("md", request.readUTF());
        assertEquals(2, request.readInt());
        assertEquals(1, request.read());
        assertEquals(2, request.read());

        assertProtocolError(INVALID, "INVALID_KNOWLEDGE_FILE");
        assertProtocolError(TOO_LARGE, "KNOWLEDGE_FILE_TOO_LARGE");
        assertProtocolError(BUSY, "PARSER_BUSY");
        assertProtocolError(TIMEOUT, "PARSER_TIMEOUT");
        assertEquals(IOException.class, assertThrows(Exception.class,
                () -> exchange(FAILED)).getClass());
    }

    @Test
    void protocolServerReturnsOnlyMappedErrors() throws Exception {
        for (var expected : new Object[][]{
                {"INVALID_KNOWLEDGE_FILE", INVALID},
                {"KNOWLEDGE_FILE_TOO_LARGE", TOO_LARGE},
                {"PARSER_BUSY", BUSY},
                {"PARSER_TIMEOUT", TIMEOUT},
                {"UNEXPECTED", FAILED}}) {
            var output = new ByteArrayOutputStream();
            ParserProtocol.serve(new ByteArrayInputStream(request("a.txt", new byte[]{65})), output,
                    (name, bytes) -> {
                        throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, (String) expected[0], "sensitive detail");
                    });
            var response = new DataInputStream(new ByteArrayInputStream(output.toByteArray()));
            assertEquals(MAGIC, response.readInt());
            assertEquals(expected[1], response.readInt());
            assertEquals(8, output.size());
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void usesUnixSocketAndClosesStalledConnectionOnTimeout() throws Exception {
        var socket = directory.resolve("parser.sock");
        try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var served = executor.submit(() -> {
                    try (var peer = server.accept()) {
                        ParserProtocol.serve(Channels.newInputStream(peer), Channels.newOutputStream(peer),
                                new KnowledgeFileParser()::parse);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                });
                var parser = new IsolatedFileParser(properties(socket.toString(), Duration.ofSeconds(3), 1, 64),
                        new SimpleMeterRegistry());
                var parsed = parser.parse("socket.md", "socket text".getBytes(UTF_8));
                assertEquals("text/markdown", parsed.mediaType());
                assertEquals("socket text", parsed.text());
                served.get(2, TimeUnit.SECONDS);

                var peerClosed = executor.submit(() -> {
                    try (var peer = server.accept(); var input = Channels.newInputStream(peer)) {
                        int value;
                        while ((value = input.read()) >= 0) {
                            // Consume the request until the client closes its timed-out connection.
                        }
                        return value;
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                });
                var stalled = new IsolatedFileParser(
                        properties(socket.toString(), Duration.ofMillis(300), 1, 64), new SimpleMeterRegistry());
                assertError(stalled, "PARSER_TIMEOUT", () -> stalled.parse("socket.txt", new byte[]{65}));
                assertEquals(-1, peerClosed.get(2, TimeUnit.SECONDS));
            }
        }
        var missing = new IsolatedFileParser(
                properties(directory.resolve("missing.sock").toString(), Duration.ofSeconds(1), 1, 64),
                new SimpleMeterRegistry());
        assertError(missing, "PARSER_UNAVAILABLE", () -> missing.parse("a.txt", new byte[]{65}));
    }

    @Test
    void validatesConfigurationBounds() {
        assertThrows(IllegalArgumentException.class,
                () -> new ParserProperties("relative.sock", Duration.ofSeconds(1), 1, 64));
        assertThrows(IllegalArgumentException.class,
                () -> new ParserProperties("", Duration.ofMillis(99), 1, 64));
        assertThrows(IllegalArgumentException.class,
                () -> new ParserProperties("", Duration.ofSeconds(121), 1, 64));
        assertThrows(IllegalArgumentException.class,
                () -> new ParserProperties("", Duration.ofSeconds(1), 0, 64));
        assertThrows(IllegalArgumentException.class,
                () -> new ParserProperties("", Duration.ofSeconds(1), 9, 64));
        assertThrows(IllegalArgumentException.class,
                () -> new ParserProperties("", Duration.ofSeconds(1), 1, 63));
        assertThrows(IllegalArgumentException.class,
                () -> new ParserProperties("", Duration.ofSeconds(1), 1, 513));
        assertThrows(NullPointerException.class,
                () -> new ParserProperties(null, Duration.ofSeconds(1), 1, 64));
    }

    private static ParserProperties properties(String socket, Duration timeout, int concurrency, int heapMb) {
        return new ParserProperties(socket, timeout, concurrency, heapMb);
    }

    private static void assertError(IsolatedFileParser parser, String code, Runnable request) {
        assertEquals(code, assertThrows(ApiException.class, request::run).code());
    }

    private static void assertProtocolError(int responseCode, String code) throws Exception {
        var error = assertThrows(ApiException.class, () -> exchange(responseCode));
        assertEquals(code, error.code());
    }

    private static void exchange(int responseCode) throws Exception {
        ParserProtocol.exchange("txt", new byte[]{65}, new ByteArrayInputStream(rawResponse(MAGIC, responseCode)),
                new ByteArrayOutputStream());
    }

    private static byte[] request(String name, byte[] bytes) throws IOException {
        var output = new ByteArrayOutputStream();
        var data = new DataOutputStream(output);
        data.writeInt(MAGIC);
        data.writeUTF(KnowledgeFileParser.extension(name));
        data.writeInt(bytes.length);
        data.write(bytes);
        return output.toByteArray();
    }

    private static byte[] successResponse(String text) {
        return rawResponseWithPayload(MAGIC, text.getBytes(UTF_8));
    }

    private static byte[] rawResponse(int magic, int value) {
        try {
            var output = new ByteArrayOutputStream();
            var data = new DataOutputStream(output);
            data.writeInt(magic);
            data.writeInt(value);
            return output.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static byte[] rawResponseWithPayload(int magic, byte[] text) {
        try {
            var output = new ByteArrayOutputStream();
            var data = new DataOutputStream(output);
            data.writeInt(magic);
            data.writeInt(text.length);
            data.write(text);
            return output.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final class FakeProcess extends Process {
        private final PipedOutputStream input;
        private final PipedInputStream output;
        private final PipedOutputStream childOutput;
        private final CountDownLatch destroyed = new CountDownLatch(1);
        private final int exitCode;
        private volatile boolean alive;

        FakeProcess(byte[] response, int exitCode, boolean staysAlive, int pipeSize) throws IOException {
            var childInput = new PipedInputStream(pipeSize);
            this.input = new PipedOutputStream(childInput);
            this.output = new PipedInputStream(pipeSize);
            this.childOutput = new PipedOutputStream(output);
            if (response != null) childOutput.write(response);
            this.exitCode = exitCode;
            this.alive = staysAlive;
            if (!staysAlive) childOutput.close();
        }

        @Override
        public OutputStream getOutputStream() {
            return input;
        }

        @Override
        public InputStream getInputStream() {
            return output;
        }

        @Override
        public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public int waitFor() throws InterruptedException {
            if (alive) destroyed.await();
            return exitCode;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            return !alive || destroyed.await(timeout, unit);
        }

        @Override
        public int exitValue() {
            if (alive) throw new IllegalThreadStateException();
            return exitCode;
        }

        @Override
        public void destroy() {
            alive = false;
            try {
                childOutput.close();
            } catch (IOException ignored) {
                // Test cleanup.
            }
            try {
                input.close();
            } catch (IOException ignored) {
                // Test cleanup.
            }
            destroyed.countDown();
        }

        @Override
        public Process destroyForcibly() {
            destroy();
            return this;
        }

        @Override
        public boolean isAlive() {
            return alive;
        }
    }
}
