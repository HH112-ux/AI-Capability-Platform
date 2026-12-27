package io.github.hh112ux.platform.catalog;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.inference.ModelRoutes;
import io.github.hh112ux.platform.kernel.CapabilityContract;
import io.github.hh112ux.platform.kernel.ExecutorRegistry;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Repository
public class CapabilityRepository {

    private static final RowMapper<CapabilityRelease> RELEASE_MAPPER = (row, index) -> new CapabilityRelease(
            row.getString("capability_id"), row.getInt("version"), row.getString("name"),
            row.getString("kind"), row.getString("input_schema"),
            row.getString("output_schema"), row.getString("execution_plan"),
            row.getString("content_hash"), row.getString("release_description"),
            row.getObject("released_at", OffsetDateTime.class).toInstant(), row.getInt("contract_version"));
    private static final RowMapper<ApplicationCapability> BINDING_MAPPER = (row, index) ->
            new ApplicationCapability(row.getString("application_id"), row.getString("capability_id"),
                    row.getInt("version"), row.getLong("binding_revision"), row.getString("status"),
                    row.getString("content_hash"), row.getString("contract_hash"), row.getString("text_model"),
                    row.getString("extraction_model"), row.getString("system_prompt"),
                    row.getInt("maximum_output_tokens"), row.getLong("budget_limit"),
                    row.getLong("daily_budget_limit"), row.getLong("daily_budget_spent"),
                    row.getInt("timeout_seconds"), row.getInt("revision"),
                    row.getObject("activated_at", OffsetDateTime.class).toInstant(), row.getString("activated_by"));

    private final ExecutorRegistry registry;
    private final ModelRoutes routes;
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final TenantScope tenantScope;

    public CapabilityRepository(JdbcClient jdbc, ObjectMapper objectMapper, TenantScope tenantScope, ExecutorRegistry registry, ModelRoutes routes) {
        this.routes = routes;
        this.registry = registry;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.tenantScope = tenantScope;
    }

    public void requireTarget(String tenant, String app) {
        boolean active = jdbc.sql("""
                select active from platform_applications
                where tenant_id = :tenant and application_id = :app
                """).param("tenant", tenant).param("app", app).query(Boolean.class).optional()
                .orElseThrow(() -> ApiException.notFound("APPLICATION_NOT_FOUND", "The target application is unavailable."));
        if (!active) throw new ApiException(HttpStatus.FORBIDDEN,
                "APPLICATION_INACTIVE", "The target application is inactive.");
    }

    public List<ModelRoutes.DeploymentSummary> deployments(String tenant, String app) {
        return routes.grantedDeployments(tenant, app);
    }

    public BindingHistory bindings(String tenant, String app, String capability) {
        var receipts = jdbc.sql("""
                select version, binding_revision, revision, status, contract_hash, text_model, extraction_model,
                       maximum_output_tokens, budget_limit, daily_budget_limit, timeout_seconds, activated_at
                from application_capability_bindings
                where tenant_id = :tenant and application_id = :app and capability_id = :capability
                order by version, binding_revision
                """).param("tenant", tenant).param("app", app).param("capability", capability)
                .query((row, index) -> new BindingHistory.Receipt(
                        row.getInt("version"), row.getString("binding_revision"), row.getInt("revision"),
                        row.getString("status"), row.getString("contract_hash"),
                        visibleModel(tenant, app, row.getString("text_model")),
                        visibleModel(tenant, app, row.getString("extraction_model")),
                        row.getInt("maximum_output_tokens"), row.getLong("budget_limit"),
                        row.getLong("daily_budget_limit"), row.getInt("timeout_seconds"),
                        row.getObject("activated_at", OffsetDateTime.class).toInstant())).list();
        return BindingHistory.from(receipts);
    }

    private String visibleModel(String tenant, String app, String ref) {
        return routes.selectable(tenant, app, ref) ? ref : null;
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
    public CapabilityRelease publish(String tenantId, String actor, String kind,
                                     String inputSchema, String outputSchema,
                                     Map<String, Object> executionPlan, String description) {
        var definition = registry.compile(kind, inputSchema, outputSchema, executionPlan);
        String name = definition.name();
        String id = definition.id();
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                .param("lockKey", tenantId + "\u001f" + id).query().singleRow();
        String plan = serialize(definition.plan());
        String contract = serialize(Map.of("capabilityId", id, "name", name, "kind", kind,
                "inputSchema", definition.inputSchema(), "outputSchema", definition.outputSchema(), "executionPlan", definition.plan()));
        String contentHash = sha256(canonicalJson(objectMapper.readTree(contract)));
        try {
            int version = jdbc.sql("select coalesce(max(version), 0) + 1 from capability_releases " +
                            "where tenant_id = :tenantId and capability_id = :capabilityId")
                    .param("tenantId", tenantId).param("capabilityId", id).query(Integer.class).single();
            jdbc.sql("insert into capability_releases (tenant_id, capability_id, version, name, kind, input_schema, " +
                            "output_schema, execution_plan, content_hash, release_description, published_by) " +
                            "values (:tenantId, :capabilityId, :version, :name, :kind, cast(:inputSchema as jsonb), " +
                            "cast(:outputSchema as jsonb), cast(:executionPlan as jsonb), :contentHash, :description, :actor)")
                    .param("tenantId", tenantId).param("capabilityId", id).param("version", version)
                    .param("name", name).param("kind", kind).param("inputSchema", inputSchema)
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
        return insertBinding(tenantId, applicationId, capabilityId, version, update.textModel(),
                update.extractionModel(), update.systemPrompt(), update.maximumOutputTokens(), update.budgetLimit(),
                update.dailyBudgetLimit(), update.timeoutSeconds(), update.expectedRevision(), "ACTIVE", actor);
    }

    @Transactional
    public BindingView createCandidate(String tenantId, String applicationId, String capabilityId,
                                       int version, BindingCandidateRequest request, String actor) {
        ApplicationCapability active = requireActive(tenantId, applicationId, capabilityId, version);
        return insertBinding(tenantId, applicationId, capabilityId, version, request.textModel(),
                request.extractionModel(), request.systemPrompt(), request.maximumOutputTokens(), request.budgetLimit(),
                request.dailyBudgetLimit(), request.timeoutSeconds(), active.revision(), "CANDIDATE", actor);
    }

    private CapabilityRelease checkDeployments(String tenant, String app, String capability, int version, String... references) {
        requireTarget(tenant, app);
        CapabilityRelease release = release(tenant, capability, version).orElseThrow(() ->
                ApiException.notFound("VERSION_NOT_FOUND", "The capability version is not published."));
        var meter = registry.resolve(release).contract().plan().meter();
        for (String ref : references) {
            if (meter == CapabilityContract.Meter.MODEL || ref.startsWith("@")) routes.validate(tenant, app, ref);
        }
        return release;
    }

    private BindingView insertBinding(String tenantId, String applicationId, String capabilityId,
                                      int version, String textModel, String extractionModel, String systemPrompt,
                                      int maximumOutputTokens, long budgetLimit, long dailyBudgetLimit,
                                      int timeoutSeconds, int expectedRevision, String status, String actor) {
        tenantScope.activateTenantWide(tenantId);
        CapabilityRelease release = checkDeployments(tenantId, applicationId, capabilityId, version,
                textModel, extractionModel);
        // A missing active row does not imply a first activation.
        if ("ACTIVE".equals(status) && expectedRevision == 0 && jdbc.sql("""
                select exists(select 1 from application_capability_bindings
                    where tenant_id = :tenant and application_id = :app and capability_id = :capability)
                """).param("tenant", tenantId).param("app", applicationId)
                .param("capability", capabilityId).query(Boolean.class).single()) {
            throw ApiException.conflict("BINDING_REVISION_CONFLICT", "Binding history exists. Read it before updating.");
        }
        long revision = jdbc.sql("select coalesce(max(binding_revision), 0) + 1 " +
                        "from application_capability_bindings where tenant_id = :tenantId " +
                        "and application_id = :applicationId and capability_id = :capabilityId and version = :version")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("version", version).query(Long.class).single();
        var bindingDefinition = Map.of("textModel", textModel, "extractionModel", extractionModel,
                "systemPrompt", systemPrompt, "maximumOutputTokens", maximumOutputTokens,
                "budgetLimit", budgetLimit, "dailyBudgetLimit", dailyBudgetLimit, "timeoutSeconds", timeoutSeconds);
        String contractHash = sha256(serialize(Map.of("releaseHash", release.contentHash(), "binding", bindingDefinition)));

        int changed = "ACTIVE".equals(status) ? jdbc.sql("update application_capability_bindings set status = 'SUPERSEDED' " +
                        "where tenant_id = :tenantId and application_id = :applicationId " +
                        "and capability_id = :capabilityId and status = 'ACTIVE' " +
                        "and revision = :expectedRevision")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("expectedRevision", expectedRevision).update() : 0;
        if ("ACTIVE".equals(status) && changed == 0 && expectedRevision != 0) {
            throw ApiException.conflict("BINDING_REVISION_CONFLICT", "The active binding changed. Read it again before updating.");
        }

        int inserted = jdbc.sql("insert into application_capability_bindings (tenant_id, application_id, capability_id, version, " +
                        "binding_revision, status, text_model, extraction_model, system_prompt, maximum_output_tokens, " +
                        "budget_limit, daily_budget_limit, timeout_seconds, contract_hash, revision, activated_by, updated_by) " +
                        "values (:tenantId, :applicationId, :capabilityId, :version, :bindingRevision, :status, " +
                        ":textModel, :extractionModel, :systemPrompt, :maximumOutputTokens, :budgetLimit, " +
                        ":dailyBudgetLimit, :timeoutSeconds, :contractHash, :revision, :actor, :actor) on conflict do nothing")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("version", version).param("bindingRevision", revision)
                .param("status", status).param("textModel", textModel).param("extractionModel", extractionModel)
                .param("systemPrompt", systemPrompt).param("maximumOutputTokens", maximumOutputTokens)
                .param("budgetLimit", budgetLimit).param("dailyBudgetLimit", dailyBudgetLimit)
                .param("timeoutSeconds", timeoutSeconds).param("contractHash", contractHash)
                .param("revision", expectedRevision + 1).param("actor", actor).update();
        if (inserted == 0) {
            throw ApiException.conflict("BINDING_REVISION_CONFLICT", "A binding changed. Read it again before updating.");
        }
        jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) " +
                        "values (:tenantId, :applicationId, :actor, :action, 'CAPABILITY', :resourceId, " +
                        "jsonb_build_object('version', :version, 'bindingRevision', :bindingRevision, 'contractHash', :contractHash))")
                .param("tenantId", tenantId).param("applicationId", applicationId).param("actor", actor)
                .param("resourceId", capabilityId).param("action", "ACTIVE".equals(status) ? "BINDING_ACTIVATED" : "BINDING_CANDIDATE_CREATED").param("version", version)
                .param("bindingRevision", revision).param("contractHash", contractHash).update();
        ApplicationCapability binding = "ACTIVE".equals(status) ? requireActive(tenantId, applicationId, capabilityId, version)
                : bindingRevision(tenantId, applicationId, capabilityId, version, revision);
        return view(binding);
    }

    @Transactional
    public BindingView promoteCandidate(String tenantId, String applicationId, String capabilityId,
                                        int version, long candidateRevision, java.util.UUID evaluationRunId,
                                        int expectedCurrentRevision, String actor) {
        tenantScope.activateTenantWide(tenantId);
        ApplicationCapability candidate = bindingRevision(tenantId, applicationId, capabilityId, version, candidateRevision);
        checkDeployments(tenantId, applicationId, capabilityId, version, candidate.textModel(), candidate.extractionModel());
        if (!"CANDIDATE".equals(candidate.status())) {
            throw ApiException.conflict("BINDING_NOT_CANDIDATE", "Only a candidate binding can be promoted.");
        }
        EvaluationGate evaluation = jdbc.sql("select status, weighted_score, minimum_score, binding_revision from platform_evaluation_runs "
                        + "where evaluation_run_id = :id and tenant_id = :tenantId and application_id = :applicationId "
                        + "and capability_id = :capabilityId and capability_version = :version")
                .param("id", evaluationRunId).param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("version", version).query((row, index) -> new EvaluationGate(
                        row.getString("status"), row.getBigDecimal("weighted_score"),
                        row.getBigDecimal("minimum_score"), row.getLong("binding_revision")))
                .optional().orElseThrow(() ->
                        ApiException.notFound("EVALUATION_RUN_NOT_FOUND", "The evaluation run is unavailable."));
        if (!"SUCCEEDED".equals(evaluation.status())
                || evaluation.bindingRevision() != candidateRevision
                || evaluation.score() == null
                || evaluation.score().compareTo(evaluation.minimumScore()) < 0) {
            throw ApiException.conflict("EVALUATION_GATE_FAILED", "The candidate has not passed its evaluation gate.");
        }
        int changed = jdbc.sql("update application_capability_bindings set status = 'SUPERSEDED' where tenant_id = :tenantId and application_id = :applicationId and capability_id = :capabilityId and status = 'ACTIVE' and revision = :revision")
                .param("tenantId", tenantId).param("applicationId", applicationId).param("capabilityId", capabilityId)
                .param("revision", expectedCurrentRevision).update();
        if (changed != 1) {
            throw ApiException.conflict("BINDING_REVISION_CONFLICT", "The active binding changed. Read it again before promoting.");
        }
        jdbc.sql("update application_capability_bindings set status = 'ACTIVE', revision = :revision, activated_at = clock_timestamp(), activated_by = :actor, updated_by = :actor where tenant_id = :tenantId and application_id = :applicationId and capability_id = :capabilityId and version = :version and binding_revision = :bindingRevision")
                .param("revision", expectedCurrentRevision + 1).param("actor", actor).param("tenantId", tenantId)
                .param("applicationId", applicationId).param("capabilityId", capabilityId).param("version", version)
                .param("bindingRevision", candidateRevision).update();
        jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) values (:tenantId, :applicationId, :actor, 'BINDING_PROMOTED', 'CAPABILITY', :resourceId, jsonb_build_object('candidateBindingRevision', :candidateRevision, 'evaluationRunId', :evaluationRunId))")
                .param("tenantId", tenantId).param("applicationId", applicationId).param("actor", actor).param("resourceId", capabilityId)
                .param("candidateRevision", candidateRevision).param("evaluationRunId", evaluationRunId.toString()).update();
        return view(bindingRevision(tenantId, applicationId, capabilityId, version, candidateRevision));
    }

    private record EvaluationGate(String status, java.math.BigDecimal score,
                                  java.math.BigDecimal minimumScore, long bindingRevision) {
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
        if (!"SUPERSEDED".equals(target.status())) {
            throw ApiException.conflict("BINDING_NOT_HISTORICAL", "Only a superseded binding can be restored.");
        }
        checkDeployments(tenantId, applicationId, capabilityId, version, target.textModel(), target.extractionModel());
        int changed = jdbc.sql("update application_capability_bindings set status = 'SUPERSEDED' " +
                        "where tenant_id = :tenantId and application_id = :applicationId " +
                        "and capability_id = :capabilityId and status = 'ACTIVE' and revision = :expectedRevision")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("expectedRevision", expectedCurrentRevision).update();
        if (changed != 1) {
            throw ApiException.conflict("BINDING_REVISION_CONFLICT", "The active binding changed. Read it again before rolling back.");
        }
        int inserted = jdbc.sql("insert into application_capability_bindings (tenant_id, application_id, capability_id, version, " +
                        "binding_revision, status, text_model, extraction_model, system_prompt, maximum_output_tokens, " +
                        "budget_limit, daily_budget_limit, timeout_seconds, contract_hash, revision, activated_by, updated_by) " +
                        "values (:tenantId, :applicationId, :capabilityId, :version, " +
                        "(select coalesce(max(binding_revision), 0) + 1 from application_capability_bindings " +
                        "where tenant_id = :tenantId and application_id = :applicationId " +
                        "and capability_id = :capabilityId and version = :version), 'ACTIVE', " +
                        ":textModel, :extractionModel, :systemPrompt, :maximumOutputTokens, :budgetLimit, " +
                        ":dailyBudgetLimit, :timeoutSeconds, :contractHash, :revision, :actor, :actor) on conflict do nothing")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("capabilityId", capabilityId).param("version", version).param("textModel", target.textModel())
                .param("extractionModel", target.extractionModel()).param("systemPrompt", target.systemPrompt())
                .param("maximumOutputTokens", target.maximumOutputTokens()).param("budgetLimit", target.budgetLimit())
                .param("dailyBudgetLimit", target.dailyBudgetLimit()).param("timeoutSeconds", target.timeoutSeconds())
                .param("contractHash", target.contractHash()).param("revision", expectedCurrentRevision + 1)
                .param("actor", actor).update();
        if (inserted == 0) {
            throw ApiException.conflict("BINDING_REVISION_CONFLICT", "A binding changed. Read it again before updating.");
        }
        jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) " +
                        "values (:tenantId, :applicationId, :actor, 'BINDING_ROLLED_BACK', 'CAPABILITY', :resourceId, " +
                        "jsonb_build_object('version', :version, 'targetBindingRevision', :targetBindingRevision))")
                .param("tenantId", tenantId).param("applicationId", applicationId)
                .param("actor", actor).param("resourceId", capabilityId)
                .param("version", version).param("targetBindingRevision", targetBindingRevision).update();
        return view(requireActive(tenantId, applicationId, capabilityId, version));
    }

    private BindingView view(ApplicationCapability binding) {
        return new BindingView(binding.bindingRevision(), binding.revision(), binding.status(), binding.contractHash(), binding.textModel(),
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
