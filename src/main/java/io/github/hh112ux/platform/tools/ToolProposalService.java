package io.github.hh112ux.platform.tools;

import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class ToolProposalService {

    private final WorkflowToolAccess grants;
    private final ToolRepository tools;
    private final ToolProposalRepository proposals;
    private final JsonSchemaService schemas;
    private final ObjectMapper mapper;
    private final ApplicationEventPublisher events;

    public ToolProposalService(ToolRepository tools, ToolProposalRepository proposals,
                               JsonSchemaService schemas, ObjectMapper mapper, ApplicationEventPublisher events,
                               WorkflowToolAccess grants) {
        this.grants = grants;
        this.events = events;
        this.tools = tools;
        this.proposals = proposals;
        this.schemas = schemas;
        this.mapper = mapper;
    }

    @Transactional
    public ToolProposalView create(Caller caller, String toolKey, int version, String key, ToolProposalRequest request) {
        return create(caller, toolKey, version, key, request, null, null, null);
    }

    @Transactional
    public ToolProposalView createForStep(Caller caller, String toolKey, int version, ToolProposalRequest request,
                                          UUID runId, String stepKey) {
        // The unique run/step constraint and workflow transition share the caller's transaction.
        return create(caller, toolKey, version, UUID.randomUUID().toString(), request, runId, stepKey, null);
    }

    ToolProposalView proposeDraft(Caller caller, UUID agentId, ToolProposalRequest request) {
        return create(caller, "agent-review", 1, agentId.toString(), request, null, null, agentId);
    }

    private ToolProposalView create(Caller caller, String toolKey, int version, String key, ToolProposalRequest request,
                                    UUID runId, String stepKey, UUID agentId) {
        caller.require("tools.propose");
        ToolView tool = tools.requireActive(caller, toolKey, version);
        if (runId == null && agentId == null) grants.requireStandalone(caller, tool.toolId());
        if (tool.effect() != ToolEffect.PROPOSAL) {
            throw ApiException.forbidden("Only PROPOSAL tools accept proposals.");
        }
        var validation = schemas.validate(tool.inputSchema().toString(), request.input());
        if (!validation.valid()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_TOOL_INPUT",
                    String.join(" ", validation.errors()));
        }
        var payload = mapper.createObjectNode()
                .put("toolId", tool.toolId().toString()).put("version", version)
                .put("tenant", caller.tenantId()).put("application", caller.applicationId())
                .put("subject", caller.subject()).put("target", request.target())
                .put("idempotencyKey", key)
                .put("ttlSeconds", request.ttlSeconds());
        if (runId != null) {
            payload.put("workflowRunId", runId.toString()).put("workflowStepKey", stepKey);
        }
        if (agentId != null) payload.put("agentRunId", agentId.toString());
        payload.set("input", request.input());
        String hash = CapabilityRepository.sha256(CapabilityRepository.canonicalJson(payload));
        return proposals.create(caller, tool, key, hash, request, runId, stepKey, agentId);
    }

    @Transactional
    public ToolProposalView get(Caller caller, UUID id) {
        caller.require("tools.read");
        var proposal = proposals.require(caller, id, false);
        if (!caller.subject().equals(proposal.requestedBy())) {
            grants.requireReviewer(caller, proposal, caller.subject(), caller.issuedAt());
        }
        return proposal;
    }

    @Transactional
    public List<PendingToolProposal> pending(Caller caller, int limit) {
        caller.require("tools.read");
        caller.require("tools.review");
        return proposals.pending(caller, limit);
    }

    @Transactional
    public ToolProposalView decide(Caller caller, UUID id, ToolDecisionRequest request) {
        caller.require("tools.read");
        caller.require("tools.review");
        var proposal = proposals.require(caller, id, true);
        if ("PENDING".equals(proposal.status()) || proposal.decidedAt() != null) {
            grants.requireReviewer(caller, proposal, caller.subject(), caller.issuedAt());
        }
        if (!proposal.requestHash().equals(request.requestHash())) {
            throw ApiException.conflict("PROPOSAL_HASH_MISMATCH", "The reviewed proposal digest does not match.");
        }
        if (proposal.status().equals(request.decision().name()) && caller.subject().equals(proposal.decidedBy())) {
            return proposal;
        }
        return switch (proposal.status()) {
            case "PENDING" -> {
                var receipt = proposals.decide(caller, proposal, request.decision());
                if (receipt.workflowRunId() != null) {
                    events.publishEvent(new ToolProposalDecided(caller, receipt));
                }
                yield receipt;
            }
            case "CANCELLED" -> throw ApiException.conflict("WORKFLOW_CLOSED", "The workflow no longer accepts decisions.");
            case "EXPIRED" -> throw ApiException.conflict("PROPOSAL_EXPIRED", "The proposal has expired.");
            case "DISABLED" -> throw ApiException.conflict("TOOL_DISABLED", "The proposed tool has been disabled.");
            default -> throw ApiException.conflict("PROPOSAL_ALREADY_DECIDED", "A decision has already been recorded.");
        };
    }
}
