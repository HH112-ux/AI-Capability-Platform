package io.github.hh112ux.platform.common;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

public final class LogProbe implements AutoCloseable {
    public static final String MARKER = "SENSITIVE_SQL_SENTINEL_P05";
    private final Logger logger;
    private final java.util.concurrent.CountDownLatch firstEvent = new java.util.concurrent.CountDownLatch(1);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>() {
        @Override
        protected void append(ILoggingEvent event) {
            super.append(event);
            firstEvent.countDown();
        }
    };

    public void awaitEvent() throws InterruptedException {
        assertTrue(firstEvent.await(8, java.util.concurrent.TimeUnit.SECONDS));
    }

    public LogProbe(String name) {
        logger = (Logger) LoggerFactory.getLogger(name);
        appender.start();
        logger.addAppender(appender);
    }

    public static RuntimeException failure() {
        var sql = new SQLException("DETAIL: " + MARKER, "23505");
        sql.setNextException(new SQLException("next " + MARKER));
        sql.addSuppressed(new IllegalStateException("suppressed " + MARKER));
        return new DataIntegrityViolationException("statement " + MARKER, sql);
    }

    public void check(String... messages) {
        assertEquals(List.of(messages), appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        for (var event : appender.list) {
            assertNull(event.getThrowableProxy());
            assertFalse(Arrays.toString(event.getArgumentArray()).contains(MARKER));
            assertFalse(event.getFormattedMessage().contains(MARKER));
        }
    }

    @Override
    public void close() {
        logger.detachAppender(appender);
        appender.stop();
    }
}
