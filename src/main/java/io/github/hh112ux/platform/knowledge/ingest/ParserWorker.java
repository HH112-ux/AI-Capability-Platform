package io.github.hh112ux.platform.knowledge.ingest;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

public final class ParserWorker {
    private ParserWorker() {}

    public static boolean run(String mode) {
        try {
            switch (mode) {
                case "--parse-once" -> {
                    var response = System.out;
                    System.setOut(new PrintStream(OutputStream.nullOutputStream()));
                    var parser = new KnowledgeFileParser(System.getenv().getOrDefault("PLATFORM_OCR_HELPER", ""));
                    ParserProtocol.serve(System.in, response, parser::parse);
                }
                case "--parser-server" -> serve(Path.of("/run/parser/service.sock"));
                default -> { return false; }
            }
            return true;
        } catch (IOException failure) {
            throw new IllegalStateException("Parser communication failed.", failure);
        }
    }

    static void serve(Path path) throws IOException {
        var config = new ParserProperties("", Duration.ofSeconds(15), 2, 192);
        var parser = new IsolatedFileParser(config, new SimpleMeterRegistry());
        var connections = new Semaphore(config.concurrency() + 2);
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isOther()) throw new IOException("Unexpected parser socket path");
            Files.delete(path);
        }
        try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(path), 8);
            while (server.isOpen()) {
                var peer = server.accept();
                if (!connections.tryAcquire()) {
                    peer.close();
                    continue;
                }
                Thread.startVirtualThread(() -> {
                    try (peer) {
                        var job = Thread.startVirtualThread(() -> {
                            try {
                                ParserProtocol.serve(Channels.newInputStream(peer), Channels.newOutputStream(peer), parser);
                            } catch (IOException ignored) {
                                // Malformed input or a disconnected API cannot affect other jobs.
                            }
                        });
                        try {
                            job.join(TimeUnit.SECONDS.toMillis(20));
                        } finally {
                            job.interrupt();
                        }
                    } catch (IOException ignored) {
                        // Socket closed during cleanup.
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } finally {
                        connections.release();
                    }
                });
            }
        }
    }
}
