package io.github.hh112ux.platform.kernel;

/** A decoded text fragment for one 1-based candidate index in a structured streaming response. */
public record StructuredDelta(int candidateIndex, String textDelta) {
    public StructuredDelta {
        if (candidateIndex < 1 || candidateIndex > 3) {
            throw new IllegalArgumentException("candidateIndex must be between 1 and 3");
        }
        textDelta = textDelta == null ? "" : textDelta;
    }
}
