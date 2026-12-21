package io.github.hh112ux.platform.knowledge.ingest;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("platform.knowledge.parser")
public record ParserProperties(@DefaultValue("") String socket,
                               @DefaultValue("15s") Duration timeout,
                               @DefaultValue("2") int concurrency,
                               @DefaultValue("192") int heapMb) {
    public ParserProperties {
        if ((!socket.isEmpty() && !Path.of(socket).isAbsolute())
                || timeout.toMillis() < 100 || timeout.compareTo(Duration.ofMinutes(2)) > 0
                || concurrency < 1 || concurrency > 8 || heapMb < 64 || heapMb > 512) {
            throw new IllegalArgumentException("Invalid parser socket, timeout, concurrency or heap limit.");
        }
    }
}
