package io.github.hh112ux.platform.access;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import io.github.hh112ux.platform.common.ApiException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Service
public class IdpRevocationSyncService {

    private static final HexFormat HEX = HexFormat.of();

    private final IdpSyncProperties properties;
    private final JdbcClient jdbc;
    private final TenantScope tenantScope;
    private final TransactionTemplate transactions;
    private final SubjectAccessService subjectAccess;
    private final ObjectMapper mapper;
    private final MeterRegistry metrics;
    private final Clock clock;

    @Autowired
    public IdpRevocationSyncService(IdpSyncProperties properties, JdbcClient jdbc,
                                    TenantScope tenantScope, TransactionTemplate transactions,
                                    SubjectAccessService subjectAccess, ObjectMapper mapper,
                                    MeterRegistry metrics) {
        this(properties, jdbc, tenantScope, transactions, subjectAccess, mapper, metrics,
                Clock.systemUTC());
    }

    IdpRevocationSyncService(IdpSyncProperties properties, JdbcClient jdbc,
                            TenantScope tenantScope, TransactionTemplate transactions,
                            SubjectAccessService subjectAccess, ObjectMapper mapper,
                            MeterRegistry metrics, Clock clock) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.tenantScope = tenantScope;
        this.transactions = transactions;
        this.subjectAccess = subjectAccess;
        this.mapper = mapper;
        this.metrics = metrics;
        this.clock = clock;
    }

    public IdpRevocationEventResponse receive(String keyId, String timestampHeader,
                                               String eventIdHeader, String signature,
                                               byte[] body) {
        if (!properties.enabled()) {
            throw ApiException.notFound("IDP_SYNC_DISABLED",
                    "The IdP revocation event connector is disabled.");
        }
        if (body == null || body.length > properties.maximumBodyBytes()) {
            reject("body", HttpStatus.PAYLOAD_TOO_LARGE, "IDP_EVENT_TOO_LARGE",
                    "The revocation event payload exceeds the configured limit.");
        }
        Instant receivedAt = clock.instant();
        verifySignature(keyId, timestampHeader, eventIdHeader, signature, body, receivedAt);
        IdpRevocationEvent event = parse(body);
        validate(event, eventIdHeader, receivedAt);
        Duration propagation = Duration.between(event.occurredAt(), receivedAt);
        if (propagation.isNegative()) {
            propagation = Duration.ZERO;
        }
        String action = event.action().toUpperCase(java.util.Locale.ROOT);
        IdpRevocationEventResponse response = transactions.execute(status -> apply(event, action));
        if (response == null) {
            throw new IllegalStateException("The revocation event transaction returned no result.");
        }
        String result = response.duplicate() ? "duplicate"
                : response.outOfOrder() ? "out_of_order" : "applied";
        Counter.builder("platform.idp.revocation.events")
                .tags("result", result, "action", action)
                .register(metrics).increment();
        Timer.builder("platform.idp.revocation.propagation")
                .tags("result", result, "action", action)
                .register(metrics).record(propagation);
        return response;
    }

    private IdpRevocationEventResponse apply(IdpRevocationEvent event, String action) {
        String tenantId = event.tenantId();
        String applicationId = event.applicationId();
        String subjectId = event.subjectId();
        String reason = SubjectAccessService.normalizeReason(event.reason());
        boolean blocked = "REVOKE".equals(action);
        String fingerprint = fingerprint(event, reason, action);
        tenantScope.activate(tenantId, applicationId);

        Integer applicationExists = jdbc.sql("""
                select 1 from platform_applications
                 where tenant_id = :tenantId and application_id = :applicationId
                """).param("tenantId", tenantId).param("applicationId", applicationId)
                .query(Integer.class).optional().orElse(null);
        if (applicationExists == null) {
            reject("application", HttpStatus.UNPROCESSABLE_ENTITY,
                    "IDP_APPLICATION_UNKNOWN",
                    "The event references an application that is not registered.");
        }

        Optional<ExistingEvent> existing = existing(event);
        if (existing.isPresent()) {
            return duplicateResponse(event, existing.orElseThrow(), fingerprint);
        }

        boolean outOfOrder = isOutOfOrder(event);
        String changedBy = "idp:" + properties.connectorName();
        int inserted = jdbc.sql("""
                insert into platform_subject_access_decisions
                    (tenant_id, application_id, subject_id, blocked, reason, source, changed_by,
                     changed_at, received_at, event_id, source_sequence, event_fingerprint)
                values (:tenantId, :applicationId, :subjectId, :blocked, :reason, 'IDP', :changedBy,
                        :changedAt, :receivedAt, :eventId, :sequence, :fingerprint)
                on conflict (tenant_id, application_id, event_id)
                    where event_id is not null
                    do nothing
                """)
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("subjectId", subjectId).param("blocked", blocked).param("reason", reason)
                .param("changedBy", changedBy)
                .param("changedAt", OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC))
                .param("receivedAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .param("eventId", event.eventId())
                .param("sequence", event.sequence()).param("fingerprint", fingerprint)
                .update();
        if (inserted == 0) {
            ExistingEvent raced = existing(event).orElseThrow(
                    () -> new IllegalStateException("Revocation event idempotency record disappeared."));
            return duplicateResponse(event, raced, fingerprint);
        }
        jdbc.sql("""
                insert into platform_audit_events
                    (tenant_id, application_id, actor, action, resource_type, resource_id, detail)
                values (:tenantId, :applicationId, :actor, :action, 'SUBJECT_ACCESS', :subjectId,
                        jsonb_build_object('blocked', :blocked, 'reason', :reason, 'source', 'IDP',
                                           'eventId', :eventId, 'connector', :connector,
                                           'sequence', :sequence))
                """)
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("actor", changedBy)
                .param("action", blocked ? "SUBJECT_ACCESS_REVOKED" : "SUBJECT_ACCESS_RESTORED")
                .param("subjectId", subjectId).param("blocked", blocked).param("reason", reason)
                .param("eventId", event.eventId()).param("connector", properties.connectorName())
                .param("sequence", event.sequence()).update();
        return new IdpRevocationEventResponse(event.eventId(), false, !outOfOrder, outOfOrder,
                subjectAccess.currentState(tenantId, applicationId, subjectId));
    }

    private IdpRevocationEventResponse duplicateResponse(IdpRevocationEvent event,
                                                         ExistingEvent existing,
                                                         String fingerprint) {
        if (!existing.fingerprint().equals(fingerprint)
                || existing.blocked() != "REVOKE".equals(event.action().toUpperCase(java.util.Locale.ROOT))) {
            reject("conflict", HttpStatus.CONFLICT, "IDP_EVENT_CONFLICT",
                    "The event identifier was already used with different event content.");
        }
        return new IdpRevocationEventResponse(event.eventId(), true, false, false,
                subjectAccess.currentState(event.tenantId(), event.applicationId(), event.subjectId()));
    }

    private Optional<ExistingEvent> existing(IdpRevocationEvent event) {
        return jdbc.sql("""
                select blocked, event_fingerprint
                  from platform_subject_access_decisions
                 where tenant_id = :tenantId and application_id = :applicationId
                   and event_id = :eventId
                """)
                .param("tenantId", event.tenantId())
                .param("applicationId", event.applicationId())
                .param("eventId", event.eventId())
                .query((rows, row) -> new ExistingEvent(rows.getBoolean("blocked"),
                        rows.getString("event_fingerprint").strip()))
                .optional();
    }

    private boolean isOutOfOrder(IdpRevocationEvent event) {
        Optional<DecisionOrder> latest = jdbc.sql(SubjectAccessService.LATEST_TIMESTAMP)
                .param("tenantId", event.tenantId())
                .param("applicationId", event.applicationId())
                .param("subject", event.subjectId())
                .query((rows, row) -> new DecisionOrder(
                        rows.getObject("changed_at", java.time.OffsetDateTime.class).toInstant(),
                        rows.getObject("source_sequence", Long.class)))
                .optional();
        if (latest.isEmpty()) {
            return false;
        }
        DecisionOrder order = latest.orElseThrow();
        if (event.occurredAt().isBefore(order.changedAt())) {
            return true;
        }
        return event.occurredAt().equals(order.changedAt())
                && order.sequence() != null && event.sequence() < order.sequence();
    }

    private void verifySignature(String keyId, String timestampHeader, String eventIdHeader,
                                 String signature, byte[] body, Instant receivedAt) {
        String secret = properties.secretFor(keyId);
        if (secret == null || timestampHeader == null || eventIdHeader == null || signature == null
                || !timestampHeader.matches("[0-9]{1,12}")
                || eventIdHeader.isBlank() || eventIdHeader.length() > 256
                || eventIdHeader.chars().anyMatch(Character::isISOControl)
                || !signature.matches("v1=[0-9a-f]{64}")) {
            reject("signature", HttpStatus.UNAUTHORIZED, "IDP_SIGNATURE_INVALID",
                    "The IdP event signature or headers are invalid.");
        }
        Instant assertedAt;
        try {
            assertedAt = Instant.ofEpochSecond(Long.parseLong(timestampHeader));
        } catch (RuntimeException invalid) {
            reject("signature", HttpStatus.UNAUTHORIZED, "IDP_SIGNATURE_INVALID",
                    "The IdP event signature or headers are invalid.");
            return;
        }
        if (assertedAt.isAfter(receivedAt.plus(properties.maximumClockSkew()))
                || assertedAt.isBefore(receivedAt.minus(properties.maximumClockSkew()))) {
            reject("timestamp", HttpStatus.UNAUTHORIZED, "IDP_SIGNATURE_EXPIRED",
                    "The signed event timestamp is outside the accepted replay window.");
        }
        String canonical = timestampHeader + "\n" + eventIdHeader + "\n"
                + HEX.formatHex(sha256(body));
        byte[] expected;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            expected = mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException | IllegalArgumentException failure) {
            reject("signature", HttpStatus.UNAUTHORIZED, "IDP_SIGNATURE_INVALID",
                    "The IdP event signature or headers are invalid.");
            return;
        }
        byte[] supplied = HEX.parseHex(signature.substring(3));
        if (!MessageDigest.isEqual(expected, supplied)) {
            reject("signature", HttpStatus.UNAUTHORIZED, "IDP_SIGNATURE_INVALID",
                    "The IdP event signature or headers are invalid.");
        }
    }

    private IdpRevocationEvent parse(byte[] body) {
        try {
            IdpRevocationEvent event = mapper.readValue(body, IdpRevocationEvent.class);
            if (event == null) {
                throw new IllegalArgumentException("empty event");
            }
            return event;
        } catch (RuntimeException invalid) {
            reject("payload", HttpStatus.BAD_REQUEST, "IDP_EVENT_INVALID",
                    "The IdP revocation event payload is invalid.");
            throw new IllegalStateException("unreachable");
        }
    }

    private void validate(IdpRevocationEvent event, String eventIdHeader, Instant receivedAt) {
        if (!validEventId(eventIdHeader) || !eventIdHeader.equals(event.eventId())) {
            reject("event_id", HttpStatus.BAD_REQUEST, "IDP_EVENT_ID_MISMATCH",
                    "The event identifier header must match the signed payload.");
        }
        String action = event.action() == null ? "" : event.action().toUpperCase(java.util.Locale.ROOT);
        if (!action.equals("REVOKE") && !action.equals("RESTORE")) {
            reject("payload", HttpStatus.BAD_REQUEST, "IDP_EVENT_INVALID",
                    "The IdP revocation event payload is invalid.");
        }
        if (!validIdentifier(event.tenantId(), 128) || !validIdentifier(event.applicationId(), 128)) {
            reject("payload", HttpStatus.BAD_REQUEST, "IDP_EVENT_INVALID",
                    "The IdP revocation event payload is invalid.");
        }
        try {
            SubjectAccessService.validateSubject(event.subjectId());
        } catch (ApiException invalid) {
            reject("payload", HttpStatus.BAD_REQUEST, "IDP_EVENT_INVALID",
                    "The IdP revocation event payload is invalid.");
        }
        if (event.sequence() == null || event.sequence() < 0
                || event.occurredAt() == null
                || event.occurredAt().isAfter(receivedAt.plus(properties.maximumClockSkew()))) {
            reject("payload", HttpStatus.BAD_REQUEST, "IDP_EVENT_INVALID",
                    "The IdP revocation event payload is invalid.");
        }
        if (Duration.between(event.occurredAt(), receivedAt).compareTo(properties.maximumEventAge()) > 0) {
            reject("stale_event", HttpStatus.UNPROCESSABLE_ENTITY, "IDP_EVENT_TOO_OLD",
                    "The revocation event is older than the configured replay retention.");
        }
        try {
            SubjectAccessService.normalizeReason(event.reason());
        } catch (ApiException invalid) {
            reject("payload", HttpStatus.BAD_REQUEST, "IDP_EVENT_INVALID",
                    "The IdP revocation event payload is invalid.");
        }
    }

    private void reject(String reason, HttpStatus status, String code, String message) {
        Counter.builder("platform.idp.revocation.events")
                .tags("result", "rejected", "reason", reason)
                .register(metrics).increment();
        throw new ApiException(status, code, message);
    }

    private static String fingerprint(IdpRevocationEvent event, String reason, String action) {
        String canonical = String.join("\u0000", event.eventId(), action, event.tenantId(),
                event.applicationId(), event.subjectId(),
                event.occurredAt().truncatedTo(ChronoUnit.NANOS).toString(),
                Long.toString(event.sequence()), reason);
        return HEX.formatHex(sha256(canonical.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable.", impossible);
        }
    }

    private static boolean validEventId(String value) {
        return value != null && !value.isBlank() && value.length() <= 256
                && value.equals(value.strip())
                && value.chars().noneMatch(Character::isISOControl);
    }

    private static boolean validIdentifier(String value, int maximum) {
        return value != null && !value.isBlank() && value.length() <= maximum
                && !"*".equals(value) && value.equals(value.strip())
                && value.chars().noneMatch(Character::isISOControl);
    }

    private record ExistingEvent(boolean blocked, String fingerprint) {
    }

    private record DecisionOrder(Instant changedAt, Long sequence) {
    }
}
