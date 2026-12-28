package io.github.hh112ux.platform.analytics;

import java.io.IOException;
import java.time.LocalDate;

import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.analytics.OrderSnapshot.MetricCatalog;
import io.github.hh112ux.platform.analytics.OrderSnapshot.QueryResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}/analytics")
public class AnalyticsController {
    private final CallerResolver callers;
    private final AnalyticsService service;

    public AnalyticsController(CallerResolver callers, AnalyticsService service) {
        this.callers = callers;
        this.service = service;
    }

    @GetMapping("/catalog")
    public MetricCatalog analyticsCatalog(@PathVariable String applicationId, Authentication authentication) {
        return service.catalog(callers.require(applicationId, authentication));
    }

    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, requiredProperties = "question")
    record NaturalQuestion(@Schema(example = "华东的支付订单数是多少？") String question,
                           @Schema(minimum = "1") Integer maxSimulatedMicrounits) {}

    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, requiredProperties = "metric")
    record MetricQuestion(@Schema(allowableValues = {"paid_orders", "paid_amount"}) String metric,
                          LocalDate from, LocalDate to, @Schema(allowableValues = {"华东", "华北"}) String region,
                          @Schema(minimum = "1") Integer maxSimulatedMicrounits) {}

    @Operation(description = "Synthetic snapshot only. Requires analytics.read and for paid_amount analytics.revenue. "
            + "Supply both dates (inclusive UTC) or neither. Maximum 2048 bytes.",
            requestBody = @RequestBody(required = true, content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(oneOf = {NaturalQuestion.class, MetricQuestion.class}))))
    @PostMapping(value = "/queries", consumes = MediaType.APPLICATION_JSON_VALUE)
    public QueryResult queryMetrics(@PathVariable String applicationId, Authentication authentication,
                                    HttpServletRequest request) throws IOException {
        var caller = callers.require(applicationId, authentication);
        return service.query(caller, request.getInputStream().readNBytes(QueryPlanner.MAX_BYTES + 1));
    }
}
