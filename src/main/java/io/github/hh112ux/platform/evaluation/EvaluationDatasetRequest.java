package io.github.hh112ux.platform.evaluation;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

public record EvaluationDatasetRequest(@NotBlank @Size(max = 128) String datasetKey,
                                       @Size(max = 2_000) String description,
                                       @NotEmpty @Size(max = 500) List<@Valid EvaluationCaseRequest> cases) {
    public EvaluationDatasetRequest {
        description = description == null ? "" : description;
        cases = List.copyOf(cases == null ? List.of() : cases);
    }
}
