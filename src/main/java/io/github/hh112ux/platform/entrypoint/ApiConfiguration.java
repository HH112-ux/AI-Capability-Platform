package io.github.hh112ux.platform.entrypoint;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
@EnableAsync
public class ApiConfiguration implements WebMvcConfigurer {

    private final Duration asyncTimeout;

    public ApiConfiguration(@Value("${platform.runtime.async-timeout:PT5M}") Duration asyncTimeout) {
        this.asyncTimeout = asyncTimeout;
    }

    @Bean(destroyMethod = "close")
    @Primary
    org.springframework.core.task.SimpleAsyncTaskExecutor taskExecutor() {
        var executor = new org.springframework.core.task.SimpleAsyncTaskExecutor("platform-http-");
        executor.setVirtualThreads(true);
        executor.setTaskTerminationTimeout(5_000);
        return executor;
    }

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setDefaultTimeout(asyncTimeout.toMillis());
    }
}
