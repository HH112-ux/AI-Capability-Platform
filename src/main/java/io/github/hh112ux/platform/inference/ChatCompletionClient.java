package io.github.hh112ux.platform.inference;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.reactivestreams.Subscription;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.BaseSubscriber;
import tools.jackson.databind.ObjectMapper;

/** Spring AI is confined to this adapter. No provider retries below the platform gateway. */
@Component
final class ChatCompletionClient {
    private static final String CALL = "X-Platform-Local-Call";
    private final Map<String, java.util.concurrent.atomic.AtomicReference<okhttp3.Call>> active = new ConcurrentHashMap<>();
    private final ModelProperties properties;
    private final ObjectMapper mapper;
    private final ChatModel chat;
    private final String endpoint;

    @Autowired
    ChatCompletionClient(ModelProperties properties, ObjectMapper mapper) {
        this(properties, mapper, null, switch (properties.mode()) {
            case "ollama" -> "http://127.0.0.1:11434";
            case "deepseek" -> "https://api.deepseek.com";
            default -> properties.baseUrl();
        });
    }

    ChatCompletionClient(ModelProperties properties, ObjectMapper mapper, ChatModel custom, String endpoint) {
        this.properties = properties;
        this.mapper = mapper;
        this.endpoint = endpoint;
        this.chat = custom != null ? custom : properties.stub() ? null : build(endpoint);
    }

    private HttpClient transport() {
        return HttpClient.newBuilder().connectTimeout(properties.connectTimeout())
                    .proxy(HttpClient.Builder.NO_PROXY).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private ChatModel ollama(HttpClient http) {
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.requestTimeout());
        var api = OllamaApi.builder().baseUrl(endpoint)
                .restClientBuilder(RestClient.builder().requestFactory(factory))
                .webClientBuilder(WebClient.builder().clientConnector(new JdkClientHttpConnector(http))).build();
        return OllamaChatModel.builder().ollamaApi(api)
                .retryTemplate(new RetryTemplate(RetryPolicy.withMaxRetries(0))).build();
    }

    private ChatModel build(String endpoint) {
        if ("ollama".equals(properties.mode())) return ollama(transport());
        var defaults = OpenAiChatOptions.builder().model(properties.defaultModel())
                .apiKey(properties.apiKey()).baseUrl(endpoint)
                .timeout(properties.requestTimeout()).maxRetries(0).build();
        return OpenAiChatModel.builder().options(defaults).httpClientBuilderCustomizer(builder ->
                builder.proxy(java.net.Proxy.NO_PROXY).interceptor(chain -> {
                    String id = chain.request().header(CALL);
                    if (id != null) {
                        var slot = active.get(id);
                        if (slot != null) slot.set(chain.call());
                        if (slot == null || !active.containsKey(id)) chain.call().cancel();
                    }
                    return chain.proceed(chain.request().newBuilder().removeHeader(CALL).build());
                })).build();
    }

    private Prompt prompt(String model, String system, String input, String schema, int limit,
                          Duration timeout, String streamId) {
        ChatOptions options;
        if ("ollama".equals(properties.mode())) {
            var builder = OllamaChatOptions.builder().model(model).disableThinking().numPredict(limit);
            if (schema != null) builder.format(mapper.readTree(schema));
            options = builder.build();
        } else {
            var builder = OpenAiChatOptions.builder().model(model).maxTokens(limit).timeout(timeout).maxRetries(0);
            if (streamId != null) builder.streamUsage(true).customHeaders(Map.of(CALL, streamId));
            boolean deepSeek = "deepseek".equals(properties.mode());
            if (deepSeek) builder.extraBody(Map.of("thinking", Map.of("type", "disabled")));
            if (schema != null) {
                var format = OpenAiChatModel.ResponseFormat.builder();
                if (deepSeek) format.type(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT);
                else format.type(OpenAiChatModel.ResponseFormat.Type.JSON_SCHEMA).jsonSchema(schema).strict(true);
                builder.responseFormat(format.build());
            }
            options = builder.build();
        }
        if (schema != null && !"openai".equals(properties.mode())) {
            system += "\nReturn only a JSON object matching this JSON schema:\n" + schema;
        }
        return new Prompt(List.of(new SystemMessage(system), new UserMessage(input)), options);
    }

    Reply call(String model, String system, String input, String schema, int limit, Duration timeout) {
        try {
            var result = new Accumulator();
            result.add(chat.call(prompt(model, system, input, schema, limit, timeout, null)), null);
            return result.reply(false, CourseProfileExecutor.usesOutputSchema(schema));
        } catch (RuntimeException failure) {
            throw ModelCallFailure.from(failure);
        }
    }

    Reply stream(String model, String system, String input, int limit, Duration timeout,
                 Runnable checkpoint, Consumer<String> sink) {
        return stream(model, system, input, null, limit, timeout, checkpoint, sink);
    }

    Reply stream(String model, String system, String input, String schema, int limit, Duration timeout,
                 Runnable checkpoint, Consumer<String> sink) {
        var id = UUID.randomUUID().toString();
        var subscriber = new Frames();
        active.put(id, new java.util.concurrent.atomic.AtomicReference<>());
        var result = new Accumulator();
        long end = System.nanoTime() + timeout.toNanos();
        long nextCheck = System.nanoTime();
        // JDK response-body cancellation can drain a stream to reuse the connection.
        // Give each Ollama stream its own client so abort cannot affect another run.
        HttpClient dedicated = "ollama".equals(properties.mode()) ? transport() : null;
        try {
            (dedicated == null ? chat : ollama(dedicated))
                    .stream(prompt(model, system, input, schema, limit, timeout, id))
                    .onBackpressureBuffer(64)
                    .subscribe(subscriber);
            while (true) {
                long now = System.nanoTime();
                if (now >= end) throw ModelCallFailure.timeout("MODEL_TIMEOUT");
                if (now >= nextCheck) {
                    checkpoint.run();
                    nextCheck = now + TimeUnit.MILLISECONDS.toNanos(150);
                }
                Object frame = subscriber.queue.poll(Math.min(end - now, TimeUnit.MILLISECONDS.toNanos(150)),
                        TimeUnit.NANOSECONDS);
                if (frame == null) continue;
                if (frame == Frames.DONE) return result.reply(true, schema != null);
                if (frame instanceof Throwable error) throw ModelCallFailure.from(error);
                result.add((ChatResponse) frame, sink);
                subscriber.request(1);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw ModelCallFailure.interrupted();
        } finally {
            subscriber.cancel();
            if (dedicated != null) dedicated.shutdownNow();
            var call = active.remove(id).get();
            if (call != null) call.cancel();
        }
    }

    /** One outstanding frame plus a terminal signal. Never block an HTTP event loop on JDBC. */
    private static final class Frames extends BaseSubscriber<ChatResponse> {
        static final Object DONE = new Object();
        final ArrayBlockingQueue<Object> queue = new ArrayBlockingQueue<>(2);
        @Override protected void hookOnSubscribe(Subscription subscription) { request(1); }
        @Override protected void hookOnNext(ChatResponse value) { queue.add(value); }
        @Override protected void hookOnError(Throwable error) { queue.add(error); }
        @Override protected void hookOnComplete() { queue.add(DONE); }
    }

    private final class Accumulator {
        final StringBuilder text = new StringBuilder();
        long input = -1, output = -1;
        String id = "";
        boolean finished;

        void add(ChatResponse frame, Consumer<String> sink) {
            if (frame == null) throw ModelCallFailure.invalidResponse("MODEL_EMPTY_RESPONSE");
            var metadata = frame.getMetadata();
            if (metadata != null) {
                if (metadata.getId() != null && !metadata.getId().isBlank()) id = metadata.getId();
                var usage = metadata.getUsage();
                if (usage != null && usage.getPromptTokens() != null && usage.getCompletionTokens() != null
                        && (usage.getPromptTokens() > 0 || usage.getCompletionTokens() > 0)) {
                    input = usage.getPromptTokens();
                    output = usage.getCompletionTokens();
                }
            }
            var generation = frame.getResult();
            if (generation == null) return;
            var reason = generation.getMetadata().getFinishReason();
            finished |= reason != null && !reason.isBlank() && !"null".equalsIgnoreCase(reason);
            String part = generation.getOutput() == null ? null : generation.getOutput().getText();
            if (part == null || part.isEmpty()) return;
            if (part.length() > properties.maximumResponseCharacters() - text.length()) {
                throw ModelCallFailure.invalidResponse("MODEL_RESPONSE_TOO_LARGE");
            }
            text.append(part);
            if (sink != null) sink.accept(part);
        }

        Reply reply(boolean streaming, boolean structured) {
            if (streaming && !finished) throw ModelCallFailure.io();
            // A completed, metered but empty candidate response still has a billable receipt.
            // Let the executor report OUTPUT_INVALID after that receipt has been recorded.
            if (text.isEmpty() && !(structured && (!streaming || (input >= 0 && output >= 0)))) {
                throw ModelCallFailure.invalidResponse("MODEL_EMPTY_RESPONSE");
            }
            return new Reply(text.toString(), input, output, id);
        }
    }

    record Reply(String text, long input, long output, String id) {}
}
