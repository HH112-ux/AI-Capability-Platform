package io.github.hh112ux.platform.knowledge.answers;

import java.util.ArrayList;
import java.util.List;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeRepository;
import io.github.hh112ux.platform.knowledge.KnowledgeSearchRequest;
import io.github.hh112ux.platform.knowledge.retrieval.HybridRetrievalService;
import org.springframework.stereotype.Service;

@Service
public class RetrievalComparisonService {
    private final KnowledgeRepository repository;
    private final HybridRetrievalService retrieval;

    RetrievalComparisonService(KnowledgeRepository repository, HybridRetrievalService retrieval) {
        this.repository = repository;
        this.retrieval = retrieval;
    }

    public Comparison compare(Caller caller, String key, RetrievalEvaluationRequest request) {
        caller.require("knowledge.manage");
        caller.require("knowledge.read");
        var space = repository.space(caller, key).orElseThrow(() ->
                ApiException.notFound("KNOWLEDGE_SPACE_NOT_FOUND", "The knowledge space is unavailable."));
        String model = retrieval.requireCompleteIndex(caller, key);
        var lexical = new Measurements();
        var hybrid = new Measurements();
        for (int i = 0; i < request.samples().size(); i++) {
            var sample = request.samples().get(i);
            var query = new KnowledgeSearchRequest(sample.query(), request.topK());
            // Alternate order to reduce systematic cache warming of the second path.
            for (int pass = 0; pass < 2; pass++) {
                boolean vectors = (i + pass) % 2 == 1;
                var measurements = vectors ? hybrid : lexical;
                long start = System.nanoTime();
                var hits = vectors ? retrieval.search(caller, key, query) : retrieval.lexical(caller, key, query);
                measurements.nanos.add(System.nanoTime() - start);
                if (hits.stream().anyMatch(hit -> hit.indexRevision() != space.activeIndexRevision())) {
                    throw changed();
                }
                measurements.scores.add(RetrievalEvaluation.score(sample.expectedSourceKeys(), hits));
            }
            // Includes empty result sets and changes to document ACLs without an index activation.
            if (repository.space(caller, key).filter(space::equals).isEmpty()) throw changed();
        }
        return new Comparison(model, lexical.finish(space.activeIndexRevision(), request.topK()),
                hybrid.finish(space.activeIndexRevision(), request.topK()));
    }

    private static ApiException changed() {
        return ApiException.conflict("KNOWLEDGE_INDEX_CHANGED", "The knowledge space changed during comparison.");
    }

    private static final class Measurements {
        private final List<Long> nanos = new ArrayList<>();
        private final List<RetrievalEvaluation.SampleResult> scores = new ArrayList<>();

        Result finish(long revision, int topK) {
            List<Double> sampleLatencies = nanos.stream()
                    .map(nanosValue -> nanosValue / 1_000_000.0).toList();
            List<Long> sorted = new ArrayList<>(nanos);
            sorted.sort(Long::compare);
            int rank = (int) Math.ceil(sorted.size() * 0.95);
            return new Result(RetrievalEvaluation.summarize(revision, topK, scores),
                    sorted.get(rank - 1) / 1_000_000.0, sampleLatencies);
        }
    }

    public record Result(RetrievalEvaluation metrics, double p95Millis, List<Double> sampleLatenciesMillis) {
        public Result(RetrievalEvaluation metrics, double p95Millis) {
            this(metrics, p95Millis, List.of());
        }

        public Result {
            sampleLatenciesMillis = sampleLatenciesMillis == null ? List.of() : List.copyOf(sampleLatenciesMillis);
        }
    }
    public record Comparison(String embeddingModelId, Result lexical, Result hybrid) {}
}
