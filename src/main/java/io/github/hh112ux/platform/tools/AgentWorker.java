package io.github.hh112ux.platform.tools;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import io.github.hh112ux.platform.access.SubjectAccessService;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.tools.AgentStore.Run;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
@ConditionalOnProperty(name = "platform.runtime.worker-enabled", havingValue = "true", matchIfMissing = true)
class AgentWorker {
    private final TransactionTemplate transactions;
    private final AgentStore store;
    private final AgentPlanner planner;
    private final ToolService tools;
    private final ToolProposalService proposals;
    private final SubjectAccessService subjects;
    private final ObjectMapper mapper;

    AgentWorker(TransactionTemplate transactions, AgentStore store, AgentPlanner planner, ToolService tools,
                ToolProposalService proposals, SubjectAccessService subjects, ObjectMapper mapper) {
        this.transactions = transactions;
        this.store = store;
        this.planner = planner;
        this.tools = tools;
        this.proposals = proposals;
        this.subjects = subjects;
        this.mapper = mapper;
    }

    @Scheduled(fixedDelayString = "${platform.agent.poll-ms:500}")
    void poll() {
        var claimed = new AtomicReference<AgentStore.Claim>();
        try {
            transactions.executeWithoutResult(tx -> store.claim().ifPresent(key -> {
                claimed.set(key);
                advance(store.load(key));
            }));
        } catch (RuntimeException failure) {
            // Dispatch and receipt rolled back together. Persist a bounded reason in a fresh transaction.
            if (claimed.get() == null) throw failure;
            transactions.executeWithoutResult(tx -> {
                Run run = store.load(claimed.get());
                if (AgentStore.active(run.status())) {
                    stop(run, failure instanceof ApiException ex ? ex.code() : "STEP_FAILED",
                            mapper.createObjectNode(), System.nanoTime());
                }
            });
        }
    }

    private void advance(Run run) {
        long start = System.nanoTime();
        var task = run.task();
        var author = run.author();
        var state = run.state();
        var detail = mapper.createObjectNode().put("costStatus", "UNKNOWN")
                .put("totalTokens", state.path("tokens").asInt())
                .put("totalSimulatedMicrounits", state.path("simulatedMicrounits").asInt());
        if (expired(run)) {
            stop(run, "TIME_LIMIT", detail, start);
            return;
        }
        var catalog = store.catalog(author);
        if (author.expired() || !allowed(run, author.subject(), author.issuedAt())) {
            stop(run, "ACCESS_REVOKED", detail, start);
            return;
        }
        var available = catalog.stream().map(AgentStore.Grant::key).toList();
        // Prior observations must still be usable before they enter another decision or final output.
        if ((state.has("normalized") && !available.contains("agent-normalize"))
                || (state.has("checked") && !available.contains("agent-check"))) {
            stop(run, "ACCESS_REVOKED", detail, start);
            return;
        }
        if (run.status().equals("WAITING_APPROVAL")) {
            var grant = catalog.stream().filter(g -> g.key().equals("agent-review")
                    && g.reviewer().equals(run.reviewer())).findFirst();
            if (grant.isEmpty() || !allowed(run, run.reviewer(), null)) {
                stop(run, "ACCESS_REVOKED", detail, start);
                return;
            }
            resume(run, detail, start);
            return;
        }

        String text = state.path("text").asString();
        detail.set("availableTools", mapper.valueToTree(available));
        var choice = planner.choose(task.goal(), text, state.has("checked"), available);
        int steps = state.path("steps").asInt();
        detail.put("intent", choice.intent()).put("rationale", choice.rationale())
                .put("tool", choice.tool()).put("inputSummary", summary(text));
        if ("DONE".equals(choice.tool())) {
            complete(run, detail, start);
            return;
        }
        int tokens = 8 + task.goal().codePointCount(0, task.goal().length()) + text.codePointCount(0, text.length());
        int total = state.path("tokens").asInt() + tokens;
        detail.put("step", steps + 1).put("version", 1).put("requiredTokens", tokens)
                .put("requiredSimulatedMicrounits", 2 * tokens);
        var grant = catalog.stream().filter(g -> g.key().equals(choice.tool())).findFirst();
        String reason = steps >= task.maxSteps() ? "STEP_LIMIT"
                : total > task.maxTokens() ? "TOKEN_LIMIT"
                : 2 * total > task.maxSimulatedMicrounits() ? "COST_LIMIT"
                : grant.isEmpty() ? "TOOL_DENIED" : null;
        if (reason != null) {
            stop(run, reason, detail, start);
            return;
        }
        var selected = grant.orElseThrow();
        if (selected.reviewer() != null && !allowed(run, selected.reviewer(), null)) {
            stop(run, "ACCESS_REVOKED", detail, start);
            return;
        }
        var tool = tools.get(author, choice.tool(), 1);
        var input = mapper.createObjectNode().put("text", text);
        if (expired(run) || author.expired() || !allowed(run, author.subject(), author.issuedAt())) {
            stop(run, expired(run) ? "TIME_LIMIT" : "ACCESS_REVOKED", detail, start);
            return;
        }
        state.put("steps", steps + 1).put("tokens", total).put("simulatedMicrounits", total * 2);
        detail.put("tokens", tokens).put("totalTokens", total).put("totalSimulatedMicrounits", total * 2);
        if (tool.effect() == ToolEffect.PROPOSAL) {
            var proposal = proposals.proposeDraft(author, run.id(),
                    new ToolProposalRequest(selected.target(), input, task.approvalSeconds()));
            state.put("proposalId", proposal.proposalId().toString());
            detail.put("proposalId", proposal.proposalId().toString()).put("requestHash", proposal.requestHash())
                    .put("reviewer", selected.reviewer()).put("outputSummary", "WAITING_APPROVAL");
            if (expired(run)) stop(run, "TIME_LIMIT", detail, start);
            else store.save(run, "WAITING_APPROVAL", state, selected.reviewer(), elapsed(detail, start));
            return;
        }
        var receipt = tools.readForAgent(author, tool, run.id() + "-" + (steps + 1), new ToolInvocationRequest(input));
        detail.put("invocationId", receipt.invocationId().toString());
        if (!"SUCCEEDED".equals(receipt.status()) || !receipt.output().path("text").isString()) {
            stop(run, "TOOL_FAILED", detail, start);
            return;
        }
        String observation = receipt.output().path("text").asString();
        detail.put("outputSummary", summary(observation));
        if ("agent-check".equals(tool.toolKey()) && !text.equals(observation)) {
            stop(run, "CHECK_FAILED", detail, start);
            return;
        }
        state.put("text", observation).put("agent-check".equals(tool.toolKey()) ? "checked" : "normalized", true);
        if (expired(run)) stop(run, "TIME_LIMIT", detail, start);
        else store.save(run, "RUNNING", state, null, elapsed(detail, start));
    }

    private void resume(Run run, ObjectNode detail, long start) {
        var proposal = proposals.get(run.author(), UUID.fromString(run.state().path("proposalId").asString()));
        detail.put("proposalId", proposal.proposalId().toString()).put("decision", proposal.status())
                .put("requestHash", proposal.requestHash())
                .put("reviewer", run.reviewer()).put("intent", "复核审批回执");
        if (proposal.decidedAt() != null) {
            detail.put("decidedAt", proposal.decidedAt().toString()).put("decidedBy", proposal.decidedBy());
        }
        // W02 projects the earliest expiry. The task deadline can pass during the receipt query.
        if (expired(run) || ("EXPIRED".equals(proposal.status()) && proposal.expiresAt().equals(run.deadline()))) {
            stop(run, "TIME_LIMIT", detail, start);
            return;
        }
        switch (proposal.status()) {
            case "PENDING" -> store.defer(run);
            case "APPROVED" -> {
                if (!run.reviewer().equals(proposal.decidedBy())
                        || !allowed(run, proposal.decidedBy(), proposal.decidedAt())) {
                    stop(run, "ACCESS_REVOKED", detail, start);
                } else {
                    complete(run, detail.put("rationale", "具名审批已通过，仅返回已核准的本地草稿"), start);
                }
            }
            default -> stop(run, "PROPOSAL_" + proposal.status(), detail, start);
        }
    }

    private boolean allowed(Run run, String subject, Instant issued) {
        return subjects.evaluate(run.author().tenantId(), run.author().applicationId(), subject, issued)
                == SubjectAccessService.Decision.ALLOWED;
    }

    private boolean expired(Run run) {
        return !Instant.now().isBefore(run.deadline());
    }

    private void complete(Run run, ObjectNode detail, long start) {
        if (expired(run)) {
            stop(run, "TIME_LIMIT", detail, start);
            return;
        }
        String output = run.state().path("text").asString();
        store.save(run, "SUCCEEDED", run.state().put("output", output), null,
                elapsed(detail.put("outputSummary", summary(output)), start));
    }

    private void stop(Run run, String reason, ObjectNode detail, long start) {
        store.save(run, "STOPPED", run.state().put("reason", reason), null,
                elapsed(detail.put("reason", reason), start));
    }

    private static ObjectNode elapsed(ObjectNode detail, long start) {
        return detail.put("elapsedMicros", (System.nanoTime() - start) / 1000);
    }

    private static String summary(String text) {
        return text.codePointCount(0, text.length()) + " characters, sha256=" + CapabilityRepository.sha256(text);
    }
}
