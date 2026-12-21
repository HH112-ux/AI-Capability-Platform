package io.github.hh112ux.platform.inference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

class ModelCallFailureTest {

    @Test
    void classifiesOnlyTransientProviderFailuresAsRetryable() {
        assertRetryable(ModelCallFailure.http(408, null), ModelCallFailure.Category.TIMEOUT);
        assertRetryable(ModelCallFailure.http(425, null), ModelCallFailure.Category.RATE_LIMITED);
        assertRetryable(ModelCallFailure.http(429, null), ModelCallFailure.Category.RATE_LIMITED);
        assertRetryable(ModelCallFailure.http(500, null), ModelCallFailure.Category.SERVER_ERROR);
        assertRetryable(ModelCallFailure.http(503, null), ModelCallFailure.Category.SERVER_ERROR);
        assertRetryable(ModelCallFailure.timeout("MODEL_TIMEOUT"), ModelCallFailure.Category.TIMEOUT);
        assertRetryable(ModelCallFailure.io(), ModelCallFailure.Category.IO);

        for (int status : new int[]{400, 401, 403, 404, 409, 422}) {
            ModelCallFailure failure = ModelCallFailure.http(status, "30");
            assertEquals("MODEL_HTTP_" + status, failure.code());
            assertEquals(ModelCallFailure.Category.CLIENT_ERROR, failure.category());
            assertFalse(failure.retryable());
        }
        assertFalse(ModelCallFailure.interrupted().retryable());
        assertFalse(ModelCallFailure.invalidResponse("MODEL_OUTPUT_INVALID").retryable());
    }

    @Test
    void extractsRetryAfterSecondsAndHttpDates() {
        assertEquals(Duration.ofSeconds(7), ModelCallFailure.http(429, " 7 ").retryAfter());
        Instant now = Instant.parse("2026-12-21T05:00:00Z");
        String date = DateTimeFormatter.RFC_1123_DATE_TIME.format(now.plusSeconds(12).atZone(ZoneOffset.UTC));
        assertEquals(Duration.ofSeconds(12), ModelCallFailure.parseRetryAfter(date, now));
        String farFuture = DateTimeFormatter.RFC_1123_DATE_TIME.format(
                now.plus(Duration.ofDays(30)).atZone(ZoneOffset.UTC));
        assertEquals(Duration.ofDays(1), ModelCallFailure.parseRetryAfter(farFuture, now));
        assertEquals(Duration.ofDays(1), ModelCallFailure.parseRetryAfter("999999999999", now));
        assertEquals(Duration.ZERO,
                ModelCallFailure.parseRetryAfter("Mon, 21 Dec 2026 04:59:59 GMT", now));
        assertEquals(null, ModelCallFailure.parseRetryAfter("not-a-delay", now));
    }

    @Test
    void mapsWrappedSpringAndIoFailures() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Retry-After", "3");
        var wrapped = new RuntimeException("outer",
                new RestClientResponseException("provider", 429, "rate limited", headers,
                        new byte[0], StandardCharsets.UTF_8));
        ModelCallFailure response = ModelCallFailure.from(wrapped);
        assertEquals("MODEL_HTTP_429", response.code());
        assertTrue(response.retryable());
        assertEquals(Duration.ofSeconds(3), response.retryAfter());

        ModelCallFailure timeout = ModelCallFailure.from(
                new ResourceAccessException("read", new HttpTimeoutException("timed out")));
        assertEquals("MODEL_TIMEOUT", timeout.code());
        assertTrue(timeout.retryable());

        ModelCallFailure io = ModelCallFailure.from(new ResourceAccessException("connect", new IOException()));
        assertEquals("MODEL_IO_ERROR", io.code());
        assertTrue(io.retryable());

        assertEquals("MODEL_INTERRUPTED", ModelCallFailure.from(new InterruptedException()).code());
        assertEquals("MODEL_PROVIDER_ERROR", ModelCallFailure.from(new IllegalStateException("opaque")).code());
    }

    private static void assertRetryable(ModelCallFailure failure, ModelCallFailure.Category category) {
        assertEquals(category, failure.category());
        assertTrue(failure.retryable());
    }
}
