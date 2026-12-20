package io.github.hh112ux.platform.inference;

import java.time.Duration;
import java.util.concurrent.Semaphore;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ModelConfiguration {

    @Bean
    Semaphore modelConcurrency(ModelProperties properties) {
        return new Semaphore(properties.maximumConcurrentRequests(), true);
    }

    @Bean
    @ConditionalOnProperty(name = "platform.model.mode", havingValue = "openai")
    ChatModel openAiChatModel(ModelProperties properties) {
        properties.requireAllowed(properties.defaultModel());
        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .baseUrl(properties.baseUrl())
                .apiKey(properties.apiKey())
                .model(properties.defaultModel())
                .timeout(properties.requestTimeout())
                .maxRetries(0)
                .build();
        return OpenAiChatModel.builder().options(options).build();
    }
}
