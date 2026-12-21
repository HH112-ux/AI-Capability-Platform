package io.github.hh112ux.platform;

import io.github.hh112ux.platform.knowledge.ingest.ParserWorker;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class PlatformApplication {

    public static void main(String[] args) {
        if (args.length == 1 && ParserWorker.run(args[0])) return;
        SpringApplication.run(PlatformApplication.class, args);
    }
}
