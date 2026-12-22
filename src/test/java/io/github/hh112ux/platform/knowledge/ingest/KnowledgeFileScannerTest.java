package io.github.hh112ux.platform.knowledge.ingest;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.web.MockMultipartFile;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisabledOnOs(OS.WINDOWS)
@Timeout(10)
class KnowledgeFileScannerTest {
    @TempDir Path directory;

    private KnowledgeFileScanner scanner(Duration timeout) {
        return scanner(timeout, new SimpleMeterRegistry());
    }

    private KnowledgeFileScanner scanner(Duration timeout, SimpleMeterRegistry metrics) {
        return new KnowledgeFileScanner(new FileScanProperties(FileScanProperties.Mode.CLAMD,
                directory.resolve("scan").toString(), timeout, 1), metrics);
    }

    private ServerSocketChannel listen() throws Exception {
        var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(directory.resolve("scan")));
        return server;
    }

    private static String timestamp(Instant instant) {
        return DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss uuuu", Locale.US)
                .withZone(ZoneOffset.UTC).format(instant);
    }

    private static DataInputStream version(SocketChannel peer, String response) throws Exception {
        var input = new DataInputStream(Channels.newInputStream(peer));
        assertEquals("zIDSESSION\0zVERSION\0", new String(input.readNBytes(20), StandardCharsets.US_ASCII));
        Channels.newOutputStream(peer).write((response + "\0").getBytes(StandardCharsets.US_ASCII));
        return input;
    }

    private static DataInputStream healthy(SocketChannel peer) throws Exception {
        return version(peer, "1: ClamAV 1.5.5/123/" + timestamp(Instant.now().minusSeconds(3600)));
    }

    private byte[] receive(DataInputStream input) throws Exception {
        assertEquals("zINSTREAM\0", new String(input.readNBytes(10), StandardCharsets.US_ASCII));
        var bytes = new ByteArrayOutputStream();
        for (int size = input.readInt(); size != 0; size = input.readInt()) {
            assertTrue(size > 0 && size <= 65536);
            bytes.write(input.readNBytes(size));
        }
        assertEquals("zEND\0", new String(input.readNBytes(5), StandardCharsets.US_ASCII));
        return bytes.toByteArray();
    }

    @Test
    void sendsExactBytesAndAcceptsOnlyExplicitCleanVerdict() throws Exception {
        var metrics = new SimpleMeterRegistry();
        var scanner = scanner(Duration.ofSeconds(2), metrics);
        byte[] data = new byte[150_003];
        new Random(42).nextBytes(data);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor(); var server = listen()) {
            for (String reply : new String[]{"stream: OK\0", "stream: Test FOUND\0", "stream: OK",
                    "stream: unknown ERROR\0", "unexpected: OK\0", "x".repeat(1024) + "\0"}) {
                var handler = executor.submit(() -> {
                    try (var peer = server.accept()) {
                        var bytes = receive(healthy(peer));
                        Channels.newOutputStream(peer).write(("2: " + reply).getBytes(StandardCharsets.US_ASCII));
                        return bytes;
                    }
                });
                if ("stream: OK\0".equals(reply)) {
                    scanner.check(data);
                } else {
                    var error = assertThrows(ApiException.class, () -> scanner.check(data));
                    assertEquals(reply.contains("FOUND") ? "FILE_REJECTED" : "FILE_SCAN_UNAVAILABLE", error.code());
                    assertFalse(error.getMessage().contains("Test"));
                }
                assertArrayEquals(data, handler.get(2, TimeUnit.SECONDS));
            }
        }
        assertEquals(1.0, metrics.get("knowledge.scan.duration").tag("result", "success").timer().count());
        assertEquals(1.0, metrics.get("knowledge.scan.duration").tag("result", "FILE_REJECTED").timer().count());
        assertEquals(4.0, metrics.get("knowledge.scan.duration").tag("result", "FILE_SCAN_UNAVAILABLE").timer().count());
        assertEquals(1.0, metrics.get("knowledge.scan.available").gauge().value());
        assertNull(metrics.find("knowledge.scan.rejected").counter());
    }

    @Test
    void rejectsBadSignatureMetadataBeforeSendingFileAndRecoversAfterUpdate() throws Exception {
        var metrics = new SimpleMeterRegistry();
        var scanner = scanner(Duration.ofSeconds(2), metrics);
        var now = Instant.now();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor(); var server = listen()) {
            for (String response : new String[]{
                    "1: ClamAV 1.5.5/42/" + timestamp(now.minus(Duration.ofHours(73))),
                    "1: ClamAV 1.5.5/43/" + timestamp(now.plusSeconds(3600)),
                    "1: ClamAV 1.5.5/44/Sun Feb 30 01:01:01 2026",
                    "1: ClamAV 1.5.5/0/" + timestamp(now), "1: COMMAND UNAVAILABLE",
                    "2: ClamAV 1.5.5/45/" + timestamp(now)}) {
                var handler = executor.submit(() -> {
                    try (var peer = server.accept()) {
                        return version(peer, response).read();
                    }
                });
                var failure = assertThrows(ApiException.class, () -> scanner.check(new byte[]{5}));
                assertEquals("FILE_SCAN_UNAVAILABLE", failure.code());
                assertEquals(-1, handler.get(2, TimeUnit.SECONDS));
            }
            var recovered = executor.submit(() -> {
                try (var peer = server.accept()) {
                    var body = receive(healthy(peer));
                    Channels.newOutputStream(peer).write("2: stream: OK\0".getBytes(StandardCharsets.US_ASCII));
                    return body;
                }
            });
            scanner.check(new byte[]{6});
            assertArrayEquals(new byte[]{6}, recovered.get(2, TimeUnit.SECONDS));
        }
        assertEquals(1, metrics.get("knowledge.scan.signature.rejected").tag("reason", "expired").counter().count());
        assertEquals(1, metrics.get("knowledge.scan.signature.rejected").tag("reason", "future").counter().count());
        assertEquals(4, metrics.get("knowledge.scan.signature.rejected").tag("reason", "invalid").counter().count());
        assertEquals(1, metrics.get("knowledge.scan.available").gauge().value());
    }

    @Test
    void rejectsInvalidSignatureAgePolicy() {
        for (Duration age : new Duration[]{Duration.ZERO, Duration.ofDays(7).plusSeconds(1)}) {
            assertThrows(IllegalArgumentException.class, () -> new FileScanProperties(
                    FileScanProperties.Mode.CLAMD, "/run/clamd", Duration.ofSeconds(10), 4, age));
        }
    }

    @Test
    void springBindsSignatureAgeFromEnvironmentName() {
        var source = new SystemEnvironmentPropertySource("test-environment", Map.of(
                "PLATFORM_KNOWLEDGE_SCAN_MAXIMUM_SIGNATURE_AGE", "36h",
                "PLATFORM_KNOWLEDGE_SCAN_MODE", "clamd",
                "PLATFORM_KNOWLEDGE_SCAN_SOCKET", "/run/clamav/clamd.ctl"));

        var properties = new Binder(ConfigurationPropertySources.from(source))
                .bind("platform.knowledge.scan", Bindable.of(FileScanProperties.class))
                .orElseThrow(() -> new AssertionError("FileScanProperties did not bind"));

        assertEquals(Duration.ofHours(36), properties.maximumSignatureAge());
    }

    @Test
    void timeoutClosesSocketAndReleasesCapacity() throws Exception {
        var metrics = new SimpleMeterRegistry();
        var scanner = scanner(Duration.ofSeconds(1), metrics);
        byte[] data = {1, 2};
        try (var executor = Executors.newVirtualThreadPerTaskExecutor(); var server = listen()) {
            var received = new CountDownLatch(1);
            var handler = executor.submit(() -> {
                try (var peer = server.accept()) {
                    var input = healthy(peer);
                    receive(input);
                    received.countDown();
                    return input.read();
                }
            });
            var request = executor.submit(() -> assertThrows(ApiException.class, () -> scanner.check(data)));
            assertTrue(received.await(2, TimeUnit.SECONDS));
            assertEquals("FILE_SCAN_BUSY", assertThrows(ApiException.class, () -> scanner.check(data)).code());
            assertEquals("FILE_SCAN_UNAVAILABLE", request.get(3, TimeUnit.SECONDS).code());
            assertEquals(-1, handler.get(2, TimeUnit.SECONDS));
        }
        assertEquals("FILE_SCAN_UNAVAILABLE", assertThrows(ApiException.class, () -> scanner.check(data)).code());
        assertEquals(2.0, metrics.get("knowledge.scan.duration")
                .tag("result", "FILE_SCAN_UNAVAILABLE").timer().count());
        assertEquals(1.0, metrics.get("knowledge.scan.rejected").counter().count());
        assertEquals(1.0, metrics.get("knowledge.scan.available").gauge().value());
    }

    @Test
    void unavailableScannerStopsBeforeParsingOrStorage() {
        var parser = mock(IsolatedFileParser.class);
        var objects = mock(KnowledgeObjectStore.class);
        var genericObjects = mock(io.github.hh112ux.platform.storage.ObjectStorageService.class);
        var knowledge = mock(KnowledgeService.class);
        var service = new KnowledgeFileService(knowledge, parser, objects, null, null, null,
                scanner(Duration.ofSeconds(1)), genericObjects);
        var caller = new Caller("tenant", "app", "editor", Set.of("knowledge.manage"));
        var file = new MockMultipartFile("file", "doc.txt", "text/plain", new byte[]{65});
        var error = assertThrows(ApiException.class, () -> service.upload(caller, "docs", "doc", "", file, true));
        assertEquals("FILE_SCAN_UNAVAILABLE", error.code());
        verifyNoInteractions(parser, objects, knowledge, genericObjects);
    }
}
