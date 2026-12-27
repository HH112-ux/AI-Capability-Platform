package io.github.hh112ux.platform.inference;

import io.github.hh112ux.platform.inference.K03Replay.Scenario;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class K03RoutingTest {
    @Test
    void replay() throws Exception {
        var replay = new K03Replay();
        var traces = replay.runAll(List.of(Scenario.values()));
        for (var t : traces) {
            var scenario = t.scenario();
            assertEquals(t.attempts(), t.hits(), scenario.name());
            assertTrue(t.elapsedMicros() >= 0);
            assertEquals(switch (scenario) {
                case PRIMARY_DISABLED -> List.of("@beta");
                case NOT_GRANTED, BACKUP_DISABLED -> List.of("@alpha");
                default -> List.of("@alpha", "@beta");
            }, t.eligible());
            assertEquals(switch (scenario) {
                case PRIMARY, UNPRICED, INTERRUPTED -> List.of("@alpha");
                case REVERSED -> List.of("@beta");
                case FALLBACK -> List.of("@alpha", "@beta");
                default -> List.of();
            }, t.hits());
            assertEquals(switch (scenario) {
                case INTERRUPTED -> List.of("STREAM_INTERRUPTED");
                case PRIMARY_DISABLED, BACKUP_DISABLED -> List.of("MODEL_DISABLED");
                case DIFFERENT_PROVIDER, NOT_GRANTED -> List.of("RESOURCE_FORBIDDEN");
                case BUDGET -> List.of("BUDGET_EXCEEDED");
                case FALLBACK -> List.of("MODEL_HTTP_503");
                default -> List.of();
            }, t.failures());
            assertEquals(scenario == Scenario.FALLBACK, t.degraded());
            assertEquals(switch (scenario) {
                case PRIMARY, UNPRICED -> "@alpha";
                case REVERSED, FALLBACK -> "@beta";
                default -> null;
            }, t.selected());
            assertEquals(t.selected() != null ? 2 : scenario == Scenario.INTERRUPTED ? 1 : 0, t.chunks());
            switch (scenario) {
                case PRIMARY -> assertEquals(12L, t.estimatedMicrounits());
                case REVERSED -> assertEquals(22L, t.estimatedMicrounits());
                default -> assertNull(t.estimatedMicrounits());
            }
        }
        replay.write(traces, Path.of("target/k03-routing.json"), "junit");
    }
}
