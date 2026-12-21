package io.github.hh112ux.platform.knowledge.retrieval;

import io.github.hh112ux.platform.access.CallerResolver;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class EmbeddingController {

    private final CallerResolver callers;
    private final HybridRetrievalService retrieval;

    EmbeddingController(CallerResolver callers, HybridRetrievalService retrieval) {
        this.callers = callers;
        this.retrieval = retrieval;
    }

    @PostMapping("/api/v1/apps/{applicationId}/admin/knowledge/{spaceKey}/embeddings")
    HybridRetrievalService.IndexBatch index(@PathVariable String applicationId, @PathVariable String spaceKey,
                                            Authentication authentication) {
        return retrieval.index(callers.require(applicationId, authentication), spaceKey);
    }
}
