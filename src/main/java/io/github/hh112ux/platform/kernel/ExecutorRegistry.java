package io.github.hh112ux.platform.kernel;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public final class ExecutorRegistry {
    private record Key(String executor, int version) {}

    private final Map<Key, CapabilityExecutor> implementations = new HashMap<>();
    private final Map<String, CapabilityExecutor> legacy = new HashMap<>();
    private final ObjectMapper mapper;
    private final JsonSchemaService schemas;

    public ExecutorRegistry(List<CapabilityExecutor> executors, ObjectMapper mapper, JsonSchemaService schemas) {
        this.mapper = mapper;
        this.schemas = schemas;
        var kinds = new HashMap<String, String>();
        var ids = new HashMap<String, String>();
        for (var executor : executors) {
            var contract = executor.contract();
            var plan = contract.plan();
            schemas.compile(contract.inputSchema());
            schemas.compile(contract.outputSchema());
            var key = new Key(plan.executor(), plan.executorVersion());
            if (contract.id().isBlank() || contract.id().length() > 128 || contract.kind().isBlank()
                    || contract.kind().length() > 40 || contract.outcomes().isEmpty() || contract.errors().isEmpty()
                    || !contract.id().equals(kinds.computeIfAbsent(contract.kind(), ignored -> contract.id()))
                    || !contract.kind().equals(ids.computeIfAbsent(contract.id(), ignored -> contract.kind()))) {
                throw new IllegalStateException("Invalid or ambiguous capability " + contract.id());
            }
            if (plan.contractVersion() != 1 || key.version() < 1 || key.executor().isBlank()
                    || plan.step().isBlank() || plan.step().length() > 96 || plan.meter() == null
                    || plan.resources().stream().anyMatch(String::isBlank) || plan.maximumAttempts() != 1 || !"none".equals(plan.effects())
                    || !"schema-2020-12".equals(plan.outputValidation()) || plan.modes().isEmpty()
                    || implementations.putIfAbsent(key, executor) != null) {
                throw new IllegalStateException("Invalid or duplicate executor " + key);
            }
            if (executor.supportsLegacy() && legacy.putIfAbsent(contract.kind(), executor) != null) {
                throw new IllegalStateException("Ambiguous legacy contract " + contract.kind());
            }
        }
    }

    public boolean supportsOutcome(String outcome) {
        return implementations.values().stream().anyMatch(e -> e.contract().outcomes().contains(outcome));
    }

    public CapabilityContract compile(String kind, String input, String output, Map<String, Object> declaration) {
        if (declaration == null || declaration.values().stream().anyMatch(java.util.Objects::isNull)) {
            throw invalidPlan();
        }
        JsonNode requested = mapper.valueToTree(declaration);
        var contract = lookup(kind, requested).contract();
        JsonNode canonical = mapper.valueToTree(contract.plan());
        // Short v1 declarations inherit only fixed defaults. Reject unknown and conflicting fields.
        for (var field : requested.properties()) {
            if (!field.getValue().equals(canonical.get(field.getKey()))) {
                throw invalidPlan();
            }
        }
        validateSchemas(contract, input, output);
        return contract;
    }

    private void validateSchemas(CapabilityContract contract, String input, String output) {
        if (!schemas.parseSchema(contract.inputSchema()).equals(schemas.parseSchema(input))
                || !schemas.parseSchema(contract.outputSchema()).equals(schemas.parseSchema(output))) {
            throw ApiException.badRequest("INVALID_SCHEMA", "Schemas must match the registered executor version.");
        }
    }

    public CapabilityExecutor resolve(CapabilityRelease release) {
        if (release.contractVersion() == 0) {
            var executor = legacy.get(release.kind());
            if (executor == null) throw invalidPlan();
            return executor;
        }
        JsonNode plan = mapper.readTree(release.executionPlan());
        var executor = lookup(release.kind(), plan);
        var contract = executor.contract();
        validateSchemas(contract, release.inputSchema(), release.outputSchema());
        if (!contract.id().equals(release.capabilityId()) || release.contractVersion() != contract.plan().contractVersion()
                || !plan.equals(mapper.valueToTree(contract.plan()))) {
            throw invalidPlan();
        }
        return executor;
    }

    private CapabilityExecutor lookup(String kind, JsonNode plan) {
        var version = plan.path("executorVersion");
        if (!version.isInt() || !plan.path("executor").isString()) throw invalidPlan();
        var executor = implementations.get(new Key(plan.path("executor").asString(), version.asInt()));
        if (executor == null || !executor.contract().kind().equals(kind)) throw invalidPlan();
        return executor;
    }

    private static ApiException invalidPlan() {
        return ApiException.badRequest("INVALID_EXECUTION_PLAN", "Unsupported executor, version or step configuration.");
    }
}
