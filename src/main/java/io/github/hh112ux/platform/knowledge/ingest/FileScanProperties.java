package io.github.hh112ux.platform.knowledge.ingest;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("platform.knowledge.scan")
public record FileScanProperties(@DefaultValue("disabled") Mode mode,
                                 @DefaultValue("/run/clamav/clamd.ctl") String socket,
                                 @DefaultValue("10s") Duration timeout,
                                 @DefaultValue("4") int concurrency,
                                 @DefaultValue("72h") Duration maximumSignatureAge) {
    public enum Mode { DISABLED, CLAMD }

    public FileScanProperties(Mode mode, String socket, Duration timeout, int concurrency) {
        this(mode, socket, timeout, concurrency, Duration.ofHours(72));
    }

    @ConstructorBinding
    public FileScanProperties {
        if (maximumSignatureAge == null || maximumSignatureAge.compareTo(Duration.ofSeconds(1)) < 0
                || maximumSignatureAge.compareTo(Duration.ofDays(7)) > 0) {
            throw new IllegalArgumentException(
                    "platform.knowledge.scan.maximum-signature-age must be between 1s and 7d.");
        }
        if (mode == Mode.CLAMD && (!Path.of(socket).isAbsolute() || timeout.toMillis() < 1
                || timeout.compareTo(Duration.ofMinutes(2)) > 0 || concurrency < 1 || concurrency > 32)) {
            throw new IllegalArgumentException("Configure an absolute clamd socket, 1ms–2m timeout and 1–32 scans.");
        }
    }
}
