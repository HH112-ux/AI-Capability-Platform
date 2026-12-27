package io.github.hh112ux.platform.evaluation;

import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import jakarta.validation.Valid;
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
@RequestMapping("/api/v1/apps/{applicationId}/admin/evaluations")
public class EvaluationController {

    private final EvaluationService service;
    private final CallerResolver callerResolver;

    public EvaluationController(EvaluationService service, CallerResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    @PostMapping("/datasets")
    @ResponseStatus(HttpStatus.CREATED)
    public EvaluationDatasetView createDataset(@PathVariable String applicationId,
                                               @Valid @RequestBody EvaluationDatasetRequest request,
                                               Authentication authentication) {
        return service.createDataset(caller(applicationId, authentication), request);
    }

    @GetMapping("/datasets")
    public List<EvaluationDatasetView> datasets(@PathVariable String applicationId,
                                               Authentication authentication) {
        return service.datasets(caller(applicationId, authentication));
    }

    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public EvaluationRunResponse start(@PathVariable String applicationId,
                                       @Valid @RequestBody EvaluationRunRequest request,
                                       Authentication authentication) {
        return service.start(caller(applicationId, authentication), request);
    }

    @GetMapping("/runs/{evaluationRunId}")
    public EvaluationRunResponse get(@PathVariable String applicationId,
                                     @PathVariable UUID evaluationRunId,
                                     Authentication authentication) {
        return service.get(caller(applicationId, authentication), evaluationRunId);
    }

    @GetMapping("/runs/{evaluationRunId}/results")
    public List<EvaluationCaseResult> results(@PathVariable String applicationId,
                                              @PathVariable UUID evaluationRunId,
                                              Authentication authentication) {
        return service.results(caller(applicationId, authentication), evaluationRunId);
    }

    @PostMapping("/runs/{evaluationRunId}/results/{caseId}/review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void review(@PathVariable String applicationId, @PathVariable UUID evaluationRunId,
                       @PathVariable UUID caseId, @Valid @RequestBody EvaluationReview review,
                       Authentication authentication) {
        service.review(caller(applicationId, authentication), evaluationRunId, caseId, review);
    }

    private Caller caller(String applicationId, Authentication authentication) {
        return callerResolver.require(applicationId, authentication);
    }
}
