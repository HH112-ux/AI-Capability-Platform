package io.github.hh112ux.platform.tools;

import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class ToolProposalService {

    private final ToolRepository tools;
    private final ToolProposalRepository proposals;
    private final JsonSchemaService schemas;
    private final ObjectMapper mapper;

    public ToolProposalService(ToolRepository tools, ToolProposalRepository proposals,
                               JsonSchemaService schemas, ObjectMapper mapper) {
        this.tools = tools;
        this.proposals = proposals;
        this.schemas = schemas;
        this.mapper = mapper;
    }

    @Transactional
    public ToolProposalView create(Caller caller, String toolKey, int version, String key, ToolProposalRequest request) {
        caller.require("tools.propose");
        ToolView tool = tools.requireActive(caller, toolKey, version);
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
        payload.set("input", request.input());
        String hash = CapabilityRepository.sha256(CapabilityRepository.canonicalJson(payload));
        return proposals.create(caller, tool, key, hash, request);
    }

    @Transactional
    public ToolProposalView get(Caller caller, UUID id) {
        caller.require("tools.read");
        return proposals.require(caller, id, false);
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
        if (!proposal.requestHash().equals(request.requestHash())) {
            throw ApiException.conflict("PROPOSAL_HASH_MISMATCH", "The reviewed proposal digest does not match.");
        }
        if (proposal.status().equals(request.decision().name()) && caller.subject().equals(proposal.decidedBy())) {
            return proposal;
        }
        return switch (proposal.status()) {
            case "PENDING" -> proposals.decide(caller, proposal, request.decision());
            case "EXPIRED" -> throw ApiException.conflict("PROPOSAL_EXPIRED", "The proposal has expired.");
            case "DISABLED" -> throw ApiException.conflict("TOOL_DISABLED", "The proposed tool has been disabled.");
            default -> throw ApiException.conflict("PROPOSAL_ALREADY_DECIDED", "A decision has already been recorded.");
        };
    }
}
