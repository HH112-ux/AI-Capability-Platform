package io.github.hh112ux.platform.entrypoint;

import java.util.List;
import java.util.Map;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.catalog.BindingCandidateRequest;
import io.github.hh112ux.platform.catalog.BindingHistory;
import io.github.hh112ux.platform.catalog.BindingPromotionRequest;
import io.github.hh112ux.platform.catalog.BindingRollbackRequest;
import io.github.hh112ux.platform.catalog.BindingUpdate;
import io.github.hh112ux.platform.catalog.BindingView;
import io.github.hh112ux.platform.catalog.CapabilityDescriptor;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.catalog.CapabilityService;
import io.github.hh112ux.platform.catalog.PublishRequest;
import io.github.hh112ux.platform.inference.ModelRoutes;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class CapabilityController {

    private final CapabilityService service;
    private final CallerResolver callerResolver;

    public CapabilityController(CapabilityService service, CallerResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    @GetMapping("/health")
    @SecurityRequirements
    public Map<String, String> health() {
        return Map.of("status", "UP", "service", "ai-capability-platform", "displayName", "AI Capability Platform");
    }

    @GetMapping("/apps/{applicationId}/capabilities")
    public List<CapabilityDescriptor> list(@PathVariable String applicationId,
                                           Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        caller.require("capabilities.read");
        return service.available(caller);
    }

    @GetMapping("/apps/{applicationId}/capabilities/{capabilityId}/versions/{version}")
    public CapabilityDescriptor get(@PathVariable String applicationId,
                                    @PathVariable String capabilityId,
                                    @PathVariable @Min(1) int version,
                                    Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        caller.require("capabilities.read");
        return service.contract(caller, capabilityId, version);
    }

    @GetMapping("/apps/{applicationId}/admin/capabilities")
    public List<CapabilityRelease> published(@PathVariable String applicationId,
                                             Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        caller.require("platform.catalog.manage");
        return service.published(caller);
    }

    @GetMapping("/apps/{applicationId}/admin/capabilities/limits")
    public Map<String, Object> limits(@PathVariable String applicationId,
                                      Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        caller.require("platform.catalog.manage");
        return service.limits(caller);
    }

    @GetMapping("/apps/{applicationId}/admin/apps/{targetApplicationId}/deployments")
    public List<ModelRoutes.DeploymentSummary> grantedDeployments(@PathVariable String applicationId,
            @PathVariable String targetApplicationId, Authentication authentication) {
        return service.deployments(callerResolver.require(applicationId, authentication), targetApplicationId);
    }

    @GetMapping("/apps/{applicationId}/admin/apps/{targetApplicationId}/capabilities/{capabilityId}/bindings")
    public BindingHistory bindingHistory(@PathVariable String applicationId, @PathVariable String targetApplicationId,
                                         @PathVariable String capabilityId, Authentication authentication) {
        return service.bindings(callerResolver.require(applicationId, authentication), targetApplicationId, capabilityId);
    }

    @PostMapping("/apps/{applicationId}/admin/capabilities/releases")
    @ResponseStatus(HttpStatus.CREATED)
    public CapabilityRelease publish(@PathVariable String applicationId,
                                     @Valid @RequestBody PublishRequest request,
                                     Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        caller.require("platform.catalog.manage");
        return service.publish(caller, request);
    }

    @PostMapping("/apps/{applicationId}/admin/apps/{targetApplicationId}/capabilities/{capabilityId}/versions/{version}/activate")
    public BindingView activate(@PathVariable String applicationId,
                                @PathVariable String targetApplicationId,
                                @PathVariable String capabilityId,
                                @PathVariable @Min(1) int version,
                                @Valid @RequestBody BindingUpdate update,
                                Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        return service.activate(caller, targetApplicationId, capabilityId, version, update);
    }

    @PostMapping("/apps/{applicationId}/admin/apps/{targetApplicationId}/capabilities/{capabilityId}/versions/{version}/rollback")
    public BindingView rollback(@PathVariable String applicationId,
                                @PathVariable String targetApplicationId,
                                @PathVariable String capabilityId,
                                @PathVariable @Min(1) int version,
                                @Valid @RequestBody BindingRollbackRequest request,
                                Authentication authentication) {
        Caller caller = callerResolver.require(applicationId, authentication);
        caller.require("platform.catalog.manage");
        return service.rollback(caller, targetApplicationId, capabilityId, version,
                request.targetBindingRevision(), request.expectedCurrentRevision());
    }

    @PostMapping("/apps/{applicationId}/admin/apps/{targetApplicationId}/capabilities/{capabilityId}/versions/{version}/candidates")
    public BindingView candidate(@PathVariable String applicationId, @PathVariable String targetApplicationId,
                                 @PathVariable String capabilityId, @PathVariable @Min(1) int version,
                                 @Valid @RequestBody BindingCandidateRequest request, Authentication authentication) {
        return service.candidate(callerResolver.require(applicationId, authentication), targetApplicationId,
                capabilityId, version, request);
    }

    @PostMapping("/apps/{applicationId}/admin/apps/{targetApplicationId}/capabilities/{capabilityId}/versions/{version}/promote")
    public BindingView promote(@PathVariable String applicationId, @PathVariable String targetApplicationId,
                               @PathVariable String capabilityId, @PathVariable @Min(1) int version,
                               @Valid @RequestBody BindingPromotionRequest request, Authentication authentication) {
        return service.promote(callerResolver.require(applicationId, authentication), targetApplicationId,
                capabilityId, version, request);
    }
}
