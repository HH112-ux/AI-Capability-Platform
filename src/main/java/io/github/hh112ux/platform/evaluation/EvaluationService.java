package io.github.hh112ux.platform.evaluation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import io.github.hh112ux.platform.runtime.RunSnapshot;
import java.util.stream.Collectors;
import tools.jackson.databind.ObjectMapper;
import io.github.hh112ux.platform.common.FailureCode;
import io.github.hh112ux.platform.runtime.BillingProperties;
import java.util.UUID;

import io.github.hh112ux.platform.access.ApplicationAccess;
import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.SubjectAccessService;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import io.github.hh112ux.platform.runtime.RuntimeProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import io.github.hh112ux.platform.kernel.ExecutorRegistry;

@Service
public class EvaluationService {
    private final ApplicationAccess access;
    private final SubjectAccessService subjectAccess;

    private final EvaluationRepository repository;
    private final CapabilityRepository capabilities;
    private final ExecutorRegistry registry;
    private final TenantScope tenantScope;
    private final RuntimeProperties runtime;
    private final TransactionTemplate transactions;
    private final JsonSchemaService schemas;
    private final TaskScorers scorers;
    private final ObjectMapper mapper;
    private final BillingProperties billing;

    public EvaluationService(EvaluationRepository repository, CapabilityRepository capabilities,
                             ExecutorRegistry registry,
                             TenantScope tenantScope, RuntimeProperties runtime, TransactionTemplate transactions,
                             JsonSchemaService schemas,
                             ApplicationAccess access, SubjectAccessService subjectAccess,
                             TaskScorers scorers, ObjectMapper mapper, BillingProperties billing) {
        this.scorers = scorers;
        this.mapper = mapper;
        this.billing = billing;
        this.access = access;
        this.subjectAccess = subjectAccess;
        this.repository = repository;
        this.capabilities = capabilities;
        this.registry = registry;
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

    /** Score persisted outputs in workflow order. No second execution, charge or release eligibility. */
    public List<Map<String, Object>> assessWorkflow(Caller caller, String key, int revision,
                                                            List<RunSnapshot> steps) {
        caller.require("platform.catalog.manage");
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            var dataset = repository.dataset(caller, key, revision).orElseThrow(() ->
                    ApiException.notFound("EVALUATION_DATASET_NOT_FOUND", "The evaluation dataset is unavailable."));
            if (dataset.cases().size() != steps.size()) throw TaskScorer.invalid();
            var results = new ArrayList<Map<String, Object>>();
            for (int i = 0; i < steps.size(); i++) {
                var step = steps.get(i);
                var sample = dataset.cases().get(i);
                var executor = registry.resolve(step.release());
                executor.authorizeRead(caller, step.input(), step.output());
                if (!sample.input().equals(step.input()) || !executor.contract().outcomes().contains(sample.expectedOutcome())
                        || !schemas.validate(step.release().outputSchema(), sample.expectedOutput()).valid()) {
                    throw TaskScorer.invalid();
                }
                scorers.validate(executor, sample);
                var actual = new CapabilityExecutor.Result(step.output(), step.validation(), step.outcome());
                var quality = scorers.assess(executor, sample, actual,
                        executor.matches(sample.expectedOutcome(), sample.expectedOutput(), actual));
                results.add(Map.of("runId", step.runId(), "caseId", sample.caseId(), "quality", quality));
            }
            return results;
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
            var executor = registry.resolve(release);
            executor.contract().authorize(caller);
            for (EvaluationRepository.EvaluationCase evaluationCase : dataset.cases()) {
                executor.validateSize(evaluationCase.input(), runtime.maximumInputCharacters());
                if (!executor.contract().outcomes().contains(evaluationCase.expectedOutcome())) {
                    throw ApiException.badRequest("INVALID_EVALUATION", "The expected outcome is not published.");
                }
                if (!schemas.validate(release.inputSchema(), evaluationCase.input()).valid()) {
                    throw ApiException.badRequest("INVALID_EVALUATION", "An evaluation input does not match the published input schema.");
                }
                executor.validateInput(evaluationCase.input(), runtime.maximumInputCharacters());
                scorers.validate(executor, evaluationCase);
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
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            var run = repository.requireRun(caller, evaluationRunId);
            var executor = registry.resolve(capabilities.release(caller.tenantId(), run.capabilityId(), run.version()).orElseThrow());
            executor.contract().authorize(caller);
            var results = repository.results(caller, evaluationRunId);
            if (!executor.contract().scopes().isEmpty()) {
                var cases = repository.dataset(caller, run.datasetKey(), run.datasetRevision()).orElseThrow().cases();
                for (var result : results) {
                    var sample = cases.stream().filter(c -> c.caseId().equals(result.caseId())).findFirst().orElseThrow();
                    executor.authorizeRead(caller, sample.input(), result.output());
                    executor.authorizeRead(caller, sample.input(), result.expectedOutput());
                }
            }
            return results;
        });
    }

    public void review(Caller caller, UUID runId, UUID caseId, EvaluationReview review) {
        caller.require("platform.catalog.manage");
        transactions.executeWithoutResult(tx -> {
            tenantScope.activate(caller);
            if (!"SUCCEEDED".equals(repository.requireRun(caller, runId).status())) {
                throw ApiException.conflict("REVIEW_UNAVAILABLE", "Evaluation has not completed.");
            }
            // Reuse the same scope and live evidence checks as the results endpoint.
            if (results(caller, runId).stream().noneMatch(row -> row.caseId().equals(caseId))) {
                throw ApiException.notFound("EVALUATION_CASE_NOT_FOUND", "The result is unavailable.");
            }
            repository.review(caller, runId, caseId, review);
        });
    }

    public void execute(EvaluationRepository.EvaluationWork claimed, String workerId) {
        EvaluationRepository.EvaluationWork work = claimed.withWorker(workerId);
        EvaluationRepository.EvaluationExecution execution;
        try {
            execution = repository.execution(work);
        } catch (ApiException exception) {
            repository.fail(work, FailureCode.safe(exception.code()), "The evaluation could not be completed.");
            return;
        } catch (RuntimeException exception) {
            repository.fail(work, "EVALUATION_EXECUTION_FAILED", "The evaluation snapshot could not be loaded.");
            return;
        }
        var completed = execution.completed().stream().collect(Collectors.toMap(EvaluationCaseResult::caseId, row -> row));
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
            var previous = completed.get(evaluationCase.caseId());
            if (previous != null) {
                if ("PASSED".equals(previous.status())) passed++;
                else failed++;
                weighted = weighted.add(BigDecimal.valueOf(previous.score()).multiply(BigDecimal.valueOf(evaluationCase.weight())));
                continue;
            }
            Instant started = Instant.now();
            var usage = new EvaluationUsage(mapper, billing.currency());
            try {
                var executor = registry.resolve(execution.release());
                var caller = new Caller(work.tenantId(), work.applicationId(), execution.createdBy(),
                        executor.contract().scopes(), execution.expiresAt(), execution.issuedAt());
                Runnable checkpoint = () -> {
                    if (!repository.renew(work, (int) runtime.leaseDuration().toSeconds())) {
                        throw ApiException.unavailable("EVALUATION_TIMEOUT", "Evaluation lease or deadline expired.");
                    }
                    access.requireActive(work.tenantId(), work.applicationId());
                    subjectAccess.requireAvailable(work.tenantId(), work.applicationId(),
                            execution.createdBy(), execution.createdAt());
                };
                var output = executor.execute(new CapabilityExecutor.Context(caller, execution.release(),
                        execution.binding(), evaluationCase.input(), execution.deadlineAt(),
                        execution.binding().budgetLimit(), checkpoint, null,
                        dispatch -> {
                            checkpoint.run();
                            if (dispatch.provider() != null) {
                                usage.dispatch(dispatch);
                                // Persist the route before sending. A lost worker cannot imply free inference.
                                repository.markDispatched(work, evaluationCase.caseId(), usage.snapshot());
                            }
                        }, usage::receive));
                boolean matches = executor.matches(evaluationCase.expectedOutcome(), evaluationCase.expectedOutput(), output);
                var assessment = scorers.assess(executor, evaluationCase, output, matches);
                BigDecimal score = matches ? BigDecimal.ONE : BigDecimal.ZERO;
                repository.saveResult(work, evaluationCase, matches ? "PASSED" : "FAILED", output.outcome(), score,
                        output.output(), output.validation(), matches ? null : "OUTPUT_MISMATCH",
                        matches ? null : "The output did not match the expected evaluation result.", elapsedMillis(started),
                        assessment, usage.snapshot());
                if (matches) {
                    passed++;
                } else {
                    failed++;
                }
                weighted = weighted.add(score.multiply(BigDecimal.valueOf(evaluationCase.weight())));
            } catch (ApiException exception) {
                if (List.of("APPLICATION_INACTIVE", "SUBJECT_ACCESS_REVOKED", "SUBJECT_ACCESS_STALE", "EVALUATION_TIMEOUT")
                        .contains(exception.code())) {
                    repository.fail(work, FailureCode.safe(exception.code()), "The evaluation could not be completed.");
                    return;
                }
                failed++;
                repository.saveResult(work, evaluationCase, "ERROR", null, BigDecimal.ZERO, null, exception.validation(),
                        FailureCode.safe(exception.code()), "The evaluation could not be completed.", elapsedMillis(started),
                        TaskScorers.error(exception), usage.snapshot());
            } catch (RuntimeException exception) {
                failed++;
                repository.saveResult(work, evaluationCase, "ERROR", null, BigDecimal.ZERO, null, null,
                        "EVALUATION_CASE_FAILED", "The evaluation case could not be completed.", elapsedMillis(started),
                        TaskScorers.error("EVALUATION_CASE_FAILED"), usage.snapshot());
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
            if (!registry.supportsOutcome(evaluationCase.expectedOutcome())) {
                throw ApiException.badRequest("INVALID_EVALUATION", "The expected outcome is not supported.");
            }
        }
    }

    private long elapsedMillis(Instant started) {
        return Math.max(0, Duration.between(started, Instant.now()).toMillis());
    }
}
