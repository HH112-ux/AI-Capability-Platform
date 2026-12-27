package io.github.hh112ux.platform.knowledge.answers;

import java.util.ArrayList;
import java.util.List;
import io.github.hh112ux.platform.inference.LocalEvidenceSelector;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeSearchRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.KnowledgeSpaceView;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeAnswerService implements KnowledgeAnswerPort {
    @Value("${platform.knowledge.k01-enabled:false}")
    private boolean k01Enabled;

    private final KnowledgeService knowledge;

    private final LocalEvidenceSelector selector;

    public KnowledgeAnswerService(KnowledgeService knowledge, LocalEvidenceSelector selector) {
        this.selector = selector;
        this.knowledge = knowledge;
    }

    @Override
    public void requireVisible(Caller caller, String spaceKey, KnowledgeAnswer answer) {
        caller.require("knowledge.read");
        if (answer.citations().isEmpty()) return;
        var chunks = answer.citations().stream().map(KnowledgeAnswer.Citation::chunkId).distinct().toList();
        knowledge.requireVisible(caller, spaceKey, answer.citations().getFirst().indexRevision(), chunks);
    }

    @Override
    public KnowledgeAnswer answer(Caller caller, String spaceKey, KnowledgeAnswerRequest request) {
        caller.require("knowledge.read");
        var query = new KnowledgeSearchRequest(request.question(), request.topK());
        var answer = EvidenceExtractor.extract(request.question(), knowledge.search(caller, spaceKey, query), k01Enabled);
        if (answer.citations().isEmpty()) return answer;
        if (!Boolean.TRUE.equals(request.localSelection())) return checked(caller, spaceKey, answer);
        var refused = new KnowledgeAnswer("INSUFFICIENT_EVIDENCE", null, List.of());
        var chunks = answer.citations().stream().map(KnowledgeAnswer.Citation::chunkId).toList();
        long revision = answer.citations().getFirst().indexRevision();
        int choice;
        try {
            choice = selector.choose(request.question(), answer.citations().stream()
                    .map(KnowledgeAnswer.Citation::quote).toList(),
                    () -> knowledge.requireVisible(caller, spaceKey, revision, chunks));
        } catch (ApiException change) {
            if ("KNOWLEDGE_EVIDENCE_CHANGED".equals(change.code())) return refused;
            throw change;
        }
        if (choice < 1 || choice > answer.citations().size()) return refused;
        var selected = answer.citations().get(choice - 1);
        // The ACL, revision or active index may have changed during inference.
        var current = knowledge.search(caller, spaceKey, query).stream()
                .filter(hit -> hit.chunkId().equals(selected.chunkId()) && hit.indexRevision() == selected.indexRevision())
                .toList();
        return checked(caller, spaceKey, EvidenceExtractor.extract(request.question(), current, k01Enabled));
    }

    // Search and extraction do not share a transaction. Recheck even when ranking changes are disabled.
    private KnowledgeAnswer checked(Caller caller, String spaceKey, KnowledgeAnswer answer) {
        try {
            requireVisible(caller, spaceKey, answer);
            return answer;
        } catch (ApiException change) {
            if (!"KNOWLEDGE_EVIDENCE_CHANGED".equals(change.code())) throw change;
            return new KnowledgeAnswer("INSUFFICIENT_EVIDENCE", null, List.of());
        }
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
