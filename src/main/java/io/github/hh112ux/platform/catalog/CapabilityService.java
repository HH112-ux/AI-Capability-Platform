package io.github.hh112ux.platform.catalog;

import java.util.List;
import java.util.Map;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.inference.ModelRoutes;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import tools.jackson.databind.JsonNode;
import io.github.hh112ux.platform.kernel.ExecutorRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CapabilityService {

    private final CapabilityRepository repository;
    private final JsonSchemaService schemas;
    private final ExecutorRegistry registry;
    private final TransactionTemplate transactions;
    private final TenantScope tenantScope;

    public CapabilityService(CapabilityRepository repository, JsonSchemaService schemas,
                             ExecutorRegistry registry, TransactionTemplate transactions, TenantScope tenantScope) {
        this.repository = repository;
        this.schemas = schemas;
        this.registry = registry;
        this.transactions = transactions;
        this.tenantScope = tenantScope;
    }

    public List<CapabilityDescriptor> available(Caller caller) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return repository.activeBindings(caller.tenantId(), caller.applicationId())
                .stream().map(binding -> descriptor(repository.release(caller.tenantId(),
                                binding.capabilityId(), binding.version()).orElseThrow(), binding))
                .toList();
        });
    }

    public CapabilityDescriptor contract(Caller caller, String capabilityId, int version) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            ApplicationCapability binding = repository.requireActive(caller.tenantId(), caller.applicationId(), capabilityId, version);
            CapabilityRelease release = repository.release(caller.tenantId(), capabilityId, version).orElseThrow();
            return descriptor(release, binding);
        });
    }

    public List<CapabilityRelease> published(Caller caller) {
        return transactions.execute(status -> {
            if (caller.can("platform.catalog.manage")) {
                tenantScope.activateTenantWide(caller.tenantId());
                return repository.publishedForTenant(caller.tenantId());
            }
            tenantScope.activate(caller);
            return repository.activeBindings(caller.tenantId(), caller.applicationId()).stream()
                .map(binding -> repository.release(caller.tenantId(), binding.capabilityId(), binding.version()).orElseThrow())
                .toList();
        });
    }

    public CapabilityRelease publish(Caller caller, PublishRequest request) {
        caller.require("platform.catalog.manage");
        return transactions.execute(status -> {
            tenantScope.activateTenantWide(caller.tenantId());
            return repository.publish(caller.tenantId(), caller.subject(), request.kind(),
                    request.inputSchema(), request.outputSchema(), request.executionPlan(), request.description());
        });
    }

    public Map<String, Object> limits(Caller caller) {
        return repository.catalogLimits();
    }

    public List<ModelRoutes.DeploymentSummary> deployments(Caller caller, String target) {
        caller.require("platform.catalog.manage");
        return transactions.execute(status -> {
            tenantScope.activate(caller.tenantId(), target);
            repository.requireTarget(caller.tenantId(), target);
            return repository.deployments(caller.tenantId(), target);
        });
    }

    public BindingHistory bindings(Caller caller, String target, String capabilityId) {
        caller.require("platform.catalog.manage");
        return transactions.execute(status -> {
            tenantScope.activate(caller.tenantId(), target);
            repository.requireTarget(caller.tenantId(), target);
            return repository.bindings(caller.tenantId(), target, capabilityId);
        });
    }

    public BindingView activate(Caller caller, String applicationId, String capabilityId,
                                int version, BindingUpdate update) {
        caller.require("platform.catalog.manage");
        return transactions.execute(status -> {
            tenantScope.activateTenantWide(caller.tenantId());
            return repository.activate(caller.tenantId(), applicationId,
                    capabilityId, version, update, caller.subject());
        });
    }

    public BindingView rollback(Caller caller, String applicationId, String capabilityId,
                                int version, long targetBindingRevision, long expectedCurrentRevision) {
        caller.require("platform.catalog.manage");
        return transactions.execute(status -> {
            tenantScope.activateTenantWide(caller.tenantId());
            return repository.rollback(caller.tenantId(), applicationId, capabilityId,
                    version, targetBindingRevision, expectedCurrentRevision, caller.subject());
        });
    }

    public BindingView candidate(Caller caller, String applicationId, String capabilityId,
                                 int version, BindingCandidateRequest request) {
        caller.require("platform.catalog.manage");
        return transactions.execute(status -> {
            tenantScope.activateTenantWide(caller.tenantId());
            return repository.createCandidate(caller.tenantId(), applicationId, capabilityId, version, request, caller.subject());
        });
    }

    public BindingView promote(Caller caller, String applicationId, String capabilityId, int version,
                               BindingPromotionRequest request) {
        caller.require("platform.catalog.manage");
        return transactions.execute(status -> {
            tenantScope.activateTenantWide(caller.tenantId());
            return repository.promoteCandidate(caller.tenantId(), applicationId, capabilityId, version,
                    request.candidateBindingRevision(), request.evaluationRunId(), request.expectedCurrentRevision(), caller.subject());
        });
    }

    private CapabilityDescriptor descriptor(CapabilityRelease release, ApplicationCapability binding) {
        JsonNode input = schemas.parseSchema(release.inputSchema());
        JsonNode output = schemas.parseSchema(release.outputSchema());
        return new CapabilityDescriptor(release.capabilityId(), release.version(), release.name(), release.kind(),
                binding == null ? release.contentHash() : binding.contractHash(), input, output,
                registry.resolve(release).contract().outcomes(),
                binding == null ? 8192 : binding.maximumOutputTokens(), 48000,
                binding == null ? 300 : binding.timeoutSeconds());
    }

}
