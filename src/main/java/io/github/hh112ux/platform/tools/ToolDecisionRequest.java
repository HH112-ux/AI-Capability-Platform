package io.github.hh112ux.platform.tools;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record ToolDecisionRequest(@NotNull Decision decision,
                                  @NotNull @Pattern(regexp = "[0-9a-f]{64}") String requestHash) {
    public enum Decision { APPROVED, REJECTED }

    @JsonAnySetter
    public void rejectExtraField(String name, Object value) {
        throw new IllegalArgumentException("A decision cannot supply or change proposal fields.");
    }
}
