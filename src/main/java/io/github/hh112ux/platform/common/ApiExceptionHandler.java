package io.github.hh112ux.platform.common;

import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;

import org.slf4j.MDC;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> handleApiException(ApiException exception) {
        return response(exception.status(), exception.code(), exception.getMessage(),
                exception.properties(), exception.headers());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class})
    ResponseEntity<ProblemDetail> handleValidation(Exception exception) {
        String message;
        ArrayNode errors = JsonNodeFactory.instance.arrayNode();
        if (exception instanceof MethodArgumentNotValidException invalid) {
            message = invalid.getBindingResult().getFieldErrors().stream()
                    .map(error -> error.getField() + " " + error.getDefaultMessage())
                    .collect(Collectors.joining(", "));
            for (var error : invalid.getBindingResult().getFieldErrors()) {
                errors.add(error(invalid.getBindingResult().getObjectName(), error.getField(),
                        "constraint", error.getDefaultMessage()));
            }
            for (var error : invalid.getBindingResult().getGlobalErrors()) {
                errors.add(error(invalid.getBindingResult().getObjectName(), "$",
                        "constraint", error.getDefaultMessage()));
            }
        } else {
            message = "One or more request parameters do not satisfy the API contract.";
            if (exception instanceof HandlerMethodValidationException validation) {
                validation.getParameterValidationResults().forEach(result -> {
                    String field = result.getMethodParameter().getParameterName();
                    if (field == null || field.isBlank()) {
                        field = result.getMethodParameter().getParameterType().getSimpleName();
                    }
                    for (MessageSourceResolvable error : result.getResolvableErrors()) {
                        errors.add(error("request", field, "constraint", error.getDefaultMessage()));
                    }
                });
            }
        }
        if (errors.isEmpty()) {
            errors.add(error("request", "$", "constraint", message));
        }
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.set("errors", errors);
        return response(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_INPUT", message, properties, Map.of());
    }

    private ResponseEntity<ProblemDetail> response(HttpStatus status, String code, String message,
                                                   JsonNode properties, Map<String, String> headers) {
        String traceId = MDC.get("traceId");
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(status, message);
        detail.setTitle(code);
        detail.setProperty("code", code);
        detail.setProperty("traceId", traceId);
        detail.setProperty("timestamp", Instant.now());
        if (properties != null && properties.isObject()) {
            properties.properties().forEach(entry -> detail.setProperty(entry.getKey(), entry.getValue()));
        }
        var builder = ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        headers.forEach((name, value) -> builder.header(name, value));
        return builder.body(detail);
    }

    private ObjectNode error(String object, String field, String rule, String message) {
        return JsonNodeFactory.instance.objectNode()
                .put("field", field == null ? object : field)
                .put("code", "INVALID_INPUT")
                .put("rule", rule)
                .put("message", message == null ? "The value does not satisfy the API contract." : message);
    }
}
