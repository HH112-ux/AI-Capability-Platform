package io.github.hh112ux.platform.tools;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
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
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}/agents/runs")
public class AgentController {
    private final CallerResolver callers;
    private final AgentStore store;

    public AgentController(CallerResolver callers, AgentStore store) {
        this.callers = callers;
        this.store = store;
    }

    public record AgentTask(@NotBlank @Size(max = 256) String goal, @NotBlank @Size(max = 512) String text,
                       @Min(1) @Max(12) int maxSteps, @Min(1) @Max(600) int timeoutSeconds,
                       @Min(1) @Max(50000) int maxTokens, @Min(1) @Max(100000) int maxSimulatedMicrounits,
                       @Min(1) @Max(600) int approvalSeconds) {}

    public record AgentEvent(String action, String actor, Instant at, JsonNode detail) {}
    public record AgentRunView(UUID agentRunId, String status, AgentTask request, JsonNode state,
                               Instant createdAt, Instant updatedAt, Instant deadlineAt, List<AgentEvent> audit) {}
    public record AgentCancellation(UUID agentRunId, String status) {}

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AgentRunView submitAgent(@PathVariable String applicationId, Authentication authentication,
                           @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 256) String key,
                           @Valid @RequestBody AgentTask task) {
        Caller caller = owner(applicationId, authentication);
        caller.require("tools.read");
        caller.require("tools.execute");
        if (caller.issuedAt() == null || caller.expiresAt() == null) {
            throw ApiException.forbidden("An expiring delegated identity is required.");
        }
        return store.submit(caller, key, task);
    }

    @GetMapping("/{id}")
    public AgentRunView getAgent(@PathVariable String applicationId, Authentication authentication, @PathVariable UUID id) {
        var caller = owner(applicationId, authentication);
        caller.require("tools.read");
        return store.view(caller, id);
    }

    @DeleteMapping("/{id}")
    public AgentCancellation cancelAgent(@PathVariable String applicationId, Authentication authentication, @PathVariable UUID id) {
        return store.cancel(owner(applicationId, authentication), id);
    }

    private Caller owner(String app, Authentication authentication) {
        Caller caller = callers.require(app, authentication);
        caller.require("agents.run");
        return caller;
    }
}
