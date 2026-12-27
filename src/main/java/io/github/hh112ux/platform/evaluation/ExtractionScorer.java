package io.github.hh112ux.platform.evaluation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import io.github.hh112ux.platform.kernel.CapabilityExecutor.Result;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
final class ExtractionScorer implements TaskScorer {
    @Override public String executor() { return "structured-extraction"; }

    @Override public void validateSample(EvaluationRepository.EvaluationCase sample) {
        TaskScorer.super.validateSample(sample);
        var names = new java.util.HashSet<String>();
        for (var field : sample.input().path("fields")) names.add(field.path("name").asString(""));
        if (!names.containsAll(sample.expectedOutput().path("fields").propertyNames())) throw TaskScorer.invalid();
    }

    @Override public Quality evaluate(EvaluationRepository.EvaluationCase sample, Result result) {
        var evidence = new HashMap<String, JsonNode>();
        for (var item : result.validation().path("fieldEvidence")) {
            evidence.put(item.path("field").asString(), item);
        }
        var source = sample.input().path("text").asString();
        int total = 0, correct = 0, absent = 0, missed = 0, unexpected = 0, wrong = 0, found = 0, supported = 0;
        for (var field : sample.input().path("fields")) {
            total++;
            var name = field.path("name").asString();
            var expected = sample.expectedOutput().path("fields").path(name);
            var actual = result.output().path("fields").path(name);
            boolean empty = expected.isMissingNode() || expected.isNull();
            if (empty) absent++;
            if (actual.isMissingNode() || actual.isNull()) {
                if (empty) correct++;
                else missed++;
                continue;
            }
            if (empty) unexpected++;
            else if (actual.equals(expected) || actual.isNumber() && expected.isNumber()
                    && actual.decimalValue().compareTo(expected.decimalValue()) == 0) correct++;
            else wrong++;
            found++;
            var item = evidence.get(name);
            if (item == null || !"FOUND".equals(item.path("status").asString(""))) continue;
            int start = item.path("startOffset").asInt(-1), end = item.path("endOffset").asInt(-1);
            if (start >= 0 && start < end && end <= source.length()
                    && source.substring(start, end).equals(item.path("text").asString(""))) supported++;
        }
        var failures = new ArrayList<String>();
        if (missed > 0) failures.add("FIELD_MISSING");
        if (unexpected > 0) failures.add("FIELD_UNEXPECTED");
        if (wrong > 0) failures.add("FIELD_VALUE");
        if (supported < found) failures.add("FIELD_EVIDENCE");
        return new Quality(Map.of("fields", total, "correct", correct, "expectedAbsent", absent,
                "missed", missed, "unexpected", unexpected, "wrong", wrong,
                "returned", found, "supported", supported), failures);
    }
}
