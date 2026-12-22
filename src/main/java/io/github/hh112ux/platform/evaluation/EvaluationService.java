package io.github.hh112ux.platform.evaluation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.access.ApplicationAccess;
import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.SubjectAccessService;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.inference.ModelGateway;
import io.github.hh112ux.platform.runtime.OutputValidationService;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import io.github.hh112ux.platform.runtime.RuntimeProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class EvaluationService {
    private final ApplicationAccess access;
    private final SubjectAccessService subjectAccess;

    private final EvaluationRepository repository;
    private final CapabilityRepository capabilities;
    private final ModelGateway gateway;
    private final OutputValidationService validation;
    private final ObjectMapper mapper;
    private final TenantScope tenantScope;
    private final RuntimeProperties runtime;
    private final TransactionTemplate transactions;
    private final JsonSchemaService schemas;

    public EvaluationService(EvaluationRepository repository, CapabilityRepository capabilities,
                             ModelGateway gateway, OutputValidationService validation, ObjectMapper mapper,
                             TenantScope tenantScope, RuntimeProperties runtime, TransactionTemplate transactions,
                             JsonSchemaService schemas,
                         ApplicationAccess access, SubjectAccessService subjectAccess) {
        this.access = access;
        this.subjectAccess = subjectAccess;
        this.repository = repository;
        this.capabilities = capabilities;
        this.gateway = gateway;
        this.validation = validation;
        this.mapper = mapper;
        this.tenantScope = tenantScope;
        this.runtime = runtime;
        this.transactions = transactions;
        this.schemas = schemas;
    }

    public EvaluationDatasetView createDataset(Caller caller, EvaluationDatasetRequest request) {
        caller.require("platform.catalog.manage");
        validateCases(request);
        return repository.createDataset(caller, request);
    }

    public List<EvaluationDatasetView> datasets(Caller caller) {
        caller.require("platform.catalog.manage");
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return repository.datasets(caller);
        });
    }

    public EvaluationRunResponse start(Caller caller, EvaluationRunRequest request) {
        caller.require("platform.catalog.manage");
        if (request.minimumScore() < 0 || request.minimumScore() > 1) {
            throw ApiException.badRequest("INVALID_EVALUATION", "minimumScore must be between 0 and 1.");
        }
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            EvaluationRepository.DatasetSnapshot dataset = repository.dataset(caller, request.datasetKey(), request.datasetRevision())
                    .orElseThrow(() -> ApiException.notFound("EVALUATION_DATASET_NOT_FOUND", "The evaluation dataset is unavailable."));
            CapabilityRelease release = capabilities.release(caller.tenantId(), request.capabilityId(), request.version())
                    .orElseThrow(() -> ApiException.notFound("VERSION_NOT_FOUND", "The capability version is unavailable."));
            for (EvaluationRepository.EvaluationCase evaluationCase : dataset.cases()) {
                if (!schemas.validate(release.inputSchema(), evaluationCase.input()).valid()) {
                    throw ApiException.badRequest("INVALID_EVALUATION", "An evaluation input does not match the published input schema.");
                }
                if (!schemas.validate(release.outputSchema(), evaluationCase.expectedOutput()).valid()) {
                    throw ApiException.badRequest("INVALID_EVALUATION", "An expected output does not match the published output schema.");
                }
            }
            return repository.createRun(caller, request.datasetKey(), request.datasetRevision(), request.capabilityId(),
                    request.version(), request.minimumScore(), request.timeoutSeconds(), request.bindingRevision());
        });
    }

    public EvaluationRunResponse get(Caller caller, UUID evaluationRunId) {
        caller.require("platform.catalog.manage");
        return repository.requireRun(caller, evaluationRunId);
    }

    public List<EvaluationCaseResult> results(Caller caller, UUID evaluationRunId) {
        caller.require("platform.catalog.manage");
        repository.requireRun(caller, evaluationRunId);
        return repository.results(caller, evaluationRunId);
    }

    public void execute(EvaluationRepository.EvaluationWork claimed, String workerId) {
        EvaluationRepository.EvaluationWork work = claimed.withWorker(workerId);
        EvaluationRepository.EvaluationExecution execution;
        try {
            execution = repository.execution(work);
        } catch (RuntimeException exception) {
            repository.fail(work, "EVALUATION_EXECUTION_FAILED", "The evaluation snapshot could not be loaded.");
            return;
        }
        int passed = 0;
        int failed = 0;
        BigDecimal weighted = BigDecimal.ZERO;
        int totalWeight = execution.cases().stream().mapToInt(EvaluationRepository.EvaluationCase::weight).sum();
        for (EvaluationRepository.EvaluationCase evaluationCase : execution.cases()) {
            if (Duration.between(Instant.now(), execution.deadlineAt()).isNegative()
                    || !repository.renew(work, (int) Math.min(Integer.MAX_VALUE, runtime.leaseDuration().toSeconds()))) {
                repository.fail(work, "EVALUATION_TIMEOUT", "The evaluation deadline expired before all cases completed.");
                return;
            }
            Instant started = Instant.now();
            try {
                String modelInput = execution.release().kind() == CapabilityKind.TEXT_GENERATION
                        ? evaluationCase.input().path("text").asString("") : evaluationCase.input().toString();
                String schema = execution.release().kind() == CapabilityKind.STRUCTURED_EXTRACTION
                        ? schemaForModel(evaluationCase.input()) : null;
                ModelGateway.Completion completion = gateway.complete(execution.release(), execution.binding(),
                        execution.binding().systemPrompt(), modelInput, schema,
                        Duration.between(Instant.now(), execution.deadlineAt()),
                        firstCall -> {
                            if (!repository.renew(work, (int) runtime.leaseDuration().toSeconds())) {
                                throw ApiException.unavailable("EVALUATION_TIMEOUT", "Evaluation lease or deadline expired.");
                            }
                            access.requireActive(work.tenantId(), work.applicationId());
                            subjectAccess.requireAvailable(work.tenantId(), work.applicationId(),
                                    execution.createdBy(), execution.createdAt());
                        });
                OutputValidationService.ValidatedOutput output = validation.validate(execution.release(), completion.text(), evaluationCase.input());
                boolean matches = evaluationCase.expectedOutcome().equals(output.outcome())
                        && evaluationCase.expectedOutput().equals(output.output());
                BigDecimal score = matches ? BigDecimal.ONE : BigDecimal.ZERO;
                if (matches) {
                    passed++;
                } else {
                    failed++;
                }
                weighted = weighted.add(score.multiply(BigDecimal.valueOf(evaluationCase.weight())));
                repository.saveResult(work, evaluationCase, matches ? "PASSED" : "FAILED", output.outcome(), score,
                        output.output(), output.validation(), matches ? null : "OUTPUT_MISMATCH",
                        matches ? null : "The output did not match the expected evaluation result.", elapsedMillis(started));
            } catch (ApiException exception) {
                if (List.of("APPLICATION_INACTIVE", "SUBJECT_ACCESS_REVOKED", "SUBJECT_ACCESS_STALE", "EVALUATION_TIMEOUT")
                        .contains(exception.code())) {
                    repository.fail(work, exception.code(), exception.getMessage());
                    return;
                }
                failed++;
                repository.saveResult(work, evaluationCase, "ERROR", null, BigDecimal.ZERO, null, null,
                        exception.code(), exception.getMessage(), elapsedMillis(started));
            } catch (RuntimeException exception) {
                failed++;
                repository.saveResult(work, evaluationCase, "ERROR", null, BigDecimal.ZERO, null, null,
                        "EVALUATION_CASE_FAILED", "The evaluation case could not be completed.", elapsedMillis(started));
            }
        }
        BigDecimal score = totalWeight == 0 ? BigDecimal.ZERO : weighted.divide(BigDecimal.valueOf(totalWeight), 5, RoundingMode.HALF_UP);
        repository.complete(work, passed, failed, score);
    }

    private void validateCases(EvaluationDatasetRequest request) {
        for (EvaluationCaseRequest evaluationCase : request.cases()) {
            if (evaluationCase.input() == null || evaluationCase.expectedOutput() == null) {
                throw ApiException.badRequest("INVALID_EVALUATION", "Evaluation cases require input and expectedOutput.");
            }
            if (!List.of("COMPLETE", "PARTIAL", "INSUFFICIENT_EVIDENCE").contains(evaluationCase.expectedOutcome())) {
                throw ApiException.badRequest("INVALID_EVALUATION", "The expected outcome is not supported.");
            }
        }
    }

    private String schemaForModel(JsonNode input) {
        var root = mapper.createObjectNode().put("type", "object").put("additionalProperties", false);
        var properties = mapper.createObjectNode();
        var fields = mapper.createObjectNode().put("type", "object").put("additionalProperties", false);
        var fieldProperties = mapper.createObjectNode();
        var required = mapper.createArrayNode();
        for (JsonNode field : input.path("fields")) {
            String name = field.path("name").asString("");
            var schema = mapper.createObjectNode();
            schema.set("type", mapper.createArrayNode().add(field.path("type").asString("string")).add("null"));
            if (field.has("enum")) {
                var choices = (tools.jackson.databind.node.ArrayNode) field.path("enum").deepCopy();
                choices.addNull();
                schema.set("enum", choices);
            }
            fieldProperties.set(name, schema);
            required.add(name);
        }
        fields.set("properties", fieldProperties);
        fields.set("required", required);
        properties.set("fields", fields);
        var contractValidation = mapper.createObjectNode().put("type", "object").put("additionalProperties", false);
        contractValidation.withArray("required").add("valid").add("errors");
        contractValidation.withObject("properties").set("valid", mapper.createObjectNode().put("type", "boolean"));
        contractValidation.withObject("properties").set("errors", mapper.createObjectNode().put("type", "array")
                .set("items", mapper.createObjectNode().put("type", "string")));
        properties.set("validation", contractValidation);
        root.set("properties", properties);
        root.withArray("required").add("fields").add("validation");
        return root.toString();
    }

    private long elapsedMillis(Instant started) {
        return Math.max(0, Duration.between(started, Instant.now()).toMillis());
    }
}
