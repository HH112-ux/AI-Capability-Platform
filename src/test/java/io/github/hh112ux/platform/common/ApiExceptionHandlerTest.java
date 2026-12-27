package io.github.hh112ux.platform.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import tools.jackson.databind.json.JsonMapper;

class ApiExceptionHandlerTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void quotaExceededIncludesRetryAfterHeader() {
        var exception = new ApiException(HttpStatus.TOO_MANY_REQUESTS, "QUOTA_EXCEEDED",
                "The per-run budget is exhausted.", null, Map.of("Retry-After", "60"));
        var response = handler.handleApiException(exception);
        assertEquals(429, response.getStatusCode().value());
        assertEquals("60", response.getHeaders().getFirst("Retry-After"));
        assertEquals("QUOTA_EXCEEDED", response.getBody().getProperties().get("code"));
    }

    @Test
    void unprocessableCarriesFieldLevelErrors() {
        var mapper = JsonMapper.builder().build();
        var errors = mapper.createArrayNode().add(mapper.createObjectNode()
                .put("field", "description").put("code", "TOO_LONG").put("rule", "maxLength")
                .put("message", "too long"));
        var exception = ApiException.unprocessable("INVALID_INPUT", "invalid input", errors);
        var response = handler.handleApiException(exception);
        assertEquals(422, response.getStatusCode().value());
        assertNotNull(response.getBody().getProperties().get("errors"));
        assertEquals("description", ((tools.jackson.databind.JsonNode) response.getBody().getProperties().get("errors"))
                .get(0).path("field").asString());
    }

    @Test
    void beanValidationFailuresCarryFieldLevelErrors() throws Exception {
        Method method = DummyController.class.getDeclaredMethod("handle", DummyRequest.class);
        MethodParameter parameter = new MethodParameter(method, 0);
        var bindingResult = new BeanPropertyBindingResult(new DummyRequest(), "dummyRequest");
        bindingResult.rejectValue("value", "NotBlank");
        var exception = new MethodArgumentNotValidException(parameter, bindingResult);
        var response = handler.handleValidation(exception);
        assertEquals(422, response.getStatusCode().value());
        var errors = (tools.jackson.databind.JsonNode) response.getBody().getProperties().get("errors");
        assertNotNull(errors);
        assertTrue(errors.size() >= 1);
        assertEquals("value", errors.get(0).path("field").asString());
        assertEquals("INVALID_INPUT", response.getBody().getProperties().get("code"));
    }

    static class DummyController {
        void handle(DummyRequest request) {
        }
    }

    static class DummyRequest {
        private String value;

        public String getValue() {
            return value;
        }

        public void setValue(String value) {
            this.value = value;
        }
    }
}
