package io.github.hh112ux.platform.knowledge.ingest;

import java.io.Closeable;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import io.github.hh112ux.platform.common.FailureCode;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.spi.DocumentParserSpi;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
final class IsolatedFileParser implements ParserProtocol.Handler, DocumentParserSpi {
    private final ParserProperties config;
    private final Semaphore slots;
    private final MeterRegistry metrics;
    private final Launcher launcher;

    interface Launcher {
        Process start() throws IOException;
    }

    @Autowired
    IsolatedFileParser(ParserProperties config, MeterRegistry metrics) {
        this(config, metrics, () -> startChild(config.heapMb()));
    }

    IsolatedFileParser(ParserProperties config, MeterRegistry metrics, Launcher launcher) {
        this.config = config;
        this.metrics = metrics;
        this.launcher = launcher;
        this.slots = new Semaphore(config.concurrency());
        metrics.gauge("knowledge.parser.available", slots, Semaphore::availablePermits);
    }

    @Override
    public KnowledgeFileParser.Parsed parse(String name, byte[] bytes) {
        String extension = KnowledgeFileParser.extension(name);
        if (bytes.length == 0) throw KnowledgeFileParser.invalid();
        if (bytes.length > KnowledgeFileParser.MAX_FILE_BYTES) throw KnowledgeFileParser.tooLarge();
        if (!slots.tryAcquire()) {
            metrics.counter("knowledge.parser.rejected").increment();
            throw busy();
        }
        Timer.Sample sample = Timer.start(metrics);
        String result = "failure";
        try {
            var parsed = execute(extension, bytes);
            result = "success";
            return parsed;
        } catch (ApiException error) {
            result = FailureCode.safe(error.code());
            throw error;
        } finally {
            slots.release();
            sample.stop(metrics.timer("knowledge.parser.duration", "result", result));
        }
    }

    @Override
    public ParsedDocument parseDocument(String filename, byte[] content) {
        KnowledgeFileParser.Parsed parsed = parse(filename, content);
        return new ParsedDocument(parsed.mediaType(), parsed.text());
    }

    private KnowledgeFileParser.Parsed execute(String extension, byte[] bytes) {
        return config.socket().isEmpty() ? executeChild(extension, bytes) : executeSocket(extension, bytes);
    }

    private KnowledgeFileParser.Parsed executeSocket(String extension, byte[] bytes) {
        final UnixDomainSocketAddress address;
        try {
            address = UnixDomainSocketAddress.of(config.socket());
        } catch (RuntimeException failure) {
            throw unavailable();
        }
        final SocketChannel socket;
        try {
            socket = SocketChannel.open(StandardProtocolFamily.UNIX);
        } catch (IOException | RuntimeException failure) {
            throw unavailable();
        }
        var task = new FutureTask<>(() -> {
            try (socket) {
                socket.connect(address);
                return ParserProtocol.exchange(extension, bytes, Channels.newInputStream(socket),
                        Channels.newOutputStream(socket));
            }
        });
        return await(task, () -> closeQuietly(socket));
    }

    private KnowledgeFileParser.Parsed executeChild(String extension, byte[] bytes) {
        var childReference = new AtomicReference<Process>();
        var task = new FutureTask<>(() -> {
            Process child = null;
            try {
                child = launcher.start();
                childReference.set(child);
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                var parsed = ParserProtocol.exchange(extension, bytes, child.getInputStream(), child.getOutputStream());
                if (child.waitFor() != 0) throw unavailable();
                return parsed;
            } finally {
                if (child != null) terminate(child);
            }
        });
        return await(task, () -> terminate(childReference.get()));
    }

    private KnowledgeFileParser.Parsed await(FutureTask<KnowledgeFileParser.Parsed> task, Runnable cleanup) {
        try {
            Thread.startVirtualThread(task);
            return task.get(config.timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            throw timeout();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof ApiException error) throw error;
            throw unavailable();
        } finally {
            task.cancel(true);
            cleanup.run();
        }
    }

    private static void terminate(Process child) {
        if (child == null) return;
        try {
            if (child.isAlive()) child.destroyForcibly();
        } catch (RuntimeException ignored) {
            // Stream closure and waitFor below still bound cleanup.
        }
        closeQuietly(child.getOutputStream());
        closeQuietly(child.getInputStream());
        closeQuietly(child.getErrorStream());
        try {
            if (child.isAlive()) child.waitFor(1, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ignored) {
            // Cleanup is best effort; the request outcome is already determined.
        }
    }

    private static void closeQuietly(Closeable resource) {
        if (resource == null) return;
        try {
            resource.close();
        } catch (IOException ignored) {
            // Cleanup is best effort; the request outcome is already determined.
        }
    }

    private static Process startChild(int heapMb) throws IOException {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xms16m", "-Xmx" + heapMb + "m", "-XX:MaxDirectMemorySize=32m", "-XX:ActiveProcessorCount=1",
                "-XX:+ExitOnOutOfMemoryError", "-XX:-UsePerfData", "-Xlog:disable", "-Djava.awt.headless=true",
                "-Duser.home=" + System.getProperty("java.io.tmpdir"));
        var args = builder.command();
        if (classpath.endsWith(".jar") && !classpath.contains(java.io.File.pathSeparator)) {
            args.add("-jar");
            args.add(classpath);
        } else {
            args.add("-cp");
            args.add(classpath);
            args.add(io.github.hh112ux.platform.PlatformApplication.class.getName());
        }
        args.add("--parse-once");
        builder.environment().clear();
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        return builder.start();
    }

    static ApiException busy() {
        return ApiException.unavailable("PARSER_BUSY", "All parser slots are in use.");
    }

    static ApiException timeout() {
        return ApiException.unavailable("PARSER_TIMEOUT", "File parsing exceeded the time limit.");
    }

    private static ApiException unavailable() {
        return ApiException.unavailable("PARSER_UNAVAILABLE", "The isolated parser could not complete the request.");
    }
}
