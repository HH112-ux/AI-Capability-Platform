package io.github.hh112ux.platform.knowledge.ingest;

import static org.mockito.Mockito.*;

import java.sql.ResultSet;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.common.LogProbe;
import io.github.hh112ux.platform.storage.ObjectStorageService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class IngestionLoggingTest {
    @Test
    void parserMetricRejectsUntrustedCode() {
        var meters = new SimpleMeterRegistry();
        try {
            var parser = new IsolatedFileParser(new ParserProperties("", Duration.ofSeconds(5), 1, 128),
                    meters, () -> { throw ApiException.badRequest(LogProbe.MARKER, LogProbe.MARKER); });
            org.junit.jupiter.api.Assertions.assertThrows(ApiException.class,
                    () -> parser.parse("sample.txt", new byte[]{65}));
            org.junit.jupiter.api.Assertions.assertEquals(1L,
                    meters.get("knowledge.parser.duration").tag("result", "UNCLASSIFIED").timer().count());
        } finally {
            meters.close();
        }
    }

    @Test
    void renewalAndFailureWriteKeepOnlyTaskId() throws Exception {
        var id = UUID.randomUUID();
        var row = mock(ResultSet.class);
        when(row.getObject("task_id", UUID.class)).thenReturn(id);
        when(row.getObject("task_object", UUID.class)).thenReturn(UUID.randomUUID());
        when(row.getObject("task_lease_expires_at", OffsetDateTime.class)).thenReturn(OffsetDateTime.now());
        when(row.getString(anyString())).thenReturn(LogProbe.MARKER);
        var jdbc = mock(JdbcClient.class);
        var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
        when(jdbc.sql(anyString())).thenReturn(statement);
        when(statement.query(org.mockito.ArgumentMatchers.<RowMapper<Object>>any())).thenAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(0);
            var mapped = mock(JdbcClient.MappedQuerySpec.class);
            var claim = mapper.mapRow(row, 0);
            when(mapped.optional()).thenReturn(Optional.of(claim));
            return mapped;
        });
        var transactions = mock(TransactionTemplate.class);
        when(transactions.execute(any())).thenAnswer(call ->
                call.<TransactionCallback<?>>getArgument(0).doInTransaction(null)).thenThrow(LogProbe.failure());
        doThrow(LogProbe.failure()).when(transactions).executeWithoutResult(any());
        var objects = mock(ObjectStorageService.class);
        try (var probe = new LogProbe("platform.ingestion")) {
            when(objects.read(any(), any())).thenAnswer(call -> {
                // Hold the read until the real renewal thread reports the injected SQL failure.
                probe.awaitEvent();
                throw LogProbe.failure();
            });
            var worker = new KnowledgeUploadTaskWorker(jdbc, transactions, null, objects, null, null, null,
                    new IngestionProperties(true, Duration.ofSeconds(1), Duration.ofSeconds(10), 1, 1), "test");
            try {
                worker.poll();
            } finally {
                worker.shutdown();
            }
            probe.check("Upload lease renewal failed taskId=" + id + " errorCategory=internal",
                    "Upload failure state could not be persisted taskId=" + id + " errorCategory=internal");
        }
    }

    @Test
    void claimFailure() {
        var transactions = mock(TransactionTemplate.class);
        when(transactions.execute(any())).thenThrow(LogProbe.failure());
        try (var probe = new LogProbe("platform.ingestion")) {
            var worker = new KnowledgeUploadTaskWorker(null, transactions, null, null, null, null, null,
                    new IngestionProperties(true, Duration.ofSeconds(1), Duration.ofMinutes(1), 1, 1), "test");
            try {
                worker.poll();
            } finally {
                worker.shutdown();
            }
            probe.check("Ingestion worker could not claim a task errorCategory=internal");
        }
    }
}
