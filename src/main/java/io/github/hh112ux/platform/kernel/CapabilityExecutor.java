package io.github.hh112ux.platform.kernel;

import java.time.Instant;
import java.util.function.Consumer;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import tools.jackson.databind.JsonNode;

public interface CapabilityExecutor {
    CapabilityContract contract();

    default boolean supportsLegacy() { return false; }

    /** Resource recorded when preparing a metered attempt. */
    default String resourceId(ApplicationCapability binding) { return ""; }

    default String prepareMessage() { return "Preparing published input"; }

    default String dispatchMessage() { return "Executing published step"; }

    default void validateSize(JsonNode input, int maximumCharacters) {}

    default void validateInput(JsonNode input, int maximumCharacters) {}

    /** Whether schema-guided model calls stream decoded candidate deltas through {@link Context#structuredDelta()}. */
    default boolean supportsStructuredStreaming() { return false; }

    default void authorizeRead(Caller caller, JsonNode input, JsonNode output) {
        contract().authorize(caller);
    }

    record Dispatch(String resource, int number, String provider, String modelVersion) {
        public Dispatch(String resource, int number) { this(resource, number, null, null); }
        public boolean first() { return number == 1; }
    }

    record Context(Caller caller, CapabilityRelease release, ApplicationCapability binding,
                   JsonNode input, Instant deadline, long budget, Runnable checkpoint, Consumer<String> delta,
                   Consumer<StructuredDelta> structuredDelta,
                   Consumer<Dispatch> beforeDispatch, Consumer<UsageReceipt> receipt) {
        public Context(Caller caller, CapabilityRelease release, ApplicationCapability binding, JsonNode input,
                       Instant deadline, long budget, Runnable checkpoint, Consumer<String> delta,
                       Consumer<Dispatch> beforeDispatch, Consumer<UsageReceipt> receipt) {
            this(caller, release, binding, input, deadline, budget, checkpoint, delta, null, beforeDispatch, receipt);
        }
    }

    record Result(JsonNode output, JsonNode validation, String outcome) {}

    Result execute(Context context);

    default boolean matches(String expectedOutcome, JsonNode expectedOutput, Result actual) {
        return expectedOutcome.equals(actual.outcome()) && expectedOutput.equals(actual.output());
    }
}
