package io.github.hh112ux.platform.access;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SubjectAccessRequest(@NotNull Boolean blocked,
                                   @Size(max = 500) String reason) {
}
