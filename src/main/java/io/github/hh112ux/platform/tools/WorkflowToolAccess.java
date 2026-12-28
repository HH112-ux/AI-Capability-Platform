package io.github.hh112ux.platform.tools;

import java.time.Instant;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.SubjectAccessService;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class WorkflowToolAccess {
    private final JdbcClient jdbc;
    private final TenantScope scope;
    private final SubjectAccessService subjects;

    public WorkflowToolAccess(JdbcClient jdbc, TenantScope scope, SubjectAccessService subjects) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.subjects = subjects;
    }

    // Once assigned to a workflow or agent, even revoked grants reserve the tool from direct invocation.
    @Transactional
    public void requireStandalone(Caller caller, UUID toolId) {
        scope.activate(caller);
        if (jdbc.sql("""
                select exists(select 1 from platform_workflow_tool_grants where tool_id = :id
                              union all select 1 from platform_agent_grants where tool_id = :id)
                """)
                .param("id", toolId).query(Boolean.class).single()) {
            throw ApiException.forbidden("This tool is reserved for workflow or agent steps.");
        }
    }

    @Transactional
    public void requireStep(Caller author, String workflow, String step, String capability, int version,
                            long revision, ToolView tool, String target) {
        scope.activate(author);
        if (jdbc.sql("""
                select 1 from platform_workflow_tool_grants g
                join application_capability_bindings b using (tenant_id, application_id, capability_id)
                where g.tenant_id = :tenant and g.application_id = :app and g.submitter = :actor
                  and g.tool_id = :tool and g.workflow_key = :workflow and g.step_key = :step and g.enabled
                  and g.target is not distinct from cast(:target as varchar)
                  and g.capability_id = :capability and g.capability_version = :version
                  and b.version = :version and b.binding_revision = :revision and b.status = 'ACTIVE'
                for share of g for update of b
                """).param("tenant", author.tenantId()).param("app", author.applicationId())
                .param("actor", author.subject()).param("tool", tool.toolId()).param("workflow", workflow)
                .param("step", step).param("target", target).param("capability", capability)
                .param("version", version).param("revision", revision).query(Integer.class).optional().isEmpty()) {
            throw denied();
        }
    }

    // Take the binding lock in the mode needed by pinned admission, avoiding a shared-lock upgrade.
    // Resolve the author and exact version from the durable proposal, never from review request fields.
    @Transactional
    public void requireReviewer(Caller caller, ToolProposalView proposal, String reviewer, Instant assertedAt) {
        if (proposal.agentRunId() != null) {
            scope.activate(caller);
            var issued = jdbc.sql("""
                    select a.issued_at from platform_agent_runs a
                    join platform_tool_proposals p using (tenant_id,application_id,agent_run_id)
                    join platform_agent_grants g using (tenant_id,application_id,tool_id)
                    join platform_tools t using (tenant_id,application_id,tool_id)
                    where p.proposal_id = :id and a.submitted_by = p.requested_by
                      and g.submitter = a.submitted_by and g.target = p.target and g.enabled
                      and a.reviewer = :reviewer and g.reviewer = a.reviewer and t.status = 'ACTIVE'
                    for no key update of a for share of g,t
                    """).param("id", proposal.proposalId()).param("reviewer", reviewer)
                    .query((row, index) -> row.getTimestamp(1).toInstant()).optional()
                    .orElseThrow(WorkflowToolAccess::denied);
            subjects.requireAvailable(caller.tenantId(), caller.applicationId(), proposal.requestedBy(), issued);
            subjects.requireAvailable(caller.tenantId(), caller.applicationId(), reviewer, assertedAt);
            return;
        }
        if (proposal.workflowRunId() == null) return;
        scope.activate(caller);
        var created = jdbc.sql("""
                select r.created_at from platform_tool_proposals p
                join platform_workflow_runs r using (tenant_id, application_id, workflow_run_id)
                join platform_workflows w on w.workflow_id = r.workflow_id
                join platform_workflow_steps s on s.workflow_id = w.workflow_id and s.step_key = p.workflow_step_key
                join platform_workflow_tool_grants g on g.tenant_id = p.tenant_id and g.application_id = p.application_id
                  and g.workflow_key = w.workflow_key and g.step_key = s.step_key and g.tool_id = p.tool_id
                  and g.submitter = r.submitted_by and g.target = p.target and g.capability_id = s.capability_id
                  and g.capability_version = s.capability_version
                join application_capability_bindings b on b.tenant_id = s.tenant_id and b.application_id = s.application_id
                  and b.capability_id = s.capability_id and b.version = s.capability_version
                  and b.binding_revision = s.binding_revision
                join platform_tools t on t.tool_id = p.tool_id
                where p.proposal_id = :id and p.tenant_id = :tenant and p.application_id = :app
                  and p.requested_by = r.submitted_by and g.reviewer = :reviewer and g.enabled
                  and w.status = 'ACTIVE' and b.status = 'ACTIVE' and t.status = 'ACTIVE'
                  and t.tool_key = s.approval->>'toolKey' and t.version = (s.approval->>'toolVersion')::integer
                  and p.target = s.approval->>'target'
                  and (s.read_tool is null or exists (
                      select 1 from platform_workflow_tool_grants rg
                      join platform_tools rt using (tenant_id, application_id, tool_id)
                      where rg.tenant_id = g.tenant_id and rg.application_id = g.application_id
                        and rg.workflow_key = g.workflow_key and rg.step_key = g.step_key
                        and rg.submitter = g.submitter and rg.capability_id = g.capability_id
                        and rg.capability_version = g.capability_version and rg.enabled and rg.target is null
                        and rt.effect = 'READ_ONLY' and rt.status = 'ACTIVE' and rt.endpoint = 'stub://echo'
                        and rt.tool_key = s.read_tool->>'toolKey' and rt.version = (s.read_tool->>'toolVersion')::integer
                      for share of rg,rt))
                for share of g,t,w for update of b
                """).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("id", proposal.proposalId()).param("reviewer", reviewer)
                .query((row, index) -> row.getTimestamp(1).toInstant()).optional().orElseThrow(WorkflowToolAccess::denied);
        subjects.requireAvailable(caller.tenantId(), caller.applicationId(), proposal.requestedBy(), created);
        subjects.requireAvailable(caller.tenantId(), caller.applicationId(), reviewer, assertedAt);
    }

    private static ApiException denied() {
        return ApiException.forbidden("No active workflow tool grant matches this step and identity.");
    }
}
