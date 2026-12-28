package io.github.hh112ux.platform.tools;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Repository
@Transactional
class AgentStore {
    record Claim(UUID id, String tenant, String app) {}
    record Run(UUID id, Caller author, AgentController.AgentTask task, ObjectNode state,
               String status, Instant deadline, String reviewer) {}
    record Grant(String key, String reviewer, String target) {}

    private final JdbcClient jdbc;
    private final TenantScope scope;
    private final ObjectMapper mapper;

    AgentStore(JdbcClient jdbc, TenantScope scope, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.mapper = mapper;
    }

    AgentController.AgentRunView submit(Caller caller, String key, AgentController.AgentTask task) {
        scope.activate(caller);
        var initial = mapper.createObjectNode().put("text", task.text()).put("steps", 0)
                .put("tokens", 0).put("simulatedMicrounits", 0).put("costStatus", "UNKNOWN");
        String request = mapper.writeValueAsString(task);
        var id = jdbc.sql("""
                insert into platform_agent_runs(tenant_id,application_id,submitted_by,issued_at,expires_at,
                    may_propose,idempotency_key,request,state,status,deadline_at)
                values (?,?,?,?,?,?,?,?::jsonb,?::jsonb,'RUNNING',statement_timestamp()+make_interval(secs=>?))
                on conflict do nothing returning agent_run_id
                """).params(caller.tenantId(), caller.applicationId(), caller.subject(), Timestamp.from(caller.issuedAt()),
                Timestamp.from(caller.expiresAt()), caller.can("tools.propose"), key, request,
                initial.toString(), task.timeoutSeconds()).query(UUID.class).optional();
        id.ifPresent(value -> audit(caller, value, "SUBMITTED", mapper.createObjectNode()));
        UUID existing = id.orElseGet(() -> jdbc.sql("""
                select agent_run_id from platform_agent_runs where tenant_id=? and application_id=?
                    and submitted_by=? and idempotency_key=? and request=?::jsonb
                """).params(caller.tenantId(), caller.applicationId(), caller.subject(), key, request)
                .query(UUID.class).optional().orElseThrow(() ->
                        ApiException.conflict("IDEMPOTENCY_CONFLICT", "Agent task differs from the original.")));
        return view(caller, existing);
    }

    AgentController.AgentRunView view(Caller caller, UUID id) {
        scope.activate(caller);
        // Read the checkpoint and its audit trail from the same statement snapshot.
        return jdbc.sql("""
                select jsonb_build_object('agentRunId',r.agent_run_id,'status',r.status,'request',r.request,
                    'state',r.state,'createdAt',r.created_at,'updatedAt',r.updated_at,'deadlineAt',r.deadline_at,
                    'audit',(select jsonb_agg(jsonb_build_object('action',action,'actor',actor,
                             'detail',detail,'at',created_at) order by audit_id)
                       from platform_audit_events where tenant_id=r.tenant_id and application_id=r.application_id
                         and resource_type='AGENT_RUN' and resource_id=r.agent_run_id::text))::text
                from platform_agent_runs r where r.agent_run_id=? and r.submitted_by=?
                  and r.tenant_id=? and r.application_id=?
                """).params(id, caller.subject(), caller.tenantId(), caller.applicationId())
                .query((row, n) -> mapper.readValue(row.getString(1), AgentController.AgentRunView.class)).optional().orElseThrow(AgentStore::missing);
    }

    AgentController.AgentCancellation cancel(Caller caller, UUID id) {
        scope.activate(caller);
        String status = jdbc.sql("""
                select status from platform_agent_runs where agent_run_id=? and submitted_by=?
                  and tenant_id=? and application_id=? for no key update
                """).params(id, caller.subject(), caller.tenantId(), caller.applicationId())
                .query(String.class).optional().orElseThrow(AgentStore::missing);
        if (active(status)) {
            Run run = load(new Claim(id, caller.tenantId(), caller.applicationId()));
            save(run, "CANCELLED", run.state().put("reason", "MANUAL_CANCEL"), null,
                    mapper.createObjectNode().put("reason", "MANUAL_CANCEL"));
        }
        return new AgentController.AgentCancellation(id, active(status) ? "CANCELLED" : status);
    }

    private static ApiException missing() {
        return ApiException.notFound("AGENT_NOT_FOUND", "Agent run not found.");
    }

    static boolean active(String status) {
        return status.equals("RUNNING") || status.equals("WAITING_APPROVAL");
    }

    Optional<Claim> claim() {
        return jdbc.sql("select * from platform_next_agent()").query(Claim.class).optional();
    }

    Run load(Claim key) {
        scope.activate(key.tenant(), key.app());
        return jdbc.sql("""
                select * from platform_agent_runs where agent_run_id=? and tenant_id=? and application_id=?
                for no key update
                """).params(key.id(), key.tenant(), key.app()).query((r, n) -> {
            var scopes = r.getBoolean("may_propose") ? Set.of("tools.read","tools.execute","tools.propose")
                    : Set.of("tools.read","tools.execute");
            Caller author = new Caller(key.tenant(), key.app(), r.getString("submitted_by"), scopes,
                    r.getTimestamp("expires_at").toInstant(), r.getTimestamp("issued_at").toInstant());
            return new Run(key.id(), author, mapper.readValue(r.getString("request"), AgentController.AgentTask.class),
                    (ObjectNode) mapper.readTree(r.getString("state")), r.getString("status"),
                    r.getTimestamp("deadline_at").toInstant(), r.getString("reviewer"));
        }).single();
    }

    List<Grant> catalog(Caller author) {
        return jdbc.sql("""
                select t.tool_key as key,g.reviewer,g.target from platform_agent_grants g
                join platform_tools t using (tenant_id,application_id,tool_id)
                join platform_applications a using (tenant_id,application_id)
                join platform_tenants org using (tenant_id)
                where g.tenant_id=? and g.application_id=? and g.submitter=? and g.enabled
                  and a.active and org.active and t.status='ACTIVE' and t.version=1
                  and ((t.effect='READ_ONLY' and g.target is null and
                      ((t.tool_key='agent-check' and t.endpoint='stub://echo')
                       or (t.tool_key='agent-normalize' and t.endpoint='stub://uppercase')))
                    or (? and t.effect='PROPOSAL' and t.tool_key='agent-review'
                          and t.endpoint='stub://echo' and g.target='local-draft'))
                order by t.tool_id for share of g,t
                """).params(author.tenantId(), author.applicationId(), author.subject(), author.can("tools.propose"))
                .query(Grant.class).list();
    }

    void defer(Run run) {
        jdbc.sql("update platform_agent_runs set updated_at=clock_timestamp() where agent_run_id=?")
                .param(run.id()).update();
    }

    void save(Run run, String status, ObjectNode state, String reviewer, ObjectNode detail) {
        jdbc.sql("""
                update platform_agent_runs set state=?::jsonb,status=?,reviewer=coalesce(?,reviewer),
                    updated_at=clock_timestamp() where agent_run_id=?
                """).params(state.toString(), status, reviewer, run.id()).update();
        audit(run.author(), run.id(), status, detail);
    }

    private void audit(Caller caller, UUID id, String action, ObjectNode detail) {
        jdbc.sql("""
                insert into platform_audit_events(tenant_id,application_id,actor,action,resource_type,resource_id,detail)
                values (?,?,?,?,'AGENT_RUN',?,?::jsonb)
                """).params(caller.tenantId(), caller.applicationId(), caller.subject(), "AGENT_" + action,
                id.toString(), detail.toString()).update();
    }
}
