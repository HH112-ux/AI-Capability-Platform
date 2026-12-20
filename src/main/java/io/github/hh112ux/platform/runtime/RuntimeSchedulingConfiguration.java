package io.github.hh112ux.platform.runtime;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class RuntimeSchedulingConfiguration {

    @Bean
    Clock platformClock() {
        return Clock.systemUTC();
    }
}
