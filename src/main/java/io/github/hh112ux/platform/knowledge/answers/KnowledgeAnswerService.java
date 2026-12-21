package io.github.hh112ux.platform.knowledge.answers;

import java.util.ArrayList;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeSearchRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.KnowledgeSpaceView;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeAnswerService {
    private final KnowledgeService knowledge;

    public KnowledgeAnswerService(KnowledgeService knowledge) {
        this.knowledge = knowledge;
    }

    public KnowledgeAnswer answer(Caller caller, String spaceKey, KnowledgeAnswerRequest request) {
        caller.require("knowledge.read");
        var hits = knowledge.search(caller, spaceKey, new KnowledgeSearchRequest(request.question(), request.topK()));
        return EvidenceExtractor.extract(request.question(), hits);
    }

    public RetrievalEvaluation evaluate(Caller caller, String spaceKey, RetrievalEvaluationRequest request) {
        caller.require("knowledge.manage");
        caller.require("knowledge.read");
        var space = space(caller, spaceKey);
        var results = new ArrayList<RetrievalEvaluation.SampleResult>();
        for (var sample : request.samples()) {
            var hits = knowledge.search(caller, spaceKey, new KnowledgeSearchRequest(sample.query(), request.topK()));
            if (hits.stream().anyMatch(hit -> hit.indexRevision() != space.activeIndexRevision())) {
                throw changedIndex();
            }
            results.add(RetrievalEvaluation.score(sample.expectedSourceKeys(), hits));
        }
        // Check metadata even if every search was empty. Do not keep a transaction open across searches.
        if (!space.equals(space(caller, spaceKey))) {
            throw changedIndex();
        }
        return RetrievalEvaluation.summarize(space.activeIndexRevision(), request.topK(), results);
    }

    private KnowledgeSpaceView space(Caller caller, String spaceKey) {
        return knowledge.spaces(caller).stream().filter(space -> space.spaceKey().equals(spaceKey)).findFirst()
                .orElseThrow(() -> ApiException.notFound("KNOWLEDGE_SPACE_NOT_FOUND", "The knowledge space is unavailable."));
    }

    private static ApiException changedIndex() {
        return ApiException.conflict("KNOWLEDGE_INDEX_CHANGED", "The active index changed during retrieval evaluation.");
    }
}
