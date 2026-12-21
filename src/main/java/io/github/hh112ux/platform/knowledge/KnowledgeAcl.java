package io.github.hh112ux.platform.knowledge;

import java.util.Set;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record KnowledgeAcl(@NotNull Boolean applicationWide,
                           @NotNull @Size(max = 500) Set<@NotBlank @Size(max = 256) String> readers) {}
