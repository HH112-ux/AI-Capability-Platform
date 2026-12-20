package io.github.hh112ux.platform.tools;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class ToolProposalRepository {

    private final JdbcClient jdbc;
    private final TenantScope tenantScope;
    private final ObjectMapper mapper;

    ToolProposalRepository(JdbcClient jdbc, TenantScope tenantScope, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.tenantScope = tenantScope;
        this.mapper = mapper;
    }

    ToolProposalView create(Caller caller, ToolView tool, String key, String hash, ToolProposalRequest request) {
        tenantScope.activate(caller);
        var inserted = jdbc.sql("""
                insert into platform_tool_proposals
                    (tenant_id, application_id, tool_id, requested_by, idempotency_key,
                     request_hash, target, input_json, expires_at)
                values (:tenant, :app, :tool, :actor, :key, :hash, :target, cast(:input as jsonb),
                        statement_timestamp() + make_interval(secs => :ttl))
                on conflict (tenant_id, application_id, tool_id, requested_by, idempotency_key)
                do nothing returning proposal_id
                """)
                .param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("tool", tool.toolId()).param("actor", caller.subject()).param("key", key)
                .param("hash", hash).param("target", request.target()).param("input", request.input().toString())
                .param("ttl", request.ttlSeconds()).query(UUID.class).optional();
        UUID id = inserted.orElseGet(() -> jdbc.sql("""
                select proposal_id from platform_tool_proposals
                where tenant_id = :tenant and application_id = :app and tool_id = :tool
                  and requested_by = :actor and idempotency_key = :key
                """)
                .param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("tool", tool.toolId()).param("actor", caller.subject()).param("key", key)
                .query(UUID.class).single());
        var proposal = require(caller, id, false);
        if (!proposal.requestHash().equals(hash)) {
            throw ApiException.conflict("IDEMPOTENCY_CONFLICT", "The key already identifies a different proposal.");
        }
        if (inserted.isPresent()) {
            audit(caller, proposal, "TOOL_PROPOSAL_CREATED");
        }
        return proposal;
    }

    List<PendingToolProposal> pending(Caller caller, int limit) {
        tenantScope.activate(caller);
        return jdbc.sql("""
                select p.proposal_id, t.tool_key, t.version, p.requested_by, p.target, p.created_at, p.expires_at
                from platform_tool_proposals p join platform_tools t using (tenant_id, application_id, tool_id)
                where p.tenant_id = :tenant and p.application_id = :app and p.decision is null
                  and p.expires_at > statement_timestamp() and t.status = 'ACTIVE' and t.effect = 'PROPOSAL'
                order by p.expires_at, p.proposal_id limit :limit
                """)
                .param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("limit", Math.clamp(limit, 1, 100))
                .query((row, index) -> new PendingToolProposal(row.getObject("proposal_id", UUID.class),
                        row.getString("tool_key"), row.getInt("version"), row.getString("requested_by"),
                        row.getString("target"), row.getObject("created_at", OffsetDateTime.class).toInstant(),
                        row.getObject("expires_at", OffsetDateTime.class).toInstant())).list();
    }

    ToolProposalView require(Caller caller, UUID id, boolean lock) {
        tenantScope.activate(caller);
        // Lock both rows while deciding so a concurrent disable cannot race approval.
        return jdbc.sql("""
                select p.proposal_id, t.tool_key, t.version, p.requested_by, p.target, p.input_json::text,
                       p.request_hash, p.created_at, p.expires_at, p.decided_by, p.decided_at,
                       case when p.decision is not null then p.decision
                            when p.expires_at <= clock_timestamp() then 'EXPIRED'
                            when t.status <> 'ACTIVE' then 'DISABLED'
                            else 'PENDING' end as status
                from platform_tool_proposals p join platform_tools t using (tenant_id, application_id, tool_id)
                where p.tenant_id = :tenant and p.application_id = :app and p.proposal_id = :id
                  and t.effect = 'PROPOSAL' and (p.requested_by = :actor or :review)
                """ + (lock ? " for update of p for share of t" : ""))
                .param("tenant", caller.tenantId()).param("app", caller.applicationId()).param("id", id)
                .param("actor", caller.subject()).param("review", caller.can("tools.review"))
                .query((row, index) -> {
                    var decidedAt = row.getObject("decided_at", OffsetDateTime.class);
                    return new ToolProposalView(row.getObject("proposal_id", UUID.class), row.getString("tool_key"),
                            row.getInt("version"), row.getString("requested_by"), row.getString("target"),
                            mapper.readTree(row.getString("input_json")), row.getString("request_hash"),
                            row.getString("status"), row.getObject("created_at", OffsetDateTime.class).toInstant(),
                            row.getObject("expires_at", OffsetDateTime.class).toInstant(), row.getString("decided_by"),
                            decidedAt == null ? null : decidedAt.toInstant());
                }).optional().orElseThrow(() -> ApiException.notFound("PROPOSAL_NOT_FOUND", "The proposal does not exist."));
    }

    ToolProposalView decide(Caller caller, ToolProposalView proposal, ToolDecisionRequest.Decision decision) {
        int changed = jdbc.sql("""
                update platform_tool_proposals
                   set decision = :decision, decided_by = :actor, decided_at = statement_timestamp()
                 where proposal_id = :id and tenant_id = :tenant and application_id = :app
                   and decision is null and expires_at > statement_timestamp() and request_hash = :hash
                """)
                .param("decision", decision.name()).param("actor", caller.subject()).param("id", proposal.proposalId())
                .param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("hash", proposal.requestHash()).update();
        if (changed != 1) {
            throw ApiException.conflict("PROPOSAL_EXPIRED", "The proposal expired before the decision was recorded.");
        }
        audit(caller, proposal, "TOOL_PROPOSAL_" + decision.name());
        return require(caller, proposal.proposalId(), false);
    }

    private void audit(Caller caller, ToolProposalView proposal, String action) {
        jdbc.sql("""
                insert into platform_audit_events
                    (tenant_id, application_id, actor, action, resource_type, resource_id, detail)
                values (:tenant, :app, :actor, :action, 'TOOL_PROPOSAL', :id,
                        jsonb_build_object('toolKey', :tool, 'version', :version, 'requestHash', :hash))
                """)
                .param("tenant", caller.tenantId()).param("app", caller.applicationId()).param("actor", caller.subject())
                .param("action", action).param("id", proposal.proposalId().toString()).param("tool", proposal.toolKey())
                .param("version", proposal.toolVersion()).param("hash", proposal.requestHash()).update();
    }
}
