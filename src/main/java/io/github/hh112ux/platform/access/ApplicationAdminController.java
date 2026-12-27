package io.github.hh112ux.platform.access;

import java.time.Instant;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}/admin/applications")
public class ApplicationAdminController {
    private final CallerResolver callers;
    private final ApplicationAdminService applications;

    public ApplicationAdminController(CallerResolver callers, ApplicationAdminService applications) {
        this.callers = callers;
        this.applications = applications;
    }

    @GetMapping
    public ApplicationDirectory listApplications(@PathVariable String applicationId, Authentication authentication) {
        return applications.list(callers.require(applicationId, authentication));
    }

    @PutMapping("/{targetApplicationId}")
    public ApplicationSummary registerApplication(
            @PathVariable String applicationId,
            @PathVariable @Pattern(regexp = "[a-z0-9][a-z0-9-]{0,127}") String targetApplicationId,
            @Valid @RequestBody RegisterApplication request, Authentication authentication) {
        return applications.register(callers.require(applicationId, authentication),
                targetApplicationId, request.displayName().strip());
    }

    @PutMapping("/{targetApplicationId}/status")
    public ApplicationSummary setApplicationStatus(
            @PathVariable String applicationId, @PathVariable String targetApplicationId,
            @Valid @RequestBody ApplicationStatus request, Authentication authentication) {
        return applications.setStatus(callers.require(applicationId, authentication),
                targetApplicationId, request.active());
    }

    @GetMapping("/{targetApplicationId}/audit")
    public List<ApplicationAuditEvent> listApplicationAudit(
            @PathVariable String applicationId, @PathVariable String targetApplicationId,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit,
            @RequestParam(required = false) @Min(1) Long beforeAuditId, Authentication authentication) {
        return applications.audit(callers.require(applicationId, authentication),
                targetApplicationId, limit, beforeAuditId);
    }

    public record RegisterApplication(
            @NotBlank @Size(max = 200) @Pattern(regexp = "[^\\p{Cc}]+") String displayName) {}
    public record ApplicationStatus(@NotNull Boolean active) {}
    public record ApplicationSummary(String applicationId, String displayName, boolean active, Instant createdAt) {}
    public record ApplicationDirectory(boolean canManage, List<ApplicationSummary> applications) {}
    public record ApplicationAuditEvent(String auditId, String action, Instant createdAt) {}
}
