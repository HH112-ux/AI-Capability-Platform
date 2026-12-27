package io.github.hh112ux.platform.entrypoint;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.runtime.RunEvent;
import io.github.hh112ux.platform.runtime.RunMode;
import io.github.hh112ux.platform.runtime.RunService;
import io.github.hh112ux.platform.runtime.RunSnapshot;
import io.github.hh112ux.platform.runtime.RunStatus;
import io.github.hh112ux.platform.runtime.RuntimeProperties;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class RunControllerSseTest {

    @Test
    void idleStreamSendsGenericKeepaliveComment() throws Exception {
        UUID runId = UUID.randomUUID();
        var snapshot = new RunSnapshot(runId, "tenant", "app", "subject", "trace", null,
                RunMode.ASYNC, RunStatus.RUNNING, null, null, null, 0, null, null, null,
                Map.of(), Map.of(), null, null, null, null, 0, 0L, null, null, 0L, "USD", null, null, null);
        var service = new RunService(null, null, null, null, null, null) {
            @Override
            public List<RunEvent> events(Caller caller, UUID id, long lastEventId) {
                return List.of();
            }

            @Override
            public RunSnapshot get(Caller caller, UUID id) {
                return snapshot;
            }
        };
        var resolver = new CallerResolver(null, null, null) {
            @Override
            public boolean stillAllowed(Caller caller) {
                return true;
            }
        };
        var properties = new RuntimeProperties(Duration.ofMinutes(1), Duration.ofSeconds(30), Duration.ofSeconds(1),
                Duration.ofDays(7), Duration.ofDays(30), Duration.ofSeconds(3), 48000, 8, Duration.ofSeconds(8), Duration.ofMillis(40));
        var controller = new RunController(service, resolver, properties, null);
        var sent = new CopyOnWriteArrayList<String>();
        var connected = new AtomicBoolean(true);
        var emitter = new SseEmitter() {
            @Override
            public void send(SseEventBuilder builder) {
                builder.build().forEach(item -> sent.add(String.valueOf(item.getData())));
            }

            @Override
            public void complete() {
                connected.set(false);
            }
        };
        Caller caller = new Caller("tenant", "app", "subject", Set.of());
        var thread = Thread.startVirtualThread(() -> controller.streamEvents(
                caller, runId, 0, List.of(), emitter, connected, false, () -> {}));
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
            while (System.nanoTime() < deadline && sent.stream().noneMatch(s -> s.contains("keepalive"))) {
                Thread.sleep(20);
            }
            assertTrue(sent.stream().anyMatch(s -> s.contains("keepalive")), sent.toString());
        } finally {
            connected.set(false);
            thread.interrupt();
            thread.join(1000);
        }
    }
}
