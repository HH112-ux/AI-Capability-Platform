package io.github.hh112ux.platform.runtime;

import java.util.List;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.github.hh112ux.platform.common.ApiException;
import tools.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;

@Service
public class JsonSchemaService {

    private final SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

    public JsonNode parseSchema(String schema) {
        try {
            return tools.jackson.databind.json.JsonMapper.builder().build().readTree(schema);
        } catch (Exception exception) {
            throw ApiException.badRequest("INVALID_SCHEMA", "The published schema is invalid JSON.");
        }
    }

    public void validateSchema(JsonNode schema) {
        if (schema == null || !schema.isObject()) {
            throw ApiException.badRequest("INVALID_SCHEMA", "A JSON Schema must be an object.");
        }
        String dialect = schema.has("$schema") ? schema.get("$schema").asString("") : "";
        if (!dialect.endsWith("2020-12/schema")) {
            throw ApiException.badRequest("INVALID_SCHEMA", "Published capabilities require JSON Schema 2020-12.");
        }
        try {
            registry.getSchema(schema.toString(), InputFormat.JSON);
        } catch (Exception exception) {
            throw ApiException.badRequest("INVALID_SCHEMA", "The published JSON Schema could not be compiled.");
        }
    }

    public Schema compile(String source) {
        validateSchema(parseSchema(source));
        try {
            return registry.getSchema(source, InputFormat.JSON);
        } catch (Exception exception) {
            throw ApiException.badRequest("INVALID_SCHEMA", "The published JSON Schema could not be compiled.");
        }
    }

    public ValidationResult validate(String schema, JsonNode instance) {
        List<String> errors = compile(schema).validate(instance).stream()
                .map(error -> sanitize(String.valueOf(error), 300)).toList();
        return new ValidationResult(errors.isEmpty(), errors);
    }

    private String sanitize(String message, int maximumCharacters) {
        if (message == null || message.length() <= maximumCharacters) {
            return message;
        }
        return message.substring(0, maximumCharacters);
    }

    public record ValidationResult(boolean valid, List<String> errors) {
        public ValidationResult {
            errors = List.copyOf(errors);
        }
    }
}
