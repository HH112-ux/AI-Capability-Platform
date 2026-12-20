package io.github.hh112ux.platform.catalog;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.access.TenantScope;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class CapabilityRepository {

    private static final RowMapper<CapabilityRelease> RELEASE_MAPPER = (row, index) -> new CapabilityRelease(
            row.getString("capability_id"), row.getInt("version"), row.getString("name"),
            CapabilityKind.valueOf(row.getString("kind")), row.getString("input_schema"),
            row.getString("output_schema"), row.getString("execution_plan"),
            row.getString("content_hash"), row.getString("release_description"),
            row.getObject("released_at", OffsetDateTime.class).toInstant());
    private static final RowMapper<ApplicationCapability> BINDING_MAPPER = (row, index) ->
            new ApplicationCapability(row.getString("application_id"), row.getString("capability_id"),
                    row.getInt("version"), row.getLong("binding_revision"), row.getString("status"),
                    row.getString("content_hash"), row.getString("contract_hash"), row.getString("text_model"),
                    row.getString("extraction_model"), row.getString("system_prompt"),
                    row.getInt("maximum_output_tokens"), row.getLong("budget_limit"),
                    row.getLong("daily_budget_limit"), row.getLong("daily_budget_spent"),
                    row.getInt("timeout_seconds"), row.getInt("revision"),
                    row.getObject("activated_at", OffsetDateTime.class).toInstant(), row.getString("activated_by"));

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final TenantScope tenantScope;

    public CapabilityRepository(JdbcClient jdbc, ObjectMapper objectMapper, TenantScope tenantScope) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.tenantScope = tenantScope;
    }

    public Map<String, Object> catalogLimits() {
        return Map.of("maximumOutputTokens", 8192, "maximumInputCharacters", 48000,
                "maximumFieldCount", 50, "maximumFieldDescriptionCharacters", 500);
    }

    public List<CapabilityRelease> releases(String tenantId) {
        return jdbc.sql("select * from capability_releases where tenant_id = :tenantId and status = 'PUBLISHED' " +
                        "order by capability_id, version")
                .param("tenantId", tenantId).query(RELEASE_MAPPER).list();
    }

    public Optional<CapabilityRelease> release(String tenantId, String capabilityId, int version) {
        return jdbc.sql("select * from capability_releases where tenant_id = :tenantId " +
                        "and capability_id = :capabilityId and version = :version and status = 'PUBLISHED'")
                .param("tenantId", tenantId).param("capabilityId", capabilityId).param("version", version)
                .query(RELEASE_MAPPER).optional();
    }

    public Optional<ApplicationCapability> active(String tenantId, String applicationId,
                                                   String capabilityId, int version) {
        return jdbc.sql("select b.*, r.content_hash from application_capability_bindings b " +
                        "join capability_releases r using (tenant_id, capability_id, version) " +
                        "where b.tenant_id = :tenantId and b.application_id = :applicationId " +
                        "and b.capability_id = :capabilityId and b.version = :version " +
                        "and b.status = 'ACTIVE' and r.status = 'PUBLISHED'")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("version", version)
                .query(BINDING_MAPPER).optional();
    }

    public List<ApplicationCapability> activeBindings(String tenantId, String applicationId) {
        return jdbc.sql("select b.*, r.content_hash from application_capability_bindings b " +
                        "join capability_releases r using (tenant_id, capability_id, version) " +
                        "where b.tenant_id = :tenantId and b.application_id = :applicationId " +
                        "and b.status = 'ACTIVE' and r.status = 'PUBLISHED' " +
                        "order by b.capability_id, b.version")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .query(BINDING_MAPPER).list();
    }

    public ApplicationCapability requireActive(String tenantId, String applicationId,
                                               String capabilityId, int version) {
        return active(tenantId, applicationId, capabilityId, version).orElseThrow(() ->
                ApiException.notFound("VERSION_NOT_FOUND", "The capability version is not available to this application."));
    }

    public ApplicationCapability bindingRevision(String tenantId, String applicationId,
                                                 String capabilityId, int version, long bindingRevision) {
        return jdbc.sql("select b.*, r.content_hash from application_capability_bindings b "
                        + "join capability_releases r using (tenant_id, capability_id, version) "
                        + "where b.tenant_id = :tenantId and b.application_id = :applicationId "
                        + "and b.capability_id = :capabilityId and b.version = :version "
                        + "and b.binding_revision = :bindingRevision")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("version", version)
                .param("bindingRevision", bindingRevision).query(BINDING_MAPPER).optional().orElseThrow(() ->
                        ApiException.notFound("BINDING_REVISION_NOT_FOUND", "The evaluation binding snapshot is unavailable."));
    }

    public List<CapabilityRelease> publishedForTenant(String tenantId) {
        return releases(tenantId);
    }

    public String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("A published capability could not be serialized.", exception);
        }
    }

    @Transactional
    public CapabilityRelease publish(String tenantId, String actor, CapabilityKind kind,
                                     String inputSchema, String outputSchema,
                                     Map<String, Object> executionPlan, String description) {
        String name = kind == CapabilityKind.TEXT_GENERATION ? "Text generation" : "Structured extraction";
        String id = kind == CapabilityKind.TEXT_GENERATION ? "text-generation" : "structured-extraction";
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                .param("lockKey", tenantId + "\u001f" + id).query().singleRow();
        String errors;
        try {
            tools.jackson.databind.ObjectMapper jackson3 = tools.jackson.databind.json.JsonMapper.builder().build();
            var inputNode = jackson3.readTree(inputSchema);
            var outputNode = jackson3.readTree(outputSchema);
            String inputDialect = inputNode.has("$schema") ? inputNode.get("$schema").asString("") : "";
            String outputDialect = outputNode.has("$schema") ? outputNode.get("$schema").asString("") : "";
            errors = inputDialect.endsWith("2020-12/schema") && outputDialect.endsWith("2020-12/schema")
                    ? "" : "unsupported dialect";
        } catch (Exception exception) {
            throw ApiException.badRequest("INVALID_SCHEMA", "A capability schema must be valid JSON.");
        }
        var schemaRegistry = com.networknt.schema.SchemaRegistry.withDefaultDialect(
                com.networknt.schema.SpecificationVersion.DRAFT_2020_12);
        try {
            schemaRegistry.getSchema(inputSchema);
            schemaRegistry.getSchema(outputSchema);
        } catch (Exception exception) {
            throw ApiException.badRequest("INVALID_SCHEMA", "The input or output schema is invalid: " + exception.getMessage());
        }
        if (!errors.isEmpty()) {
            throw ApiException.badRequest("INVALID_SCHEMA", "Published capability schemas must use JSON Schema 2020-12.");
        }

        String plan = serialize(executionPlan);
        String contract = serialize(Map.of("capabilityId", id, "name", name, "kind", kind,
                "inputSchema", inputSchema, "outputSchema", outputSchema, "executionPlan", executionPlan));
        String contentHash = sha256(contract);
        try {
            int version = jdbc.sql("select coalesce(max(version), 0) + 1 from capability_releases " +
                            "where tenant_id = :tenantId and capability_id = :capabilityId")
                    .param("tenantId", tenantId).param("capabilityId", id).query(Integer.class).single();
            jdbc.sql("insert into capability_releases (tenant_id, capability_id, version, name, kind, input_schema, " +
                            "output_schema, execution_plan, content_hash, release_description, published_by) " +
                            "values (:tenantId, :capabilityId, :version, :name, :kind, cast(:inputSchema as jsonb), " +
                            "cast(:outputSchema as jsonb), cast(:executionPlan as jsonb), :contentHash, :description, :actor)")
                    .param("tenantId", tenantId).param("capabilityId", id).param("version", version)
                    .param("name", name).param("kind", kind.name()).param("inputSchema", inputSchema)
                    .param("outputSchema", outputSchema).param("executionPlan", plan).param("contentHash", contentHash)
                    .param("description", description).param("actor", actor).update();
            return release(tenantId, id, version).orElseThrow();
        } catch (DuplicateKeyException exception) {
            throw ApiException.conflict("RELEASE_CONFLICT", "A concurrent capability release changed the next version. Retry the release.");
        }
    }

    @Transactional
    public BindingView activate(String tenantId, String applicationId, String capabilityId,
                                int version, BindingUpdate update, String actor) {
        tenantScope.activateTenantWide(tenantId);
        CapabilityRelease release = release(tenantId, capabilityId, version).orElseThrow(() ->
                ApiException.notFound("VERSION_NOT_FOUND", "The capability version is not published."));
        long revision = jdbc.sql("select coalesce(max(binding_revision), 0) + 1 " +
                        "from application_capability_bindings where tenant_id = :tenantId " +
                        "and application_id = :applicationId and capability_id = :capabilityId and version = :version")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("version", version).query(Long.class).single();
        String contractHash = sha256(serialize(Map.of("releaseHash", release.contentHash(), "binding", update)));

        int changed = jdbc.sql("update application_capability_bindings set status = 'SUPERSEDED' " +
                        "where tenant_id = :tenantId and application_id = :applicationId " +
                        "and capability_id = :capabilityId and status = 'ACTIVE' " +
                        "and revision = :expectedRevision")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("expectedRevision", update.expectedRevision()).update();
        if (changed == 0 && update.expectedRevision() != 0) {
            throw ApiException.conflict("BINDING_REVISION_CONFLICT", "The active binding changed. Read it again before updating.");
        }

        jdbc.sql("insert into application_capability_bindings (tenant_id, application_id, capability_id, version, " +
                        "binding_revision, status, text_model, extraction_model, system_prompt, maximum_output_tokens, " +
                        "budget_limit, daily_budget_limit, timeout_seconds, contract_hash, revision, activated_by, updated_by) " +
                        "values (:tenantId, :applicationId, :capabilityId, :version, :bindingRevision, 'ACTIVE', " +
                        ":textModel, :extractionModel, :systemPrompt, :maximumOutputTokens, :budgetLimit, " +
                        ":dailyBudgetLimit, :timeoutSeconds, :contractHash, :revision, :actor, :actor)")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("version", version).param("bindingRevision", revision)
                .param("textModel", update.textModel()).param("extractionModel", update.extractionModel())
                .param("systemPrompt", update.systemPrompt()).param("maximumOutputTokens", update.maximumOutputTokens())
                .param("budgetLimit", update.budgetLimit()).param("dailyBudgetLimit", update.dailyBudgetLimit())
                .param("timeoutSeconds", update.timeoutSeconds()).param("contractHash", contractHash)
                .param("revision", update.expectedRevision() + 1).param("actor", actor).update();
        jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) " +
                        "values (:tenantId, :applicationId, :actor, 'BINDING_ACTIVATED', 'CAPABILITY', :resourceId, " +
                        "jsonb_build_object('version', :version, 'bindingRevision', :bindingRevision, 'contractHash', :contractHash))")
                .param("tenantId", tenantId).param("applicationId", applicationId).param("actor", actor)
                .param("resourceId", capabilityId).param("version", version)
                .param("bindingRevision", revision).param("contractHash", contractHash).update();
        ApplicationCapability active = requireActive(tenantId, applicationId, capabilityId, version);
        return view(active);
    }

    @Transactional
    public BindingView rollback(String tenantId, String applicationId, String capabilityId,
                                int version, long targetBindingRevision, long expectedCurrentRevision, String actor) {
        tenantScope.activateTenantWide(tenantId);
        ApplicationCapability target = jdbc.sql("select b.*, r.content_hash from application_capability_bindings b " +
                        "join capability_releases r using (tenant_id, capability_id, version) " +
                        "where b.tenant_id = :tenantId and b.application_id = :applicationId " +
                        "and b.capability_id = :capabilityId and b.version = :version " +
                        "and b.binding_revision = :targetBindingRevision")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("version", version)
                .param("targetBindingRevision", targetBindingRevision)
                .query(BINDING_MAPPER).optional().orElseThrow(() ->
                        ApiException.notFound("BINDING_REVISION_NOT_FOUND", "The requested binding revision is unavailable."));
        int changed = jdbc.sql("update application_capability_bindings set status = 'SUPERSEDED' " +
                        "where tenant_id = :tenantId and application_id = :applicationId " +
                        "and capability_id = :capabilityId and status = 'ACTIVE' and revision = :expectedRevision")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("expectedRevision", expectedCurrentRevision).update();
        if (changed != 1) {
            throw ApiException.conflict("BINDING_REVISION_CONFLICT", "The active binding changed. Read it again before rolling back.");
        }
        jdbc.sql("insert into application_capability_bindings (tenant_id, application_id, capability_id, version, " +
                        "binding_revision, status, text_model, extraction_model, system_prompt, maximum_output_tokens, " +
                        "budget_limit, daily_budget_limit, timeout_seconds, contract_hash, revision, activated_by, updated_by) " +
                        "values (:tenantId, :applicationId, :capabilityId, :version, " +
                        "(select coalesce(max(binding_revision), 0) + 1 from application_capability_bindings " +
                        "where tenant_id = :tenantId and application_id = :applicationId " +
                        "and capability_id = :capabilityId and version = :version), 'ACTIVE', " +
                        ":textModel, :extractionModel, :systemPrompt, :maximumOutputTokens, :budgetLimit, " +
                        ":dailyBudgetLimit, :timeoutSeconds, :contractHash, :revision, :actor, :actor)")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("version", version).param("textModel", target.textModel())
                .param("extractionModel", target.extractionModel()).param("systemPrompt", target.systemPrompt())
                .param("maximumOutputTokens", target.maximumOutputTokens()).param("budgetLimit", target.budgetLimit())
                .param("dailyBudgetLimit", target.dailyBudgetLimit()).param("timeoutSeconds", target.timeoutSeconds())
                .param("contractHash", target.contractHash()).param("revision", expectedCurrentRevision + 1)
                .param("actor", actor).update();
        jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) " +
                        "values (:tenantId, :applicationId, :actor, 'BINDING_ROLLED_BACK', 'CAPABILITY', :resourceId, " +
                        "jsonb_build_object('version', :version, 'targetBindingRevision', :targetBindingRevision))")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("actor", actor).param("resourceId", capabilityId)
                .param("version", version).param("targetBindingRevision", targetBindingRevision).update();
        return view(requireActive(tenantId, applicationId, capabilityId, version));
    }

    private BindingView view(ApplicationCapability binding) {
        return new BindingView(binding.revision(), binding.status(), binding.contractHash(), binding.textModel(),
                binding.extractionModel(), binding.maximumOutputTokens(), binding.budgetLimit(),
                binding.dailyBudgetLimit(), binding.dailyBudgetSpent(), binding.timeoutSeconds(),
                binding.activatedAt(), binding.activatedBy());
    }

    public static String canonicalJson(tools.jackson.databind.JsonNode value) {
        if (value.isObject()) {
            var sorted = tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode();
            value.propertyNames().stream().sorted().forEach(name -> sorted.set(name,
                    tools.jackson.databind.json.JsonMapper.builder().build().readTree(canonicalJson(value.get(name)))));
            return sorted.toString();
        }
        if (value.isArray()) {
            var sorted = tools.jackson.databind.json.JsonMapper.builder().build().createArrayNode();
            for (var item : value) {
                sorted.add(tools.jackson.databind.json.JsonMapper.builder().build().readTree(canonicalJson(item)));
            }
            return sorted.toString();
        }
        return value.toString();
    }

    public static String sha256(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
