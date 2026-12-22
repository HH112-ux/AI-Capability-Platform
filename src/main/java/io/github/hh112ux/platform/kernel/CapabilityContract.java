package io.github.hh112ux.platform.kernel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.runtime.RunMode;
import org.springframework.core.io.ClassPathResource;

public record CapabilityContract(String kind, String id, String name, String inputSchema, String outputSchema,
                                 Plan plan, List<String> outcomes, Set<String> scopes, List<String> errors) {
    public enum Meter {
        CHAT, STRUCTURED, NONE;

        public String model(ApplicationCapability binding) {
            return switch (this) {
                case CHAT -> binding.textModel();
                case STRUCTURED -> binding.extractionModel();
                case NONE -> "";
            };
        }
    }

    /** One durable step. v1 configuration is closed and immutable for each executor version. */
    public record Plan(int contractVersion, String executor, int executorVersion, String step,
                       List<String> resources, Meter meter, List<RunMode> modes,
                       int maximumAttempts, String effects, String outputValidation) {
        public static Plan single(String executor, String step, List<String> resources, Meter meter) {
            return new Plan(1, executor, 1, step, List.copyOf(resources), meter,
                    List.of(RunMode.SYNC, RunMode.ASYNC), 1, "none", "schema-2020-12");
        }
    }

    public static CapabilityContract v1(String kind, String id, String name, Plan plan,
                                         List<String> outcomes, Set<String> scopes, List<String> errors) {
        return new CapabilityContract(kind, id, name, schema(id, "input"), schema(id, "output"),
                plan, List.copyOf(outcomes), Set.copyOf(scopes), List.copyOf(errors));
    }

    public void authorize(Caller caller) {
        scopes.forEach(caller::require);
    }

    private static String schema(String id, String side) {
        try {
            return new ClassPathResource("contracts/" + id + "-" + side + ".json")
                    .getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException missing) {
            throw new IllegalStateException("Missing schema for " + id, missing);
        }
    }
}
