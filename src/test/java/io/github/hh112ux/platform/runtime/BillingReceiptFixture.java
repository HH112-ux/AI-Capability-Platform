package io.github.hh112ux.platform.runtime;

import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.PlatformApplication;
import io.github.hh112ux.platform.access.BillingService;
import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.kernel.CapabilityExecutor.Dispatch;
import org.springframework.boot.SpringApplication;
import tools.jackson.databind.ObjectMapper;

/** Test-only worker for check-p04.py. No HTTP test hooks or model connections. */
public final class BillingReceiptFixture {
    private static final String WORKER = "p04-offline";
    private static final String DATABASE = "jdbc:postgresql://127.0.0.1:15494/ai_platform";

    public static void main(String[] args) {
        if (args.length != 2 || !DATABASE.equals(System.getenv("SPRING_DATASOURCE_URL"))
                || !DATABASE.equals(System.getenv("SPRING_FLYWAY_URL"))) {
            throw new IllegalArgumentException("Requires the isolated P04 fixture.");
        }
        try (var context = SpringApplication.run(PlatformApplication.class,
                "--spring.config.location=classpath:/application.yml", "--server.address=127.0.0.1",
                "--server.port=0", "--platform.runtime.worker-enabled=false", "--platform.model.mode=stub",
                "--platform.security.mode=development", "--platform.knowledge.embedding.mode=disabled")) {
            var runs = context.getBean(RunRepository.class);
            var billing = context.getBean(BillingService.class);
            var mapper = context.getBean(ObjectMapper.class);
            for (String id : args) {
                var run = runs.claim(WORKER).orElseThrow();
                if (!run.runId().equals(UUID.fromString(id))) throw new AssertionError("Unexpected Run");
                int attempt = runs.beginAttempt(run, WORKER, "generate");
                runs.markAttemptSubmitted(run, WORKER, "generate", attempt,
                        new Dispatch("local-deterministic", 1, "stub", "fixture-model"));
                boolean late = id.equals(args[1]);
                if (late) {
                    runs.fail(run, WORKER, "SYNTHETIC_TIMEOUT", "Synthetic failure");
                    var caller = new Caller(run.tenantId(), run.applicationId(), "fixture-reader",
                            Set.of("platform.applications.read", "platform.billing.read"));
                    var pending = billing.run(caller, run.applicationId(), run.runId());
                    if (!pending.state().equals("RECONCILING") || pending.estimatedMicrounits() != null
                            || pending.entries().size() != 2 || !pending.costStatus().equals("UNKNOWN")) {
                        throw new AssertionError("Missing reconciliation hold");
                    }
                }
                var receipt = new RunRepository.Usage("local-deterministic", 7, 2, late ? 125 : 40,
                        false, run.currency(), "local-deterministic", true, "hidden-receipt", 1, 0,
                        false, false, java.util.List.of());
                runs.recordReceipt(run, "generate", attempt, receipt);
                if (!late && !runs.complete(run, WORKER, mapper.createObjectNode().put("text", "hidden-output"),
                        mapper.createObjectNode(), "COMPLETED", receipt)) throw new AssertionError("Not completed");
                runs.recordReceipt(run, "generate", attempt, receipt);
            }
        }
    }
}
