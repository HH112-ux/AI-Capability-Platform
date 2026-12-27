package io.github.hh112ux.platform.knowledge.answers;

import io.github.hh112ux.platform.access.Caller;

public interface KnowledgeAnswerPort {
    KnowledgeAnswer answer(Caller caller, String spaceKey, KnowledgeAnswerRequest request);

    void requireVisible(Caller caller, String spaceKey, KnowledgeAnswer answer);
}
