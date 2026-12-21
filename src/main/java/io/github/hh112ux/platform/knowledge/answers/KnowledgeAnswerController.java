package io.github.hh112ux.platform.knowledge.answers;

import io.github.hh112ux.platform.access.CallerResolver;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/apps/{applicationId}")
public class KnowledgeAnswerController {
    private final CallerResolver callers;
    private final KnowledgeAnswerService service;
    private final RetrievalComparisonService comparisons;

    public KnowledgeAnswerController(CallerResolver callers, KnowledgeAnswerService service,
                              RetrievalComparisonService comparisons) {
        this.comparisons = comparisons;
        this.callers = callers;
        this.service = service;
    }

    @PostMapping("/knowledge/{spaceKey}/answers")
    public KnowledgeAnswer answer(@PathVariable String applicationId, @PathVariable String spaceKey,
                                  @Valid @RequestBody KnowledgeAnswerRequest request, Authentication authentication) {
        return service.answer(callers.require(applicationId, authentication), spaceKey, request);
    }

    @PostMapping("/admin/knowledge/{spaceKey}/retrieval-evaluations")
    public RetrievalEvaluation evaluate(@PathVariable String applicationId, @PathVariable String spaceKey,
                                        @Valid @RequestBody RetrievalEvaluationRequest request,
                                        Authentication authentication) {
        return service.evaluate(callers.require(applicationId, authentication), spaceKey, request);
    }

    @PostMapping("/admin/knowledge/{spaceKey}/retrieval-comparisons")
    public RetrievalComparisonService.Comparison compare(@PathVariable String applicationId, @PathVariable String spaceKey,
            @Valid @RequestBody RetrievalEvaluationRequest request, Authentication authentication) {
        return comparisons.compare(callers.require(applicationId, authentication), spaceKey, request);
    }
}
