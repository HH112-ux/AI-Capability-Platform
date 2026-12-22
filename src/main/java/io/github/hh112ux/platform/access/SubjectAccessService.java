package io.github.hh112ux.platform.access;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;

import io.github.hh112ux.platform.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class SubjectAccessService {

    private static final String LATEST = """
            select decision_id, blocked, reason, source, changed_by, changed_at
              from platform_subject_access_decisions
             where tenant_id = :tenantId and application_id = :applicationId and subject_id = :subject
             order by changed_at desc, source_sequence desc nulls last, decision_id desc
             limit 1
            """;

    static final String LATEST_TIMESTAMP = """
            select changed_at, source_sequence
              from platform_subject_access_decisions
             where tenant_id = :tenantId and application_id = :applicationId and subject_id = :subject
             order by changed_at desc, source_sequence desc nulls last, decision_id desc
             limit 1
            """;

    private final JdbcClient jdbc;
    private final TenantScope tenantScope;
    private final TransactionTemplate transactions;

    public SubjectAccessService(JdbcClient jdbc, TenantScope tenantScope, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.tenantScope = tenantScope;
        this.transactions = transactions;
    }

    public Decision evaluate(String tenantId, String applicationId, String subject, Instant assertedAt) {
        return transactions.execute(status -> {
            tenantScope.activate(tenantId, applicationId);
            Optional<DecisionRow> latest = latestWithinScope(tenantId, applicationId, subject);
            if (latest.isEmpty()) {
                return Decision.ALLOWED;
            }
            DecisionRow row = latest.orElseThrow();
            if (row.blocked()) {
                return Decision.BLOCKED;
            }
            return assertedAt != null && !assertedAt.isAfter(row.changedAt())
                    ? Decision.STALE : Decision.ALLOWED;
        });
    }

    public void requireAvailable(String tenantId, String applicationId, String subject, Instant assertedAt) {
        Decision decision = evaluate(tenantId, applicationId, subject, assertedAt);
        if (decision == Decision.BLOCKED) {
            throw new ApiException(HttpStatus.FORBIDDEN, "SUBJECT_ACCESS_REVOKED",
                    "The subject's access to this application has been revoked.");
        }
        if (decision == Decision.STALE) {
            throw new ApiException(HttpStatus.FORBIDDEN, "SUBJECT_ACCESS_STALE",
                    "The credential or work item predates an access restoration. Reauthenticate or submit new work.");
        }
    }

    public SubjectAccessState state(Caller caller, String subject) {
        caller.require("platform.access.manage");
        validateSubject(subject);
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return stateWithinScope(caller.tenantId(), caller.applicationId(), subject,
                    latestWithinScope(caller.tenantId(), caller.applicationId(), subject));
        });
    }

    SubjectAccessState currentState(String tenantId, String applicationId, String subject) {
        return transactions.execute(status -> {
            tenantScope.activate(tenantId, applicationId);
            return stateWithinScope(tenantId, applicationId, subject,
                    latestWithinScope(tenantId, applicationId, subject));
        });
    }

    public SubjectAccessState change(Caller caller, String subject, boolean blocked, String reason) {
        caller.require("platform.access.manage");
        validateSubject(subject);
        String normalizedReason = normalizeReason(reason);
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            DecisionRow row = jdbc.sql("""
                    insert into platform_subject_access_decisions
                        (tenant_id, application_id, subject_id, blocked, reason, source, changed_by)
                    values (:tenantId, :applicationId, :subject, :blocked, :reason, 'API', :changedBy)
                    returning decision_id, blocked, reason, source, changed_by, changed_at
                    """)
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("subject", subject).param("blocked", blocked).param("reason", normalizedReason)
                    .param("changedBy", caller.subject())
                    .query((result, index) -> row(result)).single();
            jdbc.sql("""
                    insert into platform_audit_events
                        (tenant_id, application_id, actor, action, resource_type, resource_id, detail)
                    values (:tenantId, :applicationId, :actor, :action, 'SUBJECT_ACCESS', :subject,
                            jsonb_build_object('blocked', :blocked, 'reason', :reason, 'source', 'API'))
                    """)
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("actor", caller.subject())
                    .param("action", blocked ? "SUBJECT_ACCESS_REVOKED" : "SUBJECT_ACCESS_RESTORED")
                    .param("subject", subject).param("blocked", blocked).param("reason", normalizedReason).update();
            return stateWithinScope(caller.tenantId(), caller.applicationId(), subject, Optional.of(row));
        });
    }

    private Optional<DecisionRow> latestWithinScope(String tenantId, String applicationId, String subject) {
        return jdbc.sql(LATEST).param("tenantId", tenantId).param("applicationId", applicationId)
                .param("subject", subject).query((result, index) -> row(result)).optional();
    }

    private static DecisionRow row(java.sql.ResultSet result) throws java.sql.SQLException {
        return new DecisionRow(result.getBoolean("blocked"), result.getString("reason"),
                result.getString("source"), result.getString("changed_by"),
                result.getObject("changed_at", OffsetDateTime.class).toInstant());
    }

    static SubjectAccessState stateWithinScope(String tenantId, String applicationId,
                                                       String subject, Optional<DecisionRow> latest) {
        if (latest.isEmpty()) {
            return new SubjectAccessState(tenantId, applicationId, subject, false,
                    "", "NONE", null, null);
        }
        DecisionRow row = latest.orElseThrow();
        return new SubjectAccessState(tenantId, applicationId, subject, row.blocked(), row.reason(),
                row.source(), row.changedBy(), row.changedAt());
    }

    static void validateSubject(String subject) {
        if (subject == null || subject.isBlank() || !subject.equals(subject.strip())
                || subject.length() > 256 || "*".equals(subject)
                || subject.chars().anyMatch(Character::isISOControl)) {
            throw ApiException.badRequest("INVALID_SUBJECT", "The subject identifier is invalid.");
        }
    }

    static String normalizeReason(String reason) {
        String value = reason == null ? "" : reason.strip();
        if (value.length() > 500) {
            throw ApiException.badRequest("INVALID_SUBJECT_ACCESS_REASON", "The access decision reason exceeds 500 characters.");
        }
        return value;
    }

    public enum Decision { ALLOWED, BLOCKED, STALE }
    private record DecisionRow(boolean blocked, String reason, String source,
                               String changedBy, Instant changedAt) {
    }
}
