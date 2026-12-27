package io.github.hh112ux.platform.access;

import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DashboardController {
    private static final Set<String> FILTERS = Set.of("from", "to", "targetApplicationId");
    private final CallerResolver callers;
    private final DashboardService dashboard;

    public DashboardController(CallerResolver callers, DashboardService dashboard) {
        this.callers = callers;
        this.dashboard = dashboard;
    }

    @GetMapping("/api/v1/apps/{applicationId}/admin/dashboard")
    public DashboardService.Dashboard dashboard(@PathVariable String applicationId, Authentication authentication,
                                                 @RequestParam("from") String start, @RequestParam("to") String end,
                                                 @RequestParam(required = false) String targetApplicationId,
                                                 HttpServletRequest request) {
        Caller caller = callers.require(applicationId, authentication);
        return dashboard.read(caller, UsageWindow.parse(request, start, end, FILTERS), targetApplicationId);
    }
}
