package io.github.hh112ux.platform.inference;

import io.github.hh112ux.platform.kernel.CapabilityExecutor.Dispatch;
import io.github.hh112ux.platform.kernel.StructuredDelta;

import java.time.Instant;
import java.util.function.Consumer;

import io.github.hh112ux.platform.kernel.UsageReceipt;

/** Only platform values cross this boundary. The gateway owns all dispatch decisions. */
public interface PlatformModel {
    enum Task { GENERATE, EXTRACT }

    record Request(String tenant, String application, String resource, Task task, String system,
                   String input, String schema, int maximumTokens, long budget, Instant deadline) {
        public Request {
            if (task == null || (task == Task.EXTRACT) != (schema != null) || maximumTokens < 1 || budget < 0) {
                throw new IllegalArgumentException("Invalid model task constraints");
            }
        }
    }

    interface Result extends UsageReceipt {
        String text();
    }

    /** A null delta sink requests a complete response. Guard runs before each actual attempt. */
    Result invoke(Request request, Consumer<Dispatch> guard, Runnable checkpoint, Consumer<String> delta);

    /** Stream schema-guided output as decoded candidate deltas. A null sink requests a complete response. */
    default Result invokeStructured(Request request, Consumer<Dispatch> guard, Runnable checkpoint,
                                    Consumer<StructuredDelta> delta) {
        if (delta == null) return invoke(request, guard, checkpoint, null);
        throw new UnsupportedOperationException("Structured streaming is not supported.");
    }
}
