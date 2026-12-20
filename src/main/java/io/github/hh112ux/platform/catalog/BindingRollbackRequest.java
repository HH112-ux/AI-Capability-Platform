package io.github.hh112ux.platform.catalog;

import jakarta.validation.constraints.Min;

public record BindingRollbackRequest(@Min(1) long targetBindingRevision,
                                     @Min(1) long expectedCurrentRevision) {
}
