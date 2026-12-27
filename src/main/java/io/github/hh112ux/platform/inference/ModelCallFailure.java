package io.github.hh112ux.platform.inference;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.TimeoutException;

import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

final class ModelCallFailure extends RuntimeException {
    private static final Duration MAXIMUM_RETRY_AFTER = Duration.ofDays(1);

    enum Category {
        RATE_LIMITED("rate_limited"),
        SERVER_ERROR("server_error"),
        TIMEOUT("timeout"),
        IO("io"),
        CLIENT_ERROR("client_error"),
        INVALID_RESPONSE("invalid_response"),
        INTERRUPTED("interrupted"),
        CAPACITY("capacity"),
        PROVIDER_ERROR("provider_error");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    private final String code;
    private final Category category;
    private final boolean retryable;
    private final Duration retryAfter;

    private ModelCallFailure(String code, Category category, boolean retryable, Duration retryAfter) {
        super(code);
        this.code = code;
        this.category = category;
        this.retryable = retryable;
        this.retryAfter = retryAfter;
    }

    String code() {
        return code;
    }

    Category category() {
        return category;
    }

    boolean retryable() {
        return retryable;
    }

    Duration retryAfter() {
        return retryAfter;
    }

    static ModelCallFailure http(int status, String retryAfter) {
        Category category;
        boolean retryable;
        if (status == 408) {
            category = Category.TIMEOUT;
            retryable = true;
        } else if (status == 425 || status == 429) {
            category = Category.RATE_LIMITED;
            retryable = true;
        } else if (status >= 500 && status <= 599) {
            category = Category.SERVER_ERROR;
            retryable = true;
        } else {
            category = Category.CLIENT_ERROR;
            retryable = false;
        }
        return new ModelCallFailure("MODEL_HTTP_" + status, category, retryable,
                parseRetryAfter(retryAfter, Instant.now()));
    }

    static ModelCallFailure timeout(String code) {
        return new ModelCallFailure(code, Category.TIMEOUT, true, null);
    }

    static ModelCallFailure io() {
        return new ModelCallFailure("MODEL_IO_ERROR", Category.IO, true, null);
    }

    static ModelCallFailure interrupted() {
        return new ModelCallFailure("MODEL_INTERRUPTED", Category.INTERRUPTED, false, null);
    }

    static ModelCallFailure invalidResponse(String code) {
        return new ModelCallFailure(code, Category.INVALID_RESPONSE, false, null);
    }

    static ModelCallFailure capacity() {
        return new ModelCallFailure("MODEL_CAPACITY_EXCEEDED", Category.CAPACITY, false, null);
    }

    static ModelCallFailure providerError() {
        return new ModelCallFailure("MODEL_PROVIDER_ERROR", Category.PROVIDER_ERROR, false, null);
    }

    static ModelCallFailure from(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean resourceAccessFailure = false;
        for (Throwable current = failure; current != null && seen.add(current); current = current.getCause()) {
            if (current instanceof ModelCallFailure modelFailure) {
                return modelFailure;
            }
            if (current instanceof com.openai.errors.OpenAIServiceException response) {
                return http(response.statusCode(), response.headers().values("Retry-After").stream().findFirst().orElse(null));
            }
            if (current instanceof org.springframework.web.reactive.function.client.WebClientResponseException response) {
                return http(response.getStatusCode().value(), response.getHeaders().getFirst("Retry-After"));
            }
            if (current instanceof RestClientResponseException response) {
                String retryAfter = response.getResponseHeaders() == null ? null
                        : response.getResponseHeaders().getFirst("Retry-After");
                return http(response.getStatusCode().value(), retryAfter);
            }
            if (current instanceof HttpTimeoutException || current instanceof SocketTimeoutException
                    || current instanceof TimeoutException) {
                return timeout("MODEL_TIMEOUT");
            }
            if (current instanceof InterruptedException) {
                return interrupted();
            }
            if (current instanceof IOException) {
                return io();
            }
            resourceAccessFailure |= current instanceof ResourceAccessException;
        }
        if (resourceAccessFailure) {
            return io();
        }
        return providerError();
    }

    static Duration parseRetryAfter(String value, Instant now) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        try {
            long seconds = Long.parseLong(trimmed);
            return seconds < 0 ? null : Duration.ofSeconds(Math.min(seconds, MAXIMUM_RETRY_AFTER.toSeconds()));
        } catch (NumberFormatException ignored) {
            try {
                Instant at = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                Duration delay = Duration.between(now, at);
                if (delay.isNegative()) {
                    return Duration.ZERO;
                }
                return delay.compareTo(MAXIMUM_RETRY_AFTER) > 0 ? MAXIMUM_RETRY_AFTER : delay;
            } catch (DateTimeParseException invalid) {
                return null;
            }
        }
    }
}
