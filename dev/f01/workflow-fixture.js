// Browser-only protocol fixture. Never used as fallback after an API failure.
const store = "w01.synthetic.v1";
const now = () => new Date().toISOString();
const author = "w02-author", reviewer = "w02-reviewer";
const uuid = () => crypto.randomUUID();
function event(run, action, actor = author) {
  run.audit.push({action, actor, createdAt:now()});
  run.lastEventId = run.audit.length;
}
function child(run, stepKey, output) {
  const usage = {usageStatus:"ESTIMATED", inputTokens:12, outputTokens:6};
  run.children.push({runId:uuid(), stepKey, output, status:"SUCCEEDED", usage});
  run.stepResults[stepKey] = output;
  run.currentStep++;
  event(run, stepKey + " · 完成", "fixture");
}
function start(version, key) {
  const run = {workflowRunId:uuid(), workflowVersion:version, workflowKey:"order-draft", key,
    currentStep:0, status:"WAITING_APPROVAL", children:[], audit:[], stepResults:{}};
  event(run, "发起执行");
  child(run, "extract", {fields:{orderId:"A12345"}});
  run.currentProposalId = uuid();
  run.proposal = {proposalId:run.currentProposalId, workflowRunId:run.workflowRunId,
    workflowStepKey:"draft", toolKey:"draft-review", toolVersion:1, target:"local-draft",
    input:{text:"A12345"}, requestedBy:author, status:"PENDING", requestHash:"a".repeat(64),
    expiresAt:new Date(Date.now() + 300000).toISOString()};
  event(run, "等待审批", "fixture");
  return run;
}

export async function fixture(path, method, body, key) {
  const data = JSON.parse(sessionStorage.getItem(store) || '{"versions":[],"runs":[]}');
  const {versions, runs} = data;
  function save(result) {
    sessionStorage.setItem(store, JSON.stringify(data));
    return result;
  }
  if (path === "/capabilities") return ["structured-extraction","text-generation"].map(capabilityId =>
    ({capabilityId, version:1}));
  if (path === "/workflows") return versions;
  if (path === "/admin/workflows") {
    const version = {...body, inputSchema:JSON.parse(body.inputSchema), outputSchema:JSON.parse(body.outputSchema),
      version:versions.length+1, workflowId:uuid(), status:"ACTIVE",
      steps:body.steps.map((s, ordinal) => ({...s, ordinal:ordinal+1, bindingRevision:1}))};
    versions.push(version);
    return save(version);
  }
  const [, , , id, suffix] = path.split("/");
  if (path.startsWith("/workflows/order-draft/versions/")) {
    const version = Number(path.split("/")[4]);
    if (method === "GET") return versions.find(v => v.version === version);
    const previous = runs.find(r => r.key === key);
    if (previous) return previous;
    const run = start(version, key);
    runs.unshift(run);
    return save(run);
  }
  const proposal = path.startsWith("/tools/proposals/");
  const run = runs.find(r => (proposal ? r.currentProposalId : r.workflowRunId) === id);
  if (!run) throw new Error("本页签没有该执行记录。");
  const p = run.proposal;
  if (run.status === "WAITING_APPROVAL" && Date.parse(p.expiresAt) <= Date.now()) {
    run.status = "TIMED_OUT";
    p.status = "EXPIRED";
    event(run, "审批超时", "fixture");
    save(run);
  }
  if (method === "GET") return proposal ? p : suffix ? run[suffix] : run;
  if (run.status !== "WAITING_APPROVAL") throw new Error("状态已变化，请刷新。");
  if (method === "DELETE") {
    run.status = "CANCELLED";
    event(run, "取消执行");
    return save(run);
  }
  if (!proposal || body.requestHash !== p.requestHash) throw new Error("审批摘要不匹配。");
  p.status = body.decision;
  p.decidedBy = reviewer;
  p.decidedAt = now();
  if (p.status === "APPROVED") {
    event(run, "批准", reviewer);
    run.output = {text:"已收到您的订单 A12345。"};
    child(run, "draft", run.output);
    run.status = "SUCCEEDED";
  } else {
    event(run, "拒绝", reviewer);
    run.status = "FAILED";
    run.errorCode = "APPROVAL_REJECTED";
  }
  return save(p);
}
