package io.github.hh112ux.platform.inference;

import java.util.concurrent.Semaphore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ModelConfiguration {
    @Bean
    Semaphore modelConcurrency(ModelProperties properties) {
        return new Semaphore(properties.maximumConcurrentRequests(), true);
    }
}
