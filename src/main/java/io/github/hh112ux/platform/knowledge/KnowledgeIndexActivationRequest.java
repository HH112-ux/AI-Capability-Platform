package io.github.hh112ux.platform.knowledge;

import jakarta.validation.constraints.Min;

public record KnowledgeIndexActivationRequest(@Min(1) long expectedCurrentRevision) {
}
