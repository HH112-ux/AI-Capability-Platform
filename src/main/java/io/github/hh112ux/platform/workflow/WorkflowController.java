package io.github.hh112ux.platform.workflow;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}")
public class WorkflowController {

    private static final ExecutorService EVENT_STREAMS = Executors.newVirtualThreadPerTaskExecutor();

    private final WorkflowService service;
    private final CallerResolver callerResolver;

    public WorkflowController(WorkflowService service, CallerResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    @PostMapping("/admin/workflows")
    @ResponseStatus(HttpStatus.CREATED)
    public WorkflowView register(@PathVariable String applicationId,
                                 @Valid @RequestBody WorkflowRegistrationRequest request,
                                 Authentication authentication) {
        return service.register(caller(applicationId, authentication), request);
    }

    @GetMapping("/workflows")
    public List<WorkflowView> list(@PathVariable String applicationId, Authentication authentication) {
        return service.list(caller(applicationId, authentication));
    }

    @GetMapping("/workflows/{workflowKey}/versions/{version}")
    public WorkflowView get(@PathVariable String applicationId, @PathVariable String workflowKey,
                            @PathVariable @Min(1) int version, Authentication authentication) {
        return service.get(caller(applicationId, authentication), workflowKey, version);
    }

    @PostMapping("/workflows/{workflowKey}/versions/{version}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public WorkflowRunView start(@PathVariable String applicationId,
                                 @PathVariable String workflowKey,
                                 @PathVariable @Min(1) int version,
                                 @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 256) String idempotencyKey,
                                 @Valid @RequestBody WorkflowRunRequest request,
                                 Authentication authentication) {
        return service.start(caller(applicationId, authentication), workflowKey, version, idempotencyKey, request);
    }

    @GetMapping("/workflows/runs/{workflowRunId}")
    public WorkflowRunView getRun(@PathVariable String applicationId, @PathVariable UUID workflowRunId,
                                  Authentication authentication) {
        return service.getRun(caller(applicationId, authentication), workflowRunId);
    }

    @DeleteMapping("/workflows/runs/{workflowRunId}")
    public WorkflowRunView cancelRun(@PathVariable String applicationId, @PathVariable UUID workflowRunId,
                                     Authentication authentication) {
        return service.cancel(caller(applicationId, authentication), workflowRunId);
    }

    @GetMapping(value = "/workflows/runs/{workflowRunId}/events", produces = "text/event-stream")
    public SseEmitter events(@PathVariable String applicationId, @PathVariable UUID workflowRunId,
                             @RequestHeader(name = "Last-Event-ID", defaultValue = "0") long lastEventId,
                             Authentication authentication) {
        Caller caller = caller(applicationId, authentication);
        var initial = service.getRun(caller, workflowRunId);
        if (lastEventId < 0 || lastEventId > initial.lastEventId()) {
            throw ApiException.badRequest("INVALID_EVENT_CURSOR", "The cursor is outside the workflow event range.");
        }
        SseEmitter emitter = new SseEmitter(TimeUnit.MINUTES.toMillis(5));
        AtomicBoolean connected = new AtomicBoolean(true);
        emitter.onCompletion(() -> connected.set(false));
        emitter.onTimeout(() -> connected.set(false));
        emitter.onError(exception -> connected.set(false));
        EVENT_STREAMS.execute(() -> streamEvents(caller, workflowRunId, lastEventId, emitter, connected));
        return emitter;
    }

    private void streamEvents(Caller caller, UUID workflowRunId, long lastEventId, SseEmitter emitter, AtomicBoolean connected) {
        long cursor = lastEventId;
        long lastHeartbeat = System.nanoTime();
        try {
            while (connected.get()) {
                var events = service.events(caller, workflowRunId, cursor);
                if (!callerResolver.stillAllowed(caller)) {
                    emitter.complete();
                    return;
                }
                for (var event : events) {
                    if (caller.expired() || !connected.get()) {
                        emitter.complete();
                        return;
                    }
                    cursor = event.sequence();
                    emitter.send(SseEmitter.event().id(Long.toString(cursor)).name(event.type()).data(event.data()));
                }
                if (!events.isEmpty()) {
                    continue;
                }
                if (connected.get()) {
                    WorkflowRunView snapshot = service.getRun(caller, workflowRunId);
                    if (cursor < snapshot.lastEventId()) {
                        continue;
                    }
                    if (snapshot.completedAt() != null) {
                        if (callerResolver.stillAllowed(caller)) {
                            emitter.send(SseEmitter.event().name("snapshot").data(snapshot));
                        }
                        emitter.complete();
                        return;
                    }
                }
                if (System.nanoTime() - lastHeartbeat >= TimeUnit.SECONDS.toNanos(15)) {
                    emitter.send(SseEmitter.event().comment("keep-alive"));
                    lastHeartbeat = System.nanoTime();
                }
                Thread.sleep(1000);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            emitter.complete();
        } catch (Exception exception) {
            emitter.completeWithError(exception);
        }
    }

    private Caller caller(String applicationId, Authentication authentication) {
        return callerResolver.require(applicationId, authentication);
    }
}
