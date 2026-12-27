package io.github.hh112ux.platform.knowledge.ingest;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.hh112ux.platform.common.FailureCode;
import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.spi.DocumentParserSpi;
import io.github.hh112ux.platform.storage.ObjectStorageService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "platform.ingestion.enabled", havingValue = "true", matchIfMissing = true)
class KnowledgeUploadTaskWorker {
    private static final Logger log = LoggerFactory.getLogger("platform.ingestion");
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final TenantScope scope;
    private final ObjectStorageService objects;
    private final KnowledgeFileScanner scanner;
    private final DocumentParserSpi parser;
    private final KnowledgeService knowledge;
    private final IngestionProperties properties;
    private final String workerId;
    private final Semaphore slots;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Object lifecycle = new Object();
    private final AtomicBoolean accepting = new AtomicBoolean(true);

    KnowledgeUploadTaskWorker(JdbcClient jdbc, TransactionTemplate transactions, TenantScope scope,
                              ObjectStorageService objects, KnowledgeFileScanner scanner,
                              DocumentParserSpi parser, KnowledgeService knowledge,
                              IngestionProperties properties,
                              @Value("${HOSTNAME:local-worker}") String hostname) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.scope = scope;
        this.objects = objects;
        this.scanner = scanner;
        this.parser = parser;
        this.knowledge = knowledge;
        this.properties = properties;
        this.workerId = hostname + "-" + UUID.randomUUID().toString().substring(0, 8);
        this.slots = new Semaphore(properties.maximumParallelTasks(), true);
    }

    @Scheduled(fixedDelayString = "${platform.ingestion.poll-interval:PT1S}")
    void poll() {
        if (!accepting.get() || !slots.tryAcquire()) {
            return;
        }
        try {
            synchronized (lifecycle) {
                if (!accepting.get()) {
                    slots.release();
                    return;
                }
                Optional<Claim> claim = claim();
                if (claim.isEmpty()) {
                    slots.release();
                    return;
                }
                executor.execute(() -> execute(claim.orElseThrow()));
            }
        } catch (RuntimeException exception) {
            slots.release();
            log.warn("Ingestion worker could not claim a task errorCategory=internal");
        }
    }

    private Optional<Claim> claim() {
        return transactions.execute(status ->
                jdbc.sql("select * from platform_claim_upload_task(:worker, :seconds, :maximum)")
                        .param("worker", workerId)
                        .param("seconds", (int) properties.leaseDuration().toSeconds())
                        .param("maximum", properties.maximumParallelTasksPerTenant())
                        .query((row, index) -> new Claim(row.getObject("task_id", UUID.class),
                                row.getString("task_tenant"), row.getString("task_application"),
                                row.getString("task_space_key"), row.getString("task_source_key"),
                                row.getString("task_title"), row.getBoolean("task_restricted"),
                                row.getObject("task_object", UUID.class), row.getString("task_created_by"),
                                row.getInt("task_attempt"), row.getInt("task_maximum_attempts"),
                                row.getLong("task_epoch"),
                                row.getObject("task_lease_expires_at", java.time.OffsetDateTime.class).toInstant()))
                        .optional());
    }

    private void execute(Claim claim) {
        AtomicBoolean done = new AtomicBoolean();
        AtomicBoolean leaseLost = new AtomicBoolean();
        long renewMillis = Math.max(1000, properties.leaseDuration().toMillis() / 3);
        Thread renewer = Thread.ofVirtual().start(() -> {
            while (!done.get()) {
                try {
                    Thread.sleep(renewMillis);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (done.get()) {
                    return;
                }
                try {
                    if (!renew(claim)) {
                        leaseLost.set(true);
                        return;
                    }
                } catch (RuntimeException renewFailure) {
                    log.warn("Upload lease renewal failed taskId={} errorCategory=internal", claim.taskId());
                }
            }
        });
        try {
            Caller actor = new Caller(claim.tenant(), claim.application(), claim.createdBy(),
                    Set.of("knowledge.manage", "knowledge.read"));
            var content = objects.read(actor, claim.object());
            scanner.check(content.bytes());
            var parsed = parser.parseDocument(content.object().filename(), content.bytes());
            if (leaseLost.get()) {
                throw ApiException.unavailable("UPLOAD_LEASE_LOST", "The upload worker lease is no longer valid.");
            }
            complete(claim, content.object(), parsed);
        } catch (RuntimeException exception) {
            boolean permanent = exception instanceof ApiException api
                    && api.status().is4xxClientError()
                    && api.status().value() != 408 && api.status().value() != 425
                    && api.status().value() != 429;
            boolean retryable = !permanent;
            String code = exception instanceof ApiException api ? FailureCode.safe(api.code()) : "UPLOAD_PROCESSING_FAILED";
            try {
                fail(claim, retryable, code);
            } catch (RuntimeException persistenceFailure) {
                log.error("Upload failure state could not be persisted taskId={} errorCategory=internal", claim.taskId());
            }
        } finally {
            done.set(true);
            renewer.interrupt();
            slots.release();
        }
    }

    private boolean renew(Claim claim) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            scope.activate(claim.tenant(), claim.application());
            return jdbc.sql("""
                    select platform_renew_upload_task(:id, :worker, :epoch, :seconds)
                    """).param("id", claim.taskId()).param("worker", workerId).param("epoch", claim.epoch())
                    .param("seconds", (int) properties.leaseDuration().toSeconds())
                    .query(Boolean.class).single();
        }));
    }

    private void complete(Claim claim, ObjectStorageService.StoredObject object,
                          DocumentParserSpi.ParsedDocument parsed) {
        transactions.executeWithoutResult(status -> {
            scope.activate(claim.tenant(), claim.application());
            requireOwned(claim);
            Caller actor = new Caller(claim.tenant(), claim.application(), claim.createdBy(),
                    Set.of("knowledge.manage", "knowledge.read"));
            var document = knowledge.upsertDocument(actor, claim.spaceKey(), new KnowledgeDocumentRequest(
                    claim.sourceKey(), claim.title(), "object:sha256:" + object.sha256(), parsed.text()),
                    claim.restricted());
            jdbc.sql("""
                    insert into knowledge_document_object_links
                        (tenant_id, application_id, document_id, revision, object_id)
                    values (:tenant, :app, :document, :revision, :object)
                    on conflict (document_id, revision) do nothing
                    """).param("tenant", claim.tenant()).param("app", claim.application())
                    .param("document", document.documentId()).param("revision", document.revision())
                    .param("object", object.objectId()).update();
            int updated = jdbc.sql("""
                    update knowledge_upload_tasks
                    set status = 'SUCCEEDED', document_id = :document, document_revision = :revision,
                        lease_owner = NULL, lease_expires_at = NULL, error_code = NULL,
                        completed_at = clock_timestamp(), updated_at = clock_timestamp()
                    where task_id = :id and status = 'RUNNING' and lease_owner = :worker
                      and lease_epoch = :epoch and lease_expires_at > clock_timestamp()
                    """).param("document", document.documentId()).param("revision", document.revision())
                    .param("id", claim.taskId()).param("worker", workerId).param("epoch", claim.epoch()).update();
            if (updated != 1) {
                throw new IllegalStateException("Upload task lost its lease before publication.");
            }
        });
    }

    private void fail(Claim claim, boolean retryable, String code) {
        transactions.executeWithoutResult(status -> {
            scope.activate(claim.tenant(), claim.application());
            boolean retry = retryable && claim.attempt() < claim.maximumAttempts();
            jdbc.sql("""
                    update knowledge_upload_tasks
                    set status = :status, retryable = :retryable, error_code = :code,
                        available_at = :available, completed_at = case when :status = 'FAILED'
                            then clock_timestamp() else NULL end,
                        lease_owner = NULL, lease_expires_at = NULL, updated_at = clock_timestamp()
                    where task_id = :id and status = 'RUNNING' and lease_owner = :worker
                      and lease_epoch = :epoch and lease_expires_at > clock_timestamp()
                    """).param("status", retry ? "QUEUED" : "FAILED").param("retryable", retryable)
                    .param("code", code.length() > 96 ? code.substring(0, 96) : code)
                    .param("available", Instant.now().plus(backoff(claim.attempt())).atOffset(ZoneOffset.UTC))
                    .param("id", claim.taskId()).param("worker", workerId).param("epoch", claim.epoch()).update();
        });
    }

    private void requireOwned(Claim claim) {
        boolean owned = jdbc.sql("""
                select exists(select 1 from knowledge_upload_tasks
                    where task_id = :id and status = 'RUNNING' and lease_owner = :worker
                      and lease_epoch = :epoch and lease_expires_at > clock_timestamp())
                """).param("id", claim.taskId()).param("worker", workerId).param("epoch", claim.epoch())
                .query(Boolean.class).single();
        if (!owned) {
            throw ApiException.unavailable("UPLOAD_LEASE_LOST", "The upload worker lease is no longer valid.");
        }
    }

    private static Duration backoff(int attempt) {
        long seconds = Math.min(900, 15L * (1L << Math.min(Math.max(attempt - 1, 0), 6)));
        return Duration.ofSeconds(seconds);
    }

    @PreDestroy
    void shutdown() {
        synchronized (lifecycle) {
            accepting.set(false);
            executor.shutdown();
        }
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private record Claim(UUID taskId, String tenant, String application, String spaceKey, String sourceKey,
                         String title, boolean restricted, UUID object, String createdBy, int attempt,
                         int maximumAttempts, long epoch, Instant leaseExpiresAt) {}
}
