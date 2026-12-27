package io.github.hh112ux.platform.common;

import java.util.Map;

import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final JsonNode properties;
    private final Map<String, String> headers;

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, null, Map.of());
    }

    public ApiException(HttpStatus status, String code, String message, JsonNode properties) {
        this(status, code, message, properties, Map.of());
    }

    public ApiException(HttpStatus status, String code, String message, JsonNode properties,
                        Map<String, String> headers) {
        super(message);
        this.status = status;
        this.code = code;
        this.properties = properties;
        this.headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public JsonNode properties() {
        return properties;
    }

    public Map<String, String> headers() {
        return headers;
    }

    public JsonNode errors() {
        return properties == null ? null : properties.get("errors");
    }

    public static ApiException invalidInput(String message, JsonNode errors) {
        return unprocessable("INVALID_INPUT", message, errors);
    }

    public JsonNode validation() {
        return properties == null ? null : properties.get("validation");
    }

    public static ApiException badRequest(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, "RESOURCE_FORBIDDEN", message);
    }

    public static ApiException notFound(String code, String message) {
        return new ApiException(HttpStatus.NOT_FOUND, code, message);
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    public static ApiException unavailable(String code, String message) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }

    /** HTTP 422 INVALID_INPUT carrying field-level errors[] while preserving detail text. */
    public static ApiException unprocessable(String code, String message, JsonNode errors) {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.set("errors", errors);
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, message, properties);
    }

    /** Internal validation failure carrying structured diagnostics for the Run. */
    public static ApiException outputInvalid(String message, JsonNode validation) {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.set("validation", validation);
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "OUTPUT_INVALID", message, properties);
    }
}
