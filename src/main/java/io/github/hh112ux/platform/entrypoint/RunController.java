package io.github.hh112ux.platform.entrypoint;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.RunEvent;
import io.github.hh112ux.platform.runtime.RunReceipt;
import io.github.hh112ux.platform.runtime.RunRequest;
import io.github.hh112ux.platform.runtime.RunResponse;
import io.github.hh112ux.platform.runtime.RunService;
import io.github.hh112ux.platform.runtime.RunSnapshot;
import io.github.hh112ux.platform.runtime.RuntimeProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}")
public class RunController {

    private final RunService service;
    private final CallerResolver callerResolver;
    private final RuntimeProperties properties;
    private final org.springframework.core.task.AsyncTaskExecutor executor;

    public RunController(RunService service, CallerResolver callerResolver,
                         RuntimeProperties properties, org.springframework.core.task.AsyncTaskExecutor executor) {
        this.service = service;
        this.callerResolver = callerResolver;
        this.properties = properties;
        this.executor = executor;
    }

    @PostMapping("/capabilities/{capabilityId}/versions/{version}/runs")
    public ResponseEntity<?> submit(@PathVariable String applicationId,
                                    @PathVariable @Pattern(regexp = "[a-z][a-z0-9-]{1,63}") String capabilityId,
                                    @PathVariable @Min(1) int version,
                                    @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 256) String idempotencyKey,
                                    @Valid @RequestBody RunRequest request,
                                    Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        caller.require("runs.create");
        var accepted = service.submit(caller, capabilityId, version, idempotencyKey, request);
        UUID runId = accepted.snapshot().runId();
        URI location = uri(applicationId, "/runs/" + runId);
        URI events = uri(applicationId, "/runs/" + runId + "/events");
        if (request.mode() == io.github.hh112ux.platform.runtime.RunMode.SYNC) {
            RunSnapshot settled = await(caller, runId, properties.synchronousWait());
            if (!callerResolver.stillAllowed(caller)) {
                throw ApiException.forbidden("The authorization expired during the synchronous wait.");
            }
            if (settled.status().terminal()) {
                return ResponseEntity.ok().location(location).body(service.response(settled));
            }
        }
        RunReceipt receipt = new RunReceipt(runId, accepted.snapshot().status(), location, events,
                accepted.snapshot().createdAt());
        return ResponseEntity.accepted().location(location).body(receipt);
    }

    @GetMapping("/runs")
    public List<RunResponse> list(@PathVariable String applicationId,
                                  @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit,
                                  Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        return service.recent(caller, limit).stream().map(service::response).toList();
    }

    @GetMapping("/runs/{runId}")
    public RunResponse get(@PathVariable String applicationId, @PathVariable UUID runId,
                           Authentication authentication) {
        return service.response(service.get(callerResolver.require(applicationId, authentication), runId));
    }

    @DeleteMapping("/runs/{runId}")
    public CancelResponse cancel(@PathVariable String applicationId, @PathVariable UUID runId,
                                 Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        boolean accepted = service.cancel(caller, runId);
        return new CancelResponse(service.response(service.get(caller, runId)), accepted);
    }

    @io.swagger.v3.oas.annotations.Operation(description = """
            Resume after Last-Event-ID. Idle streams send a keepalive comment every 15 seconds by default.
            Generation delta carries text. For text-candidates, append textDelta in order by candidateIndex
            (1-based, 1..3, possibly interleaved). Only a successful completed event carries validated
            candidates, validation and usage. The final snapshot is a full RunResponse without an event ID.
            Discard previews on failure, cancellation or timeout. cancelOnDisconnect defaults to false.
            """)
    @GetMapping(value = "/runs/{runId}/events", produces = "text/event-stream")
    public SseEmitter events(@PathVariable String applicationId, @PathVariable UUID runId,
                             @RequestHeader(value = "Last-Event-ID", defaultValue = "0")
                             @Min(0) @Max(Long.MAX_VALUE) long lastEventId,
                             @RequestParam(defaultValue = "false") boolean cancelOnDisconnect,
                             Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        if (cancelOnDisconnect) caller.require("runs.create");
        List<RunEvent> firstPage = service.events(caller, runId, lastEventId);
        SseEmitter emitter = new SseEmitter(Duration.ofMinutes(5).toMillis());
        var connected = new java.util.concurrent.atomic.AtomicBoolean(true);
        Runnable disconnect = () -> {
            if (connected.getAndSet(false) && cancelOnDisconnect) {
                executor.submit(() -> {
                    if (callerResolver.stillAllowed(caller)) service.cancel(caller, runId);
                });
            }
        };
        emitter.onCompletion(disconnect);
        emitter.onTimeout(disconnect);
        emitter.onError(error -> disconnect.run());
        executor.submit(() -> streamEvents(caller, runId, lastEventId, firstPage, emitter, connected, cancelOnDisconnect, disconnect));
        return emitter;
    }

    void streamEvents(Caller caller, UUID runId, long lastEventId, List<RunEvent> events,
                      SseEmitter emitter, java.util.concurrent.atomic.AtomicBoolean connected,
                      boolean cancelOnDisconnect, Runnable disconnect) {
        long cursor = lastEventId;
        long lastSent = System.nanoTime();
        long heartbeatNanos = properties.sseHeartbeatInterval().toNanos();
        boolean connectedSent = false;
        try {
            while (connected.get() && !Thread.currentThread().isInterrupted()) {
                if (!callerResolver.stillAllowed(caller)) {
                    connected.set(false);
                    emitter.complete();
                    return;
                }
                for (RunEvent event : events) {
                    if (caller.expired() || !connected.get()) {
                        emitter.complete();
                        return;
                    }
                    cursor = event.sequence();
                    emitter.send(SseEmitter.event().id(Long.toString(event.sequence()))
                            .name(event.type()).data(event.data()));
                    lastSent = System.nanoTime();
                }
                RunSnapshot snapshot = service.get(caller, runId);
                if (snapshot.status().terminal() && cursor >= snapshot.lastEventId()) {
                    if (connected.get() && callerResolver.stillAllowed(caller)) {
                        emitter.send(SseEmitter.event().name("snapshot").data(service.response(snapshot)));
                    }
                    connected.set(false);
                    emitter.complete();
                    return;
                }
                if (cursor >= snapshot.lastEventId()) {
                    long now = System.nanoTime();
                    if (!connectedSent && cancelOnDisconnect) {
                        emitter.send(SseEmitter.event().comment("connected"));
                        connectedSent = true;
                        lastSent = now;
                    } else if (now - lastSent >= heartbeatNanos) {
                        emitter.send(SseEmitter.event().comment("keepalive"));
                        lastSent = now;
                    }
                    Thread.sleep(120);
                }
                events = service.events(caller, runId, cursor);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            emitter.complete();
        } catch (Exception exception) {
            disconnect.run();
            emitter.completeWithError(exception);
        }
    }

    private RunSnapshot await(Caller caller, UUID runId, Duration wait) {
        long deadline = System.nanoTime() + wait.toNanos();
        RunSnapshot snapshot;
        do {
            snapshot = service.get(caller, runId);
            if (snapshot.status().terminal()) {
                return snapshot;
            }
            try {
                Thread.sleep(60);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw ApiException.unavailable("REQUEST_INTERRUPTED", "The synchronous wait was interrupted.");
            }
        } while (System.nanoTime() < deadline);
        return service.get(caller, runId);
    }

    private URI uri(String applicationId, String suffix) {
        return UriComponentsBuilder.fromPath("/api/v1/apps/{applicationId}")
                .path(suffix).buildAndExpand(applicationId).toUri();
    }

    public record CancelResponse(RunResponse run, boolean cancelRequested) {
    }
}
