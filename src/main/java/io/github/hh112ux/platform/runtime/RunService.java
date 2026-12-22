package io.github.hh112ux.platform.runtime;

import java.util.concurrent.atomic.AtomicReference;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.kernel.CapabilityContract.Meter;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import io.github.hh112ux.platform.kernel.ExecutorRegistry;
import io.github.hh112ux.platform.kernel.DispatchDenied;
import io.github.hh112ux.platform.common.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RunService {

    private static final Logger log = LoggerFactory.getLogger(RunService.class);
    private final RunRepository repository;
    private final ExecutorRegistry registry;
    private final RuntimeProperties properties;
    private final BillingProperties billing;
    private final QuotaService quotas;
    private final TransactionTemplate transactions;

    public RunService(RunRepository repository, ExecutorRegistry registry, RuntimeProperties properties,
                      BillingProperties billing, QuotaService quotas, TransactionTemplate transactions) {
        this.repository = repository;
        this.registry = registry;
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
        if (request.input() == null || request.input().isNull()) {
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
                snapshot.progressPercent(), snapshot.lastEventId(), snapshot.createdAt(), snapshot.completedAt(), snapshot.lastDeltaEventId());
    }

    public boolean execute(RunSnapshot snapshot, String workerId) {
        var receipt = new AtomicReference<RunRepository.Usage>();
        try {
            if (!repository.renewLease(snapshot, workerId)) {
                return false;
            }
            var executor = registry.resolve(snapshot.release());
            var contract = executor.contract();
            String step = contract.plan().step();
            boolean metered = contract.plan().meter() != Meter.NONE;
            int attempt = metered ? repository.beginAttempt(snapshot, workerId, step) : 0;
            var caller = new Caller(snapshot.tenantId(), snapshot.applicationId(), snapshot.submittedBy(),
                    contract.scopes(), snapshot.expiresAt(), snapshot.issuedAt());
            repository.progress(snapshot, workerId, executor.prepareMessage(), 20);
            repository.progress(snapshot, workerId, executor.dispatchMessage(), 40);
            var deltas = new DeltaBuffer(text -> repository.appendDelta(snapshot, workerId, step, attempt, text));
            var result = executor.execute(new CapabilityExecutor.Context(caller, snapshot.release(), snapshot.binding(),
                    snapshot.input(), snapshot.deadlineAt(), snapshot.reservation(),
                    () -> {
                        repository.guardRead(snapshot, workerId);
                        deltas.flush();
                    }, deltas, dispatch -> {
                        if (!metered) {
                            repository.guardRead(snapshot, workerId);
                        } else if (dispatch.first()) {
                            repository.markAttemptSubmitted(snapshot, workerId, step, attempt, dispatch.resource());
                        } else {
                            repository.verifyAttemptRetry(snapshot, workerId, step, attempt, dispatch.resource());
                        }
                    }, completion -> {
                        var usage = RunRepository.Usage.from(completion, snapshot.currency());
                        receipt.set(usage);
                        repository.recordReceipt(snapshot, step, attempt, usage);
                        deltas.flush();
                        repository.progress(snapshot, workerId, "Validating model output against the published contract", 80);
                    }));
            var usage = metered ? java.util.Objects.requireNonNull(receipt.get())
                    : RunRepository.Usage.empty(snapshot.currency());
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
            if (exception instanceof DispatchDenied blocked) {
                repository.failAfterDispatch(snapshot, workerId, blocked);
            } else if (receipt.get() != null) {
                repository.failWithUsage(snapshot, workerId, exception.code(), exception.getMessage(),
                        receipt.get());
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
            if (receipt.get() != null) {
                repository.failWithUsage(snapshot, workerId, "RUN_EXECUTION_FAILED",
                        "The run failed while applying its published execution plan.",
                        receipt.get());
            } else {
                repository.fail(snapshot, workerId, "RUN_EXECUTION_FAILED", "The run failed while applying its published execution plan.");
            }
            return true;
        }
    }

    private void validateOptions(Map<String, String> options) {
        if (!options.isEmpty()) {
            throw ApiException.badRequest("INVALID_OPTIONS", "This capability release does not publish client-adjustable options.");
        }
    }
}
