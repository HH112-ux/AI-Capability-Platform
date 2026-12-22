package io.github.hh112ux.platform.inference;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/** Explicit opt-in. Always loopback, never transmits credentials or production data. */
class LocalModelIT {
    @ParameterizedTest
    @ValueSource(strings = {"ollama", "openai"})
    void realChatAndSchema(String mode) {
        var mapper = JsonMapper.builder().build();
        String model = System.getProperty("local.model", "qwen3.5:9b-mlx");
        String url = "http://127.0.0.1:11434" + (mode.equals("openai") ? "/v1" : "");
        var config = new ModelProperties(mode, url, "local", model, null, Duration.ofSeconds(90),
                0, 48000, 2, List.of(model));
        var client = new ChatCompletionClient(config, mapper, null, url);
        var parts = new ArrayList<String>();
        var reply = client.stream(model, "Respond with plain text only.", "Print the integers 1 to 30 separated by spaces.",
                1024, Duration.ofSeconds(90), () -> {}, parts::add);
        System.out.printf("%s chunks=%d input=%d output=%d%n", mode, parts.size(), reply.input(), reply.output());
        assertTrue(parts.size() > 1);
        assertEquals(reply.text(), String.join("", parts));
        assertTrue(reply.input() > 0 && reply.output() > 0);
        var json = client.call(model, "Return a JSON object.", "Set amount to 125.",
                """
                {"type":"object","additionalProperties":false,"required":["amount"],"properties":{"amount":{"type":"integer"}}}
                """, 1024, Duration.ofSeconds(90));
        assertEquals(125, mapper.readTree(json.text()).path("amount").asInt());
    }
}
