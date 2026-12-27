package io.github.hh112ux.platform.runtime;

import java.util.List;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.NodePath;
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

    /** Field-level validation failures suitable for 422 INVALID_INPUT errors[]. */
    public DetailedValidation validateDetailed(String schema, JsonNode instance) {
        List<ValidationFailure> failures = compile(schema).validate(instance).stream()
                .map(this::toFailure).toList();
        return new DetailedValidation(failures.isEmpty(), failures);
    }

    private ValidationFailure toFailure(Error error) {
        String keyword = error.getKeyword() == null || error.getKeyword().isBlank() ? "schema" : error.getKeyword();
        String field = field(error);
        String code = switch (keyword) {
            case "required" -> "MISSING_FIELD";
            case "minLength", "minimum", "exclusiveMinimum", "minProperties" -> "TOO_SHORT";
            case "maxLength", "maximum", "exclusiveMaximum", "maxProperties" -> "TOO_LONG";
            case "minItems", "maxItems", "minContains", "maxContains" -> "ITEM_COUNT";
            case "enum", "const" -> "OUT_OF_RANGE";
            default -> "SCHEMA_INVALID";
        };
        return new ValidationFailure(field, code, keyword, sanitize(error.getMessage(), 300));
    }

    private String field(Error error) {
        NodePath location = error.getInstanceLocation();
        StringBuilder path = new StringBuilder();
        if (location != null) {
            for (int index = 0; index < location.getNameCount(); index++) {
                Object element = location.getElement(index);
                if (element instanceof Integer number) {
                    path.append('[').append(number).append(']');
                } else {
                    String name = String.valueOf(element);
                    if (!name.isEmpty() && !"$".equals(name)) {
                        if (path.length() > 0) {
                            path.append('.');
                        }
                        path.append(name);
                    }
                }
            }
        }
        String keyword = error.getKeyword();
        if ("required".equals(keyword) && error.getArguments() != null && error.getArguments().length > 0) {
            String missing = String.valueOf(error.getArguments()[0]);
            return path.length() == 0 ? missing : path + "." + missing;
        }
        if ("additionalProperties".equals(keyword) && error.getProperty() != null && !error.getProperty().isBlank()) {
            if (path.length() > 0) {
                path.append('.');
            }
            path.append(error.getProperty());
        }
        return path.length() == 0 ? "$" : path.toString();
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

    public record ValidationFailure(String field, String code, String rule, String message) {
    }

    public record DetailedValidation(boolean valid, List<ValidationFailure> failures) {
        public DetailedValidation {
            failures = List.copyOf(failures);
        }
    }
}
