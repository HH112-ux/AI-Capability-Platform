package io.github.hh112ux.platform.runtime;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.CapabilityKind;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.inference.ModelGateway;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RunService {

    private static final Logger log = LoggerFactory.getLogger(RunService.class);
    private final RunRepository repository;
    private final OutputValidationService validation;
    private final ModelGateway gateway;
    private final ObjectMapper mapper;
    private final RuntimeProperties properties;
    private final BillingProperties billing;
    private final QuotaService quotas;
    private final TransactionTemplate transactions;

    public RunService(RunRepository repository, OutputValidationService validation,
                      ModelGateway gateway, ObjectMapper mapper, RuntimeProperties properties,
                      BillingProperties billing, QuotaService quotas, TransactionTemplate transactions) {
        this.repository = repository;
        this.validation = validation;
        this.gateway = gateway;
        this.mapper = mapper;
        this.properties = properties;
        this.billing = billing;
        this.quotas = quotas;
        this.transactions = transactions;
    }

    public RunRepository.EnqueueResult submit(Caller caller, String capabilityId, int version,
                                              String idempotencyKey, RunRequest request) {
        return submit(caller, capabilityId, version, idempotencyKey, request, null);
    }

    public RunRepository.EnqueueResult submitPinned(Caller caller, String capabilityId, int version,
                                                    String idempotencyKey, RunRequest request,
                                                    long expectedBindingRevision) {
        return submit(caller, capabilityId, version, idempotencyKey, request, expectedBindingRevision);
    }

    private RunRepository.EnqueueResult submit(Caller caller, String capabilityId, int version,
                                               String idempotencyKey, RunRequest request,
                                               Long expectedBindingRevision) {
        caller.require("runs.create");
        String text = request.input() == null ? "" : request.input().path("text").asString("");
        if (request.input() == null || request.input().isNull()
                || text.codePointCount(0, text.length()) > properties.maximumInputCharacters()) {
            throw ApiException.badRequest("INVALID_INPUT", "The request input is missing or exceeds the capability limit.");
        }
        validateOptions(request.options());
        try (QuotaService.Reservation ignored = quotas.reserve(properties.runTimeout())) {
            return repository.enqueue(caller, capabilityId, version, idempotencyKey, request, billing.currency(),
                    expectedBindingRevision);
        }
    }

    public RunSnapshot get(Caller caller, UUID runId) {
        caller.require("runs.read");
        return transactions.execute(transaction -> {
            repository.scope(caller);
            return repository.require(caller, runId);
        });
    }

    public List<RunSnapshot> recent(Caller caller, int limit) {
        caller.require("runs.read");
        return repository.recent(caller, limit);
    }

    public List<RunEvent> events(Caller caller, UUID runId, long lastEventId) {
        caller.require("runs.read");
        return repository.events(caller, runId, lastEventId, 256);
    }

    public boolean cancel(Caller caller, UUID runId) {
        caller.require("runs.create");
        return repository.cancel(caller, runId);
    }

    public RunResponse response(RunSnapshot snapshot) {
        return new RunResponse(snapshot.runId(), snapshot.status(), snapshot.outcome(), snapshot.traceId(),
                snapshot.release().capabilityId(), snapshot.release().version(), snapshot.binding().bindingRevision(),
                snapshot.binding().contractHash(), snapshot.output(), snapshot.validation(), snapshot.usage(),
                snapshot.effects(), snapshot.errorCode(), snapshot.errorMessage(), snapshot.progressMessage(),
                snapshot.progressPercent(), snapshot.lastEventId(), snapshot.createdAt(), snapshot.completedAt());
    }

    public boolean execute(RunSnapshot snapshot, String workerId) {
        String step = snapshot.release().kind() == CapabilityKind.STRUCTURED_EXTRACTION ? "extract" : "generate";
        ModelGateway.Completion completion = null;
        try {
            if (!repository.renewLease(snapshot, workerId)) {
                return false;
            }
            int attemptNumber = repository.beginAttempt(snapshot, workerId, step);
            repository.progress(snapshot, workerId, "Preparing published model input", 20);
            String modelInput = modelInput(snapshot);
            repository.progress(snapshot, workerId, "Calling the published model binding", 40);
            completion = gateway.complete(snapshot.release(), snapshot.binding(),
                    snapshot.binding().systemPrompt(), modelInput,
                    snapshot.release().kind() == CapabilityKind.STRUCTURED_EXTRACTION
                            ? schemaForModel(snapshot) : null,
                    Duration.between(java.time.Instant.now(), snapshot.deadlineAt()),
                    () -> repository.markAttemptSubmitted(snapshot, workerId, step, attemptNumber));
            repository.updateAttemptResponse(snapshot, workerId, step, attemptNumber, completion);
            repository.progress(snapshot, workerId, "Validating model output against the published contract", 80);
            OutputValidationService.ValidatedOutput result = validation.validate(
                    snapshot.release(), completion.text(), snapshot.input());
            RunRepository.Usage usage = new RunRepository.Usage(completion.model(), completion.inputTokens(),
                    completion.outputTokens(), completion.costMicrounits(), completion.usageEstimated(), billing.currency());
            if (repository.cancellationRequested(snapshot)) {
                repository.applyRequestedCancellation(snapshot);
                return true;
            }
            return repository.complete(snapshot, workerId, result.output(), result.validation(), result.outcome(), usage);
        } catch (ApiException exception) {
            if (repository.cancellationRequested(snapshot)) {
                repository.applyRequestedCancellation(snapshot);
                return true;
            }
            if (completion != null) {
                repository.failWithUsage(snapshot, workerId, exception.code(), exception.getMessage(),
                        new RunRepository.Usage(completion.model(), completion.inputTokens(), completion.outputTokens(),
                                completion.costMicrounits(), completion.usageEstimated(), billing.currency()));
            } else {
                repository.fail(snapshot, workerId, exception.code(), exception.getMessage());
            }
            return true;
        } catch (RuntimeException exception) {
            log.error("Run execution failed for run {}", snapshot.runId(), exception);
            if (repository.cancellationRequested(snapshot)) {
                repository.applyRequestedCancellation(snapshot);
                return true;
            }
            if (completion != null) {
                repository.failWithUsage(snapshot, workerId, "RUN_EXECUTION_FAILED",
                        "The run failed while applying its published execution plan.",
                        new RunRepository.Usage(completion.model(), completion.inputTokens(), completion.outputTokens(),
                                completion.costMicrounits(), completion.usageEstimated(), billing.currency()));
            } else {
                repository.fail(snapshot, workerId, "RUN_EXECUTION_FAILED", "The run failed while applying its published execution plan.");
            }
            return true;
        }
    }

    private String modelInput(RunSnapshot snapshot) {
        if (snapshot.release().kind() == CapabilityKind.TEXT_GENERATION) {
            return snapshot.input().path("text").asString("");
        }
        // The published system prompt carries the extraction instruction. Keep the user
        // message as canonical JSON so deterministic and provider-backed adapters receive
        // the same request shape and can validate it without guessing delimiters.
        return snapshot.input().toString();
    }

    private String schemaForModel(RunSnapshot snapshot) {
        var mutable = mapper.createObjectNode().put("type", "object").put("additionalProperties", false);
        var fieldProperties = mapper.createObjectNode();
        var requiredFields = mapper.createArrayNode();
        for (JsonNode field : snapshot.input().path("fields")) {
            String name = field.path("name").asString("");
            tools.jackson.databind.node.ObjectNode fieldSchema = mapper.createObjectNode();
            String fieldType = field.path("type").asString("string");
            fieldSchema.set("type", mapper.createArrayNode().add(fieldType).add("null"));
            if (field.has("enum")) {
                var allowedValues = (tools.jackson.databind.node.ArrayNode) field.path("enum").deepCopy();
                allowedValues.addNull();
                fieldSchema.set("enum", allowedValues);
            }
            fieldProperties.set(name, fieldSchema);
            requiredFields.add(name);
        }
        var fieldsSchema = mapper.createObjectNode().put("type", "object");
        fieldsSchema.set("properties", fieldProperties);
        fieldsSchema.set("required", requiredFields);
        fieldsSchema.put("additionalProperties", false);
        mutable.withObject("properties").set("fields", fieldsSchema);
        mutable.withArray("required").add("fields").add("validation");
        var validationSchema = mapper.createObjectNode().put("type", "object").put("additionalProperties", false);
        validationSchema.withArray("required").add("valid").add("errors");
        validationSchema.withObject("properties").set("valid", mapper.createObjectNode().put("type", "boolean"));
        validationSchema.withObject("properties").set("errors", mapper.createObjectNode()
                .put("type", "array").set("items", mapper.createObjectNode().put("type", "string")));
        mutable.withObject("properties").set("validation", validationSchema);
        return mutable.toString();
    }

    private void validateOptions(Map<String, String> options) {
        if (!options.isEmpty()) {
            throw ApiException.badRequest("INVALID_OPTIONS", "This capability release does not publish client-adjustable options.");
        }
    }
}
