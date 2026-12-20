package io.github.hh112ux.platform.tools;

import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}")
public class ToolController {

    private final ToolService service;
    private final CallerResolver callerResolver;
    private final ToolProposalService proposals;

    public ToolController(ToolService service, CallerResolver callerResolver, ToolProposalService proposals) {
        this.proposals = proposals;
        this.service = service;
        this.callerResolver = callerResolver;
    }

    @PostMapping("/admin/tools")
    @ResponseStatus(HttpStatus.CREATED)
    public ToolView register(@PathVariable String applicationId,
                             @Valid @RequestBody ToolRegistrationRequest request,
                             Authentication authentication) {
        return service.register(caller(applicationId, authentication), request);
    }

    @GetMapping("/tools")
    public List<ToolView> list(@PathVariable String applicationId, Authentication authentication) {
        return service.list(caller(applicationId, authentication));
    }

    @GetMapping("/tools/{toolKey}/versions/{version}")
    public ToolView get(@PathVariable String applicationId, @PathVariable String toolKey,
                        @PathVariable @Min(1) int version, Authentication authentication) {
        return service.get(caller(applicationId, authentication), toolKey, version);
    }

    @DeleteMapping("/admin/tools/{toolKey}/versions/{version}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(@PathVariable String applicationId, @PathVariable String toolKey,
                        @PathVariable @Min(1) int version, Authentication authentication) {
        service.disable(caller(applicationId, authentication), toolKey, version);
    }

    @PostMapping("/tools/{toolKey}/versions/{version}/invocations")
    public ToolInvocationResponse invoke(@PathVariable String applicationId, @PathVariable String toolKey,
                                         @PathVariable @Min(1) int version,
                                         @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 256) String idempotencyKey,
                                         @Valid @RequestBody ToolInvocationRequest request,
                                         Authentication authentication) {
        return service.invoke(caller(applicationId, authentication), toolKey, version, idempotencyKey, request);
    }

    @GetMapping("/tools/invocations/{invocationId}")
    public ToolInvocationResponse invocation(@PathVariable String applicationId,
                                             @PathVariable UUID invocationId,
                                             Authentication authentication) {
        return service.getInvocation(caller(applicationId, authentication), invocationId);
    }

    @PostMapping("/tools/{toolKey}/versions/{version}/proposals")
    @ResponseStatus(HttpStatus.CREATED)
    public ToolProposalView propose(@PathVariable String applicationId, @PathVariable String toolKey,
                                    @PathVariable @Min(1) int version,
                                    @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 256) String key,
                                    @Valid @RequestBody ToolProposalRequest request, Authentication authentication) {
        return proposals.create(caller(applicationId, authentication), toolKey, version, key, request);
    }

    @GetMapping("/tools/proposals")
    public List<PendingToolProposal> pending(@PathVariable String applicationId,
                                             @RequestParam(defaultValue = "25") @Min(1) @Max(100) int limit,
                                             Authentication authentication) {
        return proposals.pending(caller(applicationId, authentication), limit);
    }

    @GetMapping("/tools/proposals/{proposalId}")
    public ToolProposalView proposal(@PathVariable String applicationId, @PathVariable UUID proposalId,
                                     Authentication authentication) {
        return proposals.get(caller(applicationId, authentication), proposalId);
    }

    @PostMapping("/tools/proposals/{proposalId}/decisions")
    public ToolProposalView decide(@PathVariable String applicationId, @PathVariable UUID proposalId,
                                   @Valid @RequestBody ToolDecisionRequest request, Authentication authentication) {
        return proposals.decide(caller(applicationId, authentication), proposalId, request);
    }

    private Caller caller(String applicationId, Authentication authentication) {
        return callerResolver.require(applicationId, authentication);
    }
}
