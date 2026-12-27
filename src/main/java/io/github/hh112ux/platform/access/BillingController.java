package io.github.hh112ux.platform.access;

import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}/admin/apps/{targetApplicationId}/billing")
public class BillingController {
    private final CallerResolver callers;
    private final BillingService billing;

    public BillingController(CallerResolver callers, BillingService billing) {
        this.callers = callers;
        this.billing = billing;
    }

    @GetMapping
    public BillingService.BillingReport billingReport(
            @PathVariable String applicationId, @PathVariable String targetApplicationId,
            @RequestParam("from") String start, @RequestParam("to") String end,
            HttpServletRequest request, Authentication authentication) {
        return billing.report(callers.require(applicationId, authentication), targetApplicationId,
                UsageWindow.parse(request, start, end, Set.of("from", "to")));
    }

    @GetMapping("/runs/{runId}")
    public BillingService.RunLedger runLedger(@PathVariable String applicationId,
            @PathVariable String targetApplicationId, @PathVariable UUID runId,
            HttpServletRequest request, Authentication authentication) {
        if (!request.getParameterMap().isEmpty()) {
            throw ApiException.badRequest("INVALID_USAGE_FILTER", "The Run ledger does not accept query parameters.");
        }
        return billing.run(callers.require(applicationId, authentication), targetApplicationId, runId);
    }
}
