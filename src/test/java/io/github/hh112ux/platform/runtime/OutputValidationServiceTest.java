package io.github.hh112ux.platform.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import io.github.hh112ux.platform.inference.OutputValidationService;

import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class OutputValidationServiceTest {

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final OutputValidationService service = new OutputValidationService(mapper, new JsonSchemaService());

    @Test
    void ordinaryTextIsAcceptedByTheTextEnvelopeContract() {
        CapabilityRelease release = new CapabilityRelease("text-generation", 1, "Text", CapabilityKind.TEXT_GENERATION,
                """
                {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["text"],"additionalProperties":false,"properties":{"text":{"type":"string","minLength":1}}}
                """,
                """
                {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["text"],"additionalProperties":false,"properties":{"text":{"type":"string","minLength":1}}}
                """,
                "{}", "hash", "", Instant.now());

        var result = service.generation(release, "A plain provider response with {braces}.");

        assertEquals("A plain provider response with {braces}.", result.output().path("text").asString());
    }

    @Test
    void numericEvidenceRequiresAWholeSourceNumber() {
        CapabilityRelease release = new CapabilityRelease("structured-extraction", 1, "Extraction", CapabilityKind.STRUCTURED_EXTRACTION,
                """
                {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object"}
                """,
                """
                {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["fields","validation"],"additionalProperties":false,"properties":{"fields":{"type":"object"},"validation":{"type":"object","required":["valid","errors"],"properties":{"valid":{"type":"boolean"},"errors":{"type":"array","items":{"type":"string"}}}}}}
                """,
                "{}", "hash", "", Instant.now());
        var input = mapper.readTree("""
                {"text":"订单金额 125 元","fields":[{"name":"amount","description":"订单金额","type":"number","required":true}]}
                """);
        var output = """
                {"fields":{"amount":25},"validation":{"valid":true,"errors":[]}}
                """;

        assertThrows(io.github.hh112ux.platform.kernel.UnsupportedEvidence.class,
                () -> service.extraction(release, output, input));
        var source = input.deepCopy();
        for (String number : java.util.List.of("25.", "25, next", "25.00.")) {
            ((tools.jackson.databind.node.ObjectNode) source).put("text", "Total: " + number);
            var result = service.extraction(release, output, source);
            assertEquals(7, result.fieldEvidence().path(0).path("startOffset").asInt());
        }
        for (String number : java.util.List.of("-25.", "25.99", "25,500.", "25,00", "25.5.2")) {
            ((tools.jackson.databind.node.ObjectNode) source).put("text", "Total: " + number);
            assertThrows(io.github.hh112ux.platform.kernel.UnsupportedEvidence.class,
                    () -> service.extraction(release, output, source));
        }
    }
}
