package io.github.hh112ux.platform.knowledge;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record KnowledgeSpaceRequest(@NotBlank @Size(max = 128) String spaceKey,
                                    @Size(max = 2000) String description) {
    public KnowledgeSpaceRequest {
        description = description == null ? "" : description;
    }
}
