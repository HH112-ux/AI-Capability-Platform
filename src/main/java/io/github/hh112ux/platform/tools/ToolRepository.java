package io.github.hh112ux.platform.tools;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
public class ToolRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final TenantScope tenantScope;
    private final TransactionTemplate transactions;

    public ToolRepository(JdbcClient jdbc, ObjectMapper mapper, TenantScope tenantScope,
                          TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.tenantScope = tenantScope;
        this.transactions = transactions;
    }

    public ToolView register(Caller caller, ToolRegistrationRequest request) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            String lockKey = caller.tenantId() + "\u001f" + caller.applicationId() + "\u001f" + request.toolKey();
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))").param("lockKey", lockKey).query().singleRow();
            int version = jdbc.sql("select coalesce(max(version), 0) + 1 from platform_tools "
                            + "where tenant_id = :tenantId and application_id = :applicationId and tool_key = :toolKey")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("toolKey", request.toolKey()).query(Integer.class).single();
            UUID toolId = UUID.randomUUID();
            try {
                jdbc.sql("insert into platform_tools (tool_id, tenant_id, application_id, tool_key, version, name, description, effect, endpoint, input_schema, output_schema, timeout_seconds, max_response_characters, created_by) "
                                + "values (:id, :tenantId, :applicationId, :toolKey, :version, :name, :description, :effect, :endpoint, cast(:inputSchema as jsonb), cast(:outputSchema as jsonb), :timeout, :maxResponse, :actor)")
                        .param("id", toolId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                        .param("toolKey", request.toolKey()).param("version", version).param("name", request.name())
                        .param("description", request.description()).param("effect", request.effect().name())
                        .param("endpoint", request.endpoint()).param("inputSchema", request.inputSchema())
                        .param("outputSchema", request.outputSchema()).param("timeout", request.timeoutSeconds())
                        .param("maxResponse", request.maxResponseCharacters()).param("actor", caller.subject()).update();
                jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) "
                                + "values (:tenantId, :applicationId, :actor, 'TOOL_REGISTERED', 'TOOL', :id, "
                                + "jsonb_build_object('toolKey', :toolKey, 'version', :version, 'effect', :effect))")
                        .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                        .param("actor", caller.subject()).param("id", toolId.toString()).param("toolKey", request.toolKey())
                        .param("version", version).param("effect", request.effect().name()).update();
                return get(caller, toolId).orElseThrow();
            } catch (DuplicateKeyException exception) {
                throw ApiException.conflict("TOOL_REGISTRATION_CONFLICT", "The tool registration changed concurrently. Retry the registration.");
            }
        });
    }

    public List<ToolView> list(Caller caller) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return jdbc.sql("select tool_id, tool_key, version, name, description, effect, endpoint, input_schema::text, output_schema::text, timeout_seconds, max_response_characters, status, created_by, created_at, updated_at "
                            + "from platform_tools where tenant_id = :tenantId and application_id = :applicationId and status = 'ACTIVE' "
                            + "order by tool_key, version")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .query((row, index) -> toolRow(row)).list();
        });
    }

    public ToolView requireActive(Caller caller, String toolKey, int version) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return jdbc.sql("select tool_id, tool_key, version, name, description, effect, endpoint, input_schema::text, output_schema::text, timeout_seconds, max_response_characters, status, created_by, created_at, updated_at "
                            + "from platform_tools where tenant_id = :tenantId and application_id = :applicationId "
                            + "and tool_key = :toolKey and version = :version and status = 'ACTIVE' for share")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("toolKey", toolKey).param("version", version).query((row, index) -> toolRow(row)).optional()
                    .orElseThrow(() -> ApiException.notFound("TOOL_NOT_FOUND", "The registered tool is unavailable."));
        });
    }

    public void disable(Caller caller, String toolKey, int version) {
        transactions.executeWithoutResult(status -> {
            tenantScope.activate(caller);
            int changed = jdbc.sql("update platform_tools set status = 'DISABLED', updated_at = clock_timestamp() "
                            + "where tenant_id = :tenantId and application_id = :applicationId and tool_key = :toolKey and version = :version and status = 'ACTIVE'")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("toolKey", toolKey).param("version", version).update();
            if (changed != 1) {
                throw ApiException.notFound("TOOL_NOT_FOUND", "The registered tool is unavailable.");
            }
            jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) "
                            + "select tenant_id, application_id, :actor, 'TOOL_DISABLED', 'TOOL', tool_id::text, "
                            + "jsonb_build_object('toolKey', tool_key, 'version', version) from platform_tools "
                            + "where tenant_id = :tenantId and application_id = :applicationId and tool_key = :toolKey and version = :version")
                    .param("actor", caller.subject()).param("tenantId", caller.tenantId())
                    .param("applicationId", caller.applicationId()).param("toolKey", toolKey).param("version", version).update();
        });
    }

    public InvocationStart start(Caller caller, ToolView tool, String idempotencyKey,
                                 String requestHash, JsonNode input) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            String lockKey = caller.tenantId() + "\u001f" + caller.applicationId() + "\u001f" + tool.toolId()
                    + "\u001f" + caller.subject() + "\u001f" + idempotencyKey;
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))").param("lockKey", lockKey).query().singleRow();
            InvocationRow existing = jdbc.sql("select invocation_id, tool_key, tool_version, status, output_json::text, validation_json::text, provider_status, error_code, error_message, started_at, completed_at, request_hash, lease_epoch, lease_expires_at from platform_tool_invocations where tenant_id = :tenantId and application_id = :applicationId and tool_key = :toolKey and tool_version = :version and requested_by = :actor and idempotency_key = :idempotencyKey for update")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("toolKey", tool.toolKey()).param("version", tool.version()).param("actor", caller.subject())
                    .param("idempotencyKey", idempotencyKey).query((row, index) -> new InvocationRow(
                            invocationRow(row), row.getString("request_hash"), row.getLong("lease_epoch"),
                            row.getObject("lease_expires_at", OffsetDateTime.class))).optional().orElse(null);
            if (existing != null) {
                ToolInvocationResponse response = existing.response();
                if (!existing.requestHash().equals(requestHash)) {
                    throw ApiException.conflict("IDEMPOTENCY_CONFLICT", "This idempotency key already exists for a different tool request.");
                }
                if ("RUNNING".equals(response.status()) && existing.leaseExpiresAt().isAfter(OffsetDateTime.now(java.time.ZoneOffset.UTC))) {
                    throw ApiException.conflict("TOOL_INVOCATION_IN_PROGRESS", "An invocation with this idempotency key is still running.");
                }
                if ("RUNNING".equals(response.status())) {
                    int claimed = jdbc.sql("update platform_tool_invocations set lease_epoch = lease_epoch + 1, lease_expires_at = clock_timestamp() + make_interval(secs => :leaseSeconds) where invocation_id = :id and status = 'RUNNING' and lease_epoch = :epoch and lease_expires_at <= clock_timestamp()")
                            .param("leaseSeconds", tool.timeoutSeconds() + 10).param("id", response.invocationId())
                            .param("epoch", existing.leaseEpoch()).update();
                    if (claimed != 1) {
                        throw ApiException.conflict("TOOL_INVOCATION_IN_PROGRESS", "An invocation with this idempotency key is still running.");
                    }
                    return new InvocationStart(response, false, existing.leaseEpoch() + 1);
                }
                return new InvocationStart(response, true, existing.leaseEpoch());
            }
            UUID invocationId = UUID.randomUUID();
            jdbc.sql("insert into platform_tool_invocations (invocation_id, tenant_id, application_id, tool_id, tool_key, tool_version, requested_by, idempotency_key, request_hash, input_json, lease_expires_at) "
                            + "values (:id, :tenantId, :applicationId, :toolId, :toolKey, :version, :actor, :idempotencyKey, :requestHash, cast(:input as jsonb), clock_timestamp() + make_interval(secs => :leaseSeconds))")
                    .param("id", invocationId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("toolId", tool.toolId()).param("toolKey", tool.toolKey()).param("version", tool.version())
                    .param("actor", caller.subject()).param("idempotencyKey", idempotencyKey).param("requestHash", requestHash)
                    .param("leaseSeconds", tool.timeoutSeconds() + 10)
                    .param("input", input.toString()).update();
            jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) "
                            + "values (:tenantId, :applicationId, :actor, 'TOOL_INVOCATION_ACCEPTED', 'TOOL_INVOCATION', :id, "
                            + "jsonb_build_object('toolKey', :toolKey, 'version', :version, 'requestHash', :requestHash))")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("actor", caller.subject())
                    .param("id", invocationId.toString()).param("toolKey", tool.toolKey()).param("version", tool.version())
                    .param("requestHash", requestHash).update();
            return new InvocationStart(invocation(caller, tool.toolKey(), tool.version(), idempotencyKey).orElseThrow(), false, 1);
        });
    }

    public ToolInvocationResponse complete(Caller caller, UUID invocationId, JsonNode output,
                                           JsonNode validation, int providerStatus, long leaseEpoch) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            int changed = jdbc.sql("update platform_tool_invocations set status = 'SUCCEEDED', output_json = cast(:output as jsonb), validation_json = cast(:validation as jsonb), provider_status = :providerStatus, completed_at = clock_timestamp() where invocation_id = :id and tenant_id = :tenantId and application_id = :applicationId and status = 'RUNNING' and lease_epoch = :epoch and lease_expires_at > clock_timestamp()")
                    .param("output", output.toString()).param("validation", validation.toString()).param("providerStatus", providerStatus)
                    .param("id", invocationId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("epoch", leaseEpoch).update();
            if (changed != 1) {
                throw ApiException.conflict("TOOL_INVOCATION_STATE_CHANGED", "The tool invocation is no longer running.");
            }
            jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) values (:tenantId, :applicationId, :actor, 'TOOL_INVOCATION_COMPLETED', 'TOOL_INVOCATION', :id, jsonb_build_object('providerStatus', :providerStatus))")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("actor", caller.subject())
                    .param("id", invocationId.toString()).param("providerStatus", providerStatus).update();
            return requireInvocation(caller, invocationId);
        });
    }

    public ToolInvocationResponse fail(Caller caller, UUID invocationId, String errorCode, String errorMessage,
                                       Integer providerStatus, JsonNode validation, long leaseEpoch) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            int changed = jdbc.sql("update platform_tool_invocations set status = 'FAILED', error_code = :errorCode, error_message = :errorMessage, provider_status = :providerStatus, validation_json = cast(:validation as jsonb), completed_at = clock_timestamp() where invocation_id = :id and tenant_id = :tenantId and application_id = :applicationId and status = 'RUNNING' and lease_epoch = :epoch and lease_expires_at > clock_timestamp()")
                    .param("errorCode", errorCode).param("errorMessage", clip(errorMessage)).param("providerStatus", providerStatus)
                    .param("validation", validation == null ? null : validation.toString()).param("id", invocationId)
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("epoch", leaseEpoch).update();
            if (changed != 1) {
                throw ApiException.conflict("TOOL_INVOCATION_STATE_CHANGED", "The tool invocation is no longer running.");
            }
            jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) values (:tenantId, :applicationId, :actor, 'TOOL_INVOCATION_FAILED', 'TOOL_INVOCATION', :id, jsonb_build_object('errorCode', :errorCode))")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("actor", caller.subject())
                    .param("id", invocationId.toString()).param("errorCode", errorCode).update();
            return requireInvocation(caller, invocationId);
        });
    }

    public ToolInvocationResponse requireInvocation(Caller caller, UUID invocationId) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return jdbc.sql("select invocation_id, tool_key, tool_version, status, output_json::text, validation_json::text, provider_status, error_code, error_message, started_at, completed_at from platform_tool_invocations where invocation_id = :id and tenant_id = :tenantId and application_id = :applicationId and (:readAll or requested_by = :actor)")
                    .param("id", invocationId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("readAll", caller.can("tools.read.all")).param("actor", caller.subject())
                    .query((row, index) -> invocationRow(row)).optional().orElseThrow(() ->
                            ApiException.notFound("TOOL_INVOCATION_NOT_FOUND", "The tool invocation does not exist."));
        });
    }

    private Optional<ToolInvocationResponse> invocation(Caller caller, String toolKey, int version, String key) {
        return jdbc.sql("select invocation_id, tool_key, tool_version, status, output_json::text, validation_json::text, provider_status, error_code, error_message, started_at, completed_at from platform_tool_invocations where tenant_id = :tenantId and application_id = :applicationId and tool_key = :toolKey and tool_version = :version and requested_by = :actor and idempotency_key = :idempotencyKey")
                .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("toolKey", toolKey)
                .param("version", version).param("actor", caller.subject()).param("idempotencyKey", key)
                .query((row, index) -> invocationRow(row)).optional();
    }

    private Optional<ToolView> get(Caller caller, UUID toolId) {
        tenantScope.activate(caller);
        return jdbc.sql("select tool_id, tool_key, version, name, description, effect, endpoint, input_schema::text, output_schema::text, timeout_seconds, max_response_characters, status, created_by, created_at, updated_at from platform_tools where tool_id = :id and tenant_id = :tenantId and application_id = :applicationId")
                .param("id", toolId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                .query((row, index) -> toolRow(row)).optional();
    }

    private ToolView toolRow(java.sql.ResultSet row) throws java.sql.SQLException {
        return new ToolView(row.getObject("tool_id", UUID.class), row.getString("tool_key"), row.getInt("version"),
                row.getString("name"), row.getString("description"), ToolEffect.valueOf(row.getString("effect")),
                row.getString("endpoint"), read(row.getString("input_schema")), read(row.getString("output_schema")),
                row.getInt("timeout_seconds"), row.getInt("max_response_characters"), row.getString("status"),
                row.getString("created_by"), row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    private ToolInvocationResponse invocationRow(java.sql.ResultSet row) throws java.sql.SQLException {
        return new ToolInvocationResponse(row.getObject("invocation_id", UUID.class), row.getString("tool_key"),
                row.getInt("tool_version"), row.getString("status"), nullable(row.getString("output_json")),
                nullable(row.getString("validation_json")), (Integer) row.getObject("provider_status"),
                row.getString("error_code"), row.getString("error_message"),
                row.getObject("started_at", OffsetDateTime.class).toInstant(),
                row.getObject("completed_at", OffsetDateTime.class) == null ? null
                        : row.getObject("completed_at", OffsetDateTime.class).toInstant());
    }

    private JsonNode read(String value) {
        try {
            return mapper.readTree(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("A stored tool schema is not valid JSON.", exception);
        }
    }

    private JsonNode nullable(String value) {
        return value == null ? null : read(value);
    }

    private String clip(String value) {
        String message = value == null ? "" : value;
        return message.length() <= 2000 ? message : message.substring(0, 2000);
    }

    public record InvocationStart(ToolInvocationResponse response, boolean existing, long leaseEpoch) {
    }

    private record InvocationRow(ToolInvocationResponse response, String requestHash,
                                 long leaseEpoch, OffsetDateTime leaseExpiresAt) {
    }
}
