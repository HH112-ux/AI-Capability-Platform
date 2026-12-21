package io.github.hh112ux.platform.knowledge.ingest;

import java.io.BufferedInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.github.hh112ux.platform.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
final class KnowledgeFileScanner {
    private static final int CHUNK = 64 * 1024;
    private final FileScanProperties config;
    private final Semaphore slots;

    KnowledgeFileScanner(FileScanProperties config) {
        this.config = config;
        this.slots = new Semaphore(config.concurrency());
    }

    void check(byte[] bytes) {
        if (config.mode() == FileScanProperties.Mode.DISABLED) return;
        if (!slots.tryAcquire()) {
            throw ApiException.unavailable("FILE_SCAN_BUSY", "File scanning capacity is full.");
        }
        var scan = new FutureTask<>(() -> exchange(bytes));
        try {
            Thread.startVirtualThread(scan);
            String reply = scan.get(config.timeout().toMillis(), TimeUnit.MILLISECONDS);
            if (reply.startsWith("stream: ") && reply.endsWith(" FOUND")) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "FILE_REJECTED",
                        "The file was rejected by the scanner.");
            }
            if (!"stream: OK".equals(reply)) throw unavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (ExecutionException | TimeoutException failure) {
            throw unavailable();
        } finally {
            // Interrupting a blocking channel closes it, including a stalled upload.
            scan.cancel(true);
            slots.release();
        }
    }

    private String exchange(byte[] bytes) throws IOException {
        try (var socket = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            socket.connect(UnixDomainSocketAddress.of(config.socket()));
            var output = new DataOutputStream(Channels.newOutputStream(socket));
            output.writeBytes("zINSTREAM\0");
            for (int offset = 0; offset < bytes.length; offset += CHUNK) {
                int size = Math.min(CHUNK, bytes.length - offset);
                output.writeInt(size);
                output.write(bytes, offset, size);
            }
            output.writeInt(0);
            output.flush();
            var input = new BufferedInputStream(Channels.newInputStream(socket));
            byte[] reply = new byte[1024];
            for (int i = 0; i < reply.length; i++) {
                int value = input.read();
                if (value < 0) break;
                if (value == 0) return new String(reply, 0, i, StandardCharsets.US_ASCII);
                reply[i] = (byte) value;
            }
            throw new IOException("Incomplete scanner response.");
        }
    }

    private static ApiException unavailable() {
        return ApiException.unavailable("FILE_SCAN_UNAVAILABLE", "The file could not be cleared for ingestion.");
    }
}
