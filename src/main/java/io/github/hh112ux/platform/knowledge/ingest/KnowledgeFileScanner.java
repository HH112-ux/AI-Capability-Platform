package io.github.hh112ux.platform.knowledge.ingest;

import java.io.BufferedInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import io.github.hh112ux.platform.common.ApiException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
final class KnowledgeFileScanner {
    private static final int CHUNK = 64 * 1024;
    private static final Pattern VERSION = Pattern.compile("1: ClamAV [^/\\s]+/([1-9][0-9]{0,9})/(.+)");
    // clamd emits ctime without an offset. Both the container and host daemon must use UTC.
    private static final DateTimeFormatter SIGNED_AT = DateTimeFormatter
            .ofPattern("EEE MMM d HH:mm:ss uuuu", Locale.US).withResolverStyle(ResolverStyle.STRICT);
    private final FileScanProperties config;
    private final Semaphore slots;
    private final MeterRegistry metrics;

    @Autowired
    KnowledgeFileScanner(FileScanProperties config, MeterRegistry metrics) {
        this.config = config;
        this.slots = new Semaphore(config.concurrency());
        this.metrics = metrics;
        metrics.gauge("knowledge.scan.available", slots, Semaphore::availablePermits);
    }

    KnowledgeFileScanner(FileScanProperties config) {
        this(config, new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
    }

    void check(byte[] bytes) {
        if (config.mode() == FileScanProperties.Mode.DISABLED) return;
        if (!slots.tryAcquire()) {
            metrics.counter("knowledge.scan.rejected").increment();
            throw ApiException.unavailable("FILE_SCAN_BUSY", "File scanning capacity is full.");
        }
        Timer.Sample sample = Timer.start(metrics);
        String result = "FILE_SCAN_UNAVAILABLE";
        var scan = new FutureTask<>(() -> exchange(bytes));
        try {
            Thread.startVirtualThread(scan);
            String reply = scan.get(config.timeout().toMillis(), TimeUnit.MILLISECONDS);
            if (reply.startsWith("stream: ") && reply.endsWith(" FOUND")) {
                result = "FILE_REJECTED";
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "FILE_REJECTED",
                        "The file was rejected by the scanner.");
            }
            if (!"stream: OK".equals(reply)) {
                throw unavailable();
            }
            result = "success";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (ExecutionException | TimeoutException failure) {
            throw unavailable();
        } finally {
            // Interrupting a blocking channel closes it, including a stalled upload.
            scan.cancel(true);
            slots.release();
            sample.stop(metrics.timer("knowledge.scan.duration", "result", result));
        }
    }

    private String exchange(byte[] bytes) throws IOException {
        try (var socket = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            socket.connect(UnixDomainSocketAddress.of(config.socket()));
            var output = new DataOutputStream(Channels.newOutputStream(socket));
            var input = new BufferedInputStream(Channels.newInputStream(socket));
            // One session prevents socket replacement between the version probe and upload.
            output.writeBytes("zIDSESSION\0zVERSION\0");
            output.flush();
            Instant builtAt = signatureTime(readReply(input));
            requireFresh(builtAt);
            output.writeBytes("zINSTREAM\0");
            for (int offset = 0; offset < bytes.length; offset += CHUNK) {
                int size = Math.min(CHUNK, bytes.length - offset);
                output.writeInt(size);
                output.write(bytes, offset, size);
            }
            output.writeInt(0);
            output.writeBytes("zEND\0");
            output.flush();
            String reply = readReply(input);
            if (!reply.startsWith("2: ")) throw new IOException("Invalid scanner session.");
            requireFresh(builtAt);
            return reply.substring(3);
        }
    }

    private Instant signatureTime(String reply) throws IOException {
        var match = VERSION.matcher(reply);
        if (match.matches()) {
            try {
                return LocalDateTime.parse(match.group(2).replace("  ", " "), SIGNED_AT)
                        .toInstant(ZoneOffset.UTC);
            } catch (DateTimeParseException ignored) {
                // Never return an untrusted scanner reply or timestamp in application errors.
            }
        }
        throw rejectedSignature("invalid");
    }

    private void requireFresh(Instant builtAt) throws IOException {
        Duration age = Duration.between(builtAt, Instant.now());
        if (age.isNegative()) throw rejectedSignature("future");
        if (age.compareTo(config.maximumSignatureAge()) > 0) throw rejectedSignature("expired");
    }

    private IOException rejectedSignature(String reason) {
        metrics.counter("knowledge.scan.signature.rejected", "reason", reason).increment();
        return new IOException("Scanner signature freshness check failed.");
    }

    private static String readReply(BufferedInputStream input) throws IOException {
        byte[] reply = new byte[1024];
        for (int i = 0; i < reply.length; i++) {
            int value = input.read();
            if (value < 0) break;
            if (value == 0) return new String(reply, 0, i, StandardCharsets.US_ASCII);
            reply[i] = (byte) value;
        }
        throw new IOException("Incomplete scanner response.");
    }

    private static ApiException unavailable() {
        return ApiException.unavailable("FILE_SCAN_UNAVAILABLE", "The file could not be cleared for ingestion.");
    }
}
