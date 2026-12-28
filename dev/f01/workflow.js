import {canvas} from "./canvas.js";
import {usageInfo} from "./usage.js";

const $ = id => document.getElementById(id);
function node(tag, text, style) {
  const item = document.createElement(tag);
  if (text != null) item.textContent = text;
  if (style) item.className = style;
  return item;
}
const key = "order-draft";
const input = {text:"orderId: A12345"};
const approval = {toolKey:"draft-review", toolVersion:1, target:"local-draft", ttlSeconds:300};
const fields = [{name:"orderId", type:"string", description:"订单号", required:true}];
const steps = [
  {id:"extract", title:"提取订单字段", capability:"structured-extraction", source:"input.text"},
  {id:"draft", title:"生成答复草稿", capability:"text-generation", source:"steps.extract.fields.orderId"}
];
const schema = text => JSON.stringify({$schema:"https://json-schema.org/draft/2020-12/schema", type:"object", required:["text"], additionalProperties:false,
  properties:{text}});
function definition() {
  return {workflowKey:key, name:"订单答复草稿", description:"只生成草稿，不外发",
    inputSchema:schema({type:"string", minLength:1}), outputSchema:schema({type:"string"}),
    steps:steps.map((s,i) => ({stepKey:s.id, capabilityId:s.capability, capabilityVersion:1,
      inputTemplate:{text:{$from:mappings[i]}, ...(!i && {fields})}, ...(i && {approval})}))};
}

let request, storage, versions, mappings, selected, busy = false, timer, proposal;
const active = ["QUEUED","RUNNING","WAITING_APPROVAL"];
const states = {QUEUED:"排队中", RUNNING:"执行中", WAITING_APPROVAL:"待审批", SUCCEEDED:"已完成",
  CANCELLED:"已取消", FAILED:"失败", TIMED_OUT:"已超时"};
const events = {WORKFLOW_RUN_ACCEPTED:"受理流程", WORKFLOW_CHILD_STARTED:"派发子任务",
  WORKFLOW_APPROVAL_REQUESTED:"发起审批", WORKFLOW_STEP_APPROVED:"批准步骤",
  WORKFLOW_STEP_REJECTED:"拒绝步骤", WORKFLOW_RUN_COMPLETED:"流程完成",
  WORKFLOW_RUN_CANCELLED:"取消流程"};
const failures = {400:"请求或映射无效", 401:"合成身份已失效", 403:"未获授权，请核对具名身份和应用权限",
  404:"记录不存在或不可见", 409:"状态冲突、摘要变化或提案过期，请刷新核对", 422:"输入未通过校验",
  502:"本机服务不可用，请确认端口与合成身份", 503:"本机服务尚未就绪"};
async function api(path, method, body, idempotency) {
  const headers = {};
  if (body) headers["Content-Type"] = "application/json";
  if (idempotency) headers["Idempotency-Key"] = idempotency;
  const response = await fetch("/w01" + path, {method, headers, body:JSON.stringify(body),
    credentials:"omit", redirect:"error", signal:AbortSignal.timeout(15000)});
  if (!response.ok) throw new Error((failures[response.status] || "请求失败") + " · HTTP " + response.status);
  return response.json();
}
function notice(message = "", error = false) {
  $("notice").hidden = !message;
  $("notice").textContent = message;
  $("notice").classList.toggle("error", error);
}
async function perform(action) {
  if (busy) return;
  ++generation;
  clearTimeout(timer);
  busy = $("workspace").inert = true;
  notice();
  try { await action(); }
  catch (e) {
    notice(e.message || "连接失败，请重试。", true);
    $("retry").hidden = !$("workspace").hidden;
    if (!$("historyView").hidden) {
      $("decision").hidden = true;
      $("cancel").disabled = true;
    }
  } finally {
    busy = $("workspace").inert = false;
  }
}

// The five visual nodes compile to the two fixed W02 steps above.
const order = ["input","extract","approval","draft","output"];
const titles = {input:"触发输入", extract:steps[0].title, approval:"具名审批", draft:steps[1].title, output:"输出"};
const icons = {
  input:"M6 3 L20 12 L6 21 Z",
  extract:"M8 4 H4 V20 H8 M16 4 H20 V20 H16 M9 10 H15 M9 14 H13",
  approval:"M12 2 L21 6 V11 Q21 18 12 22 Q3 18 3 11 V6 Z M8 12 L11 15 L16 9",
  draft:"M4 16 L16 4 L20 8 L8 20 H4 Z M13 7 L17 11 M13 20 H21",
  output:"M4 4 H20 V20 H4 Z M8 12 L11 15 L16 9"
};
const viewport = $("viewport");
const narrow = matchMedia("(max-width:790px)");
const width = 208, height = 94;
let edges, positions, note, focus, armed, snapshot;

const visible = id => !steps.some((s,i) => s.id === id && mappings[i] === null);
const ids = () => order.filter(visible);
const allowed = (a,b) => order.indexOf(b) === order.indexOf(a)+1;
const layoutKey = () => storage+".canvas."+(selected?.version ?? "new");
const screen = () => narrow.matches ? "phone" : "desktop";
function defaults() {
  return Object.fromEntries(order.map((id,i) => [id,narrow.matches
    ? {x:i%2 ? 92 : 0,y:i*145} : {x:i*270,y:i%2 ? 0 : 175}]));
}
function readLayout(name=layoutKey()) {
  try { return JSON.parse(sessionStorage.getItem(name)) || {}; }
  catch { return {}; }
}
function remember() {
  const layout = {...readLayout(),[screen()]:positions,note};
  if (!selected) Object.assign(layout,{edges,mappings});
  sessionStorage.setItem(layoutKey(),JSON.stringify(layout));
  sessionStorage.setItem(storage+".design",String(selected?.version ?? ""));
}
function restorePositions() {
  positions = defaults();
  const saved = readLayout()[screen()];
  for (const id of order) {
    const point = saved?.[id];
    if (Number.isFinite(point?.x) && Number.isFinite(point?.y)) positions[id] = point;
  }
}
function problem() {
  if (steps.some(s => !s.bound)) return "缺少应用绑定，请检查能力版本";
  const missing = steps.find(s => !visible(s.id));
  if (missing) return "请添加「"+missing.title+"」并连接端口";
  const cyclic = (id,path) => path.includes(id) || edges.some(([a,b]) => a===id && cyclic(b,[...path,id]));
  if (order.some(id => cyclic(id,[]))) return "连线成环，请点击错误连线删除，流程不能回到上游";
  const wrong = edges.find(([a,b]) => !allowed(a,b));
  if (wrong) return "顺序错误，请删除「"+titles[wrong[0]]+" → "+titles[wrong[1]]+"」，仅支持 输入 → 提取 → 审批 → 草稿 → 输出";
  const gap = order.find((id,i) => i && !edges.some(([a,b]) => b===id));
  if (gap) return "断链，请连接「"+titles[order[order.indexOf(gap)-1]]+"」到「"+titles[gap]+"」";
  const i = steps.findIndex((s,i) => mappings[i] !== s.source);
  if (i>=0) return titles[steps[i].id]+"映射"+(mappings[i] ? "无效" : "缺失")+"，请选择 "+steps[i].source;
}
function validate() {
  const error = problem();
  $("validation").className = error && !armed ? "error" : "";
  $("validation").textContent = armed ? "连线中 · 请点按目标输入端口，点空白取消" :
    error || (selected ? "✓ 顺序和映射已通过 · 已发布版本" : "✓ 顺序和映射已通过 · 发布后可执行");
  $("publish").disabled = !!(error || selected || armed);
  $("execute").disabled = !!(error || armed) || selected?.status !== "ACTIVE";
  const pending = sessionStorage.getItem(storage + ".pending." + selected?.version);
  $("execute").textContent = pending ? "重试本次执行" : "▷ 执行流程";
  $("revision").textContent = selected ? "v" + selected.version + " · " + selected.status : "未发布";
  $("revision").className = selected ? "badge ok" : "badge";
  $("versions").value = selected?.version ?? "";
}
function edited() {
  selected = null;
  armed = null;
  notice();
  remember();
  render();
}
const {fit, local, removeEdge, arm, connect, moveCard, svg} = canvas({
  model:{get positions(){return positions}, get edges(){return edges}},
  viewport, narrow, width, height, ids, allowed, restorePositions, remember, render, validate,
  setArmed:id => armed=id, edited, inspect, notice
});
function addStep(i,point) {
  const s = steps[i];
  if (visible(s.id) || !s.bound) return;
  if (point) positions[s.id] = {x:point.x-width/2,y:point.y-height/2};
  mappings[i] = s.source;
  edited();
  if (!point) fit();
}
viewport.ondragover = e => e.preventDefault();
viewport.ondrop = e => {
  e.preventDefault();
  const i = steps.findIndex(s => s.id===e.dataTransfer.getData("application/x-w01"));
  if (i>=0) addStep(i,local(e));
};

function inspect(id) {
  focus = id;
  $("inspector").hidden = !id;
  for (const card of viewport.querySelectorAll(".card")) card.classList.toggle("chosen",card.dataset.id===id);
  if (!id) return;
  $("heading").textContent = titles[id];
  const panel = $("config");
  panel.replaceChildren();
  const i = steps.findIndex(s => s.id===id);
  if (i>=0) {
    const s = steps[i];
    panel.append(node("code",s.capability+" · v1"+(selected ? " · 绑定修订 "+selected.steps[i].bindingRevision : "")));
    const label = node("label","输入映射 · text");
    const select = node("select");
    select.id = "map-"+id;
    for (const path of ["", ...steps.map(step => step.source), "steps.extract.fields.missing", "steps.draft.text"])
      select.add(new Option(path || "请选择来源", path));
    select.value = mappings[i];
    select.setAttribute("aria-invalid", String(mappings[i] !== s.source));
    select.onchange = () => { mappings[i] = select.value; edited(); $(select.id).focus(); };
    label.append(select);
    panel.append(label,node("small",i ? "输出 · text" : "输出 · fields.orderId"));
    if (mappings[i] !== s.source) panel.append(node("p","请选择 "+s.source,"bad"));
    const remove = node("button","移除能力节点","warn");
    remove.onclick = () => {
      mappings[i] = null;
      edges = edges.filter(edge => !edge.includes(id));
      focus = null;
      edited();
    };
    panel.append(remove);
  } else if (id==="approval") {
    panel.append(node("p","w02-reviewer · 5 分钟内决定"),node("code","draft-review v1 → local-draft"));
    const label = node("label","审批说明");
    const field = node("textarea");
    field.id = "note";
    field.maxLength = 240;
    field.value = note;
    field.placeholder = "例如，请核对提取的订单号";
    field.oninput = () => { note = field.value; remember(); };
    label.append(field);
    panel.append(label,node("small","仅在当前页签显示，不随提案发送。请勿输入敏感信息。"));
  } else panel.append(node("p",id==="input" ? "合成输入 · "+input.text : "输出 text · 仅模拟，不发送"));
  edges.forEach(([a,b],index) => {
    if (id!==a && id!==b) return;
    const remove = node("button","断开 "+titles[a]+" → "+titles[b],"link");
    remove.onclick = () => removeEdge(index);
    panel.append(remove);
  });
  if (!selected || snapshot?.run.workflowVersion!==selected.version) {
    panel.append(node("small",selected ? "尚未查看此版本的执行记录" : "草稿 · 尚未发布"));
    return;
  }
  const {run,children,audit} = snapshot;
  panel.append(node("strong","上次查看 · "+(states[run.status] ?? run.status)),node("code",run.workflowRunId));
  if (id==="approval") {
    const decision = audit.find(a => ["WORKFLOW_STEP_APPROVED","WORKFLOW_STEP_REJECTED","批准","拒绝"].includes(a.action));
    panel.append(node("p",decision ? (events[decision.action] || decision.action)+" · "+decision.actor :
      run.status==="WAITING_APPROVAL" ? "等待 w02-reviewer 决定" : "暂无审批决定"));
  }
  const tasks = children.filter(c => c.stepKey===id);
  if (i>=0 && !tasks.length) panel.append(node("small","尚无子任务"));
  for (const task of tasks) {
    const u = usageInfo(task);
    panel.append(node("p","节点"+(states[task.status] ?? task.status)+" · 模拟用量 "+u.input+" / "+u.output+" tokens · "+u.label+" · 费用 "+u.cost));
  }
  panel.append(node("strong","流程审计"));
  for (const a of audit) panel.append(node("small",(events[a.action] || a.action)+" · "+a.actor,"record"));
}
$("close").onclick = () => {
  inspect(null);
  if (narrow.matches) $("editor").scrollIntoView({block:"start"});
};
function render() {
  $("cards").replaceChildren();
  $("catalog").replaceChildren();
  $("hint").textContent = "拖动空白平移 · 端口拉线 · 点线删除";
  steps.forEach((s,i) => {
    const add = node("button",!s.bound ? s.title+" 未绑定" : (visible(s.id) ? "✓ " : "＋ ")+s.title);
    add.id = "add-"+s.id;
    add.disabled = visible(s.id) || !s.bound;
    add.draggable = !add.disabled;
    add.onclick = () => addStep(i);
    add.ondragstart = e => e.dataTransfer.setData("application/x-w01", s.id);
    $("catalog").append(add);
  });
  const captions = {input:input.text,extract:"v1 · fields.orderId",approval:"w02-reviewer · 5 分钟",draft:"v1 · text",output:"仅生成草稿，不发送"};
  for (const id of ids()) {
    const card = node("div",null,"card");
    card.id = "card-"+id;
    card.dataset.id = id;
    card.style.width = width+"px";
    card.style.height = height+"px";
    card.tabIndex = 0;
    card.onkeydown = e => {
      if (e.target===card && ["Enter"," "].includes(e.key)) { e.preventDefault(); inspect(id); }
    };
    const title = node("strong");
    const icon = node("span",null,"icon");
    const image = svg("svg");
    image.setAttribute("viewBox","0 0 24 24");
    image.append(svg("path",icons[id]));
    icon.append(image);
    title.append(icon,titles[id]);
    const i = steps.findIndex(s => s.id===id);
    const wrong = i>=0 && mappings[i]!==steps[i].source;
    card.classList.toggle("problem",wrong);
    card.append(title,node("small",wrong ? "请修正输入映射" : captions[id]));
    for (const side of ["in","out"]) {
      const out = side==="out";
      if (id===(out ? "output" : "input")) continue;
      const port = node("button",null,"port "+side);
      port.id = side+"-"+id;
      port.dataset.id = id;
      port.setAttribute("aria-label",titles[id]+(out ? "输出端口" : "输入端口"));
      port.onclick = e => {
        if (!out) connect(id);
        else if (!e.detail) arm(armed===id ? null : id);
      };
      card.append(port);
    }
    $("cards").append(card);
    moveCard(id);
  }
  inspect(focus);
  arm(null);
}
function matches(value, expected) {
  if (expected === null || typeof expected !== "object") return value === expected;
  return value && typeof value === "object" && Array.isArray(value) === Array.isArray(expected) &&
    Object.keys(value).length === Object.keys(expected).length &&
    Object.entries(expected).every(([k,v]) => matches(value[k],v));
}
function loadVersion(version, blank=false) {
  focus = armed = null;
  edges = [];
  note = "";
  positions = defaults();
  selected = null;
  mappings = [null,null];
  if (version) {
    const items = version.steps;
    if (version.workflowKey !== key || !Array.isArray(items) || items.length !== 2 ||
      !matches(version.inputSchema, JSON.parse(schema({type:"string",minLength:1}))) ||
      !matches(version.outputSchema, JSON.parse(schema({type:"string"}))) ||
      steps.some((s,i) => items[i].capabilityId !== s.capability || items[i].capabilityVersion !== 1 ||
        items[i].stepKey !== s.id || items[i].readTool ||
        !matches(items[i].inputTemplate,{text:{$from:s.source}, ...(!i && {fields})})) ||
      items[0].approval || !matches(items[1].approval, approval)) {
      render();
      throw new Error("该版本与订单两步示例不一致，无法在此执行。");
    }
    selected = version;
    mappings = items.map(s => s.inputTemplate.text.$from);
  }
  if (blank) sessionStorage.removeItem(layoutKey());
  const layout = readLayout();
  if (!blank) {
    restorePositions();
    note = typeof layout.note==="string" ? layout.note.slice(0,240) : "";
    if (!version) mappings = steps.map(s => s.bound ? s.source : null);
    edges = order.slice(1).map((id,i) => [order[i],id]).filter(pair => pair.every(visible));
    if (!version && Array.isArray(layout.mappings) && layout.mappings.length===2 &&
        layout.mappings.every(m => m===null || typeof m==="string") && Array.isArray(layout.edges)) {
      mappings = layout.mappings;
      edges = layout.edges.filter((pair,i) => Array.isArray(pair) && pair.length===2 &&
        pair.every(id => order.includes(id) && visible(id)) && pair[0]!=="output" && pair[1]!=="input" &&
        layout.edges.findIndex(e => e?.[0]===pair[0] && e?.[1]===pair[1])===i);
    }
  }
  remember();
  render();
  fit();
}
$("newFlow").onclick = () => { notice(); loadVersion(null,true); };
function listVersions() {
  $("versions").replaceChildren(new Option("本地草稿",""));
  for (const v of versions) $("versions").add(new Option("v" + v.version + " · " + v.status,v.version));
}
const versionPath = v => "/workflows/order-draft/versions/" + v;
$("versions").onchange = () => perform(async () => {
  const v = $("versions").value;
  try { loadVersion(v ? await request(versionPath(v),"GET") : null); }
  finally { validate(); }
});
$("publish").onclick = () => perform(async () => {
  const v = await request("/admin/workflows","POST",definition());
  versions.unshift(v);
  listVersions();
  const {desktop,phone} = readLayout();
  sessionStorage.setItem(storage+".canvas."+v.version,JSON.stringify({desktop,phone,note}));
  sessionStorage.removeItem(layoutKey());
  loadVersion(v);
  notice("已保存并发布 v" + v.version + "，可执行合成订单。");
});

function renderRun(run, children, audit) {
  snapshot = {run,children,audit};
  const live = active.includes(run.status);
  $("details").hidden = false;
  $("cancel").hidden = !live;
  $("cancel").disabled = false;
  $("decision").hidden = true;
  $("state").className = "badge " + (live ? "busy" : run.status === "SUCCEEDED" ? "ok" : "bad");
  $("state").textContent = states[run.status] ?? run.status;
  $("checkpoint").classList.toggle("stopped",!live && run.status !== "SUCCEEDED");
  $("runId").textContent = "v" + run.workflowVersion + " · " + run.workflowRunId;
  const step = steps[run.currentStep];
  const checkpoint = run.status === "WAITING_APPROVAL" ? "审批前暂停 · 等待 w02-reviewer"
    : step ? (live ? "当前步骤" : "停止位置") + " · " + step.title : "流程结束 · 草稿未发送";
  const reason = run.errorCode === "APPROVAL_REJECTED" ? "审批已拒绝，未生成草稿" : run.errorMessage;
  $("checkpoint").textContent = [checkpoint, "事件 #" + run.lastEventId, reason, run.errorCode]
    .filter(Boolean).join(" · ");
  $("results").replaceChildren();
  for (const [i,s] of steps.entries()) {
    const item = node("div", null, "record");
    const tasks = children.filter(c => c.stepKey === s.id);
    const title = node("div", null, "line");
    title.append(node("strong","0" + (i+1) + "  " + s.title));
    if (!tasks.length) title.append(node("small", "暂无子任务"));
    item.append(title);
    for (const task of tasks) {
      const usage = usageInfo(task);
      item.append(node("code", (states[task.status] ?? task.status) + " · " + task.runId),
        node("p", "模拟用量 · 输入 " + usage.input + " / 输出 " + usage.output + " tokens · " + usage.label +
          " · 费用 " + usage.cost));
      if (task.output != null) item.append(node("pre", JSON.stringify(task.output,null,2)));
    }
    const output = run.stepResults?.[s.id] ?? (i === 1 ? run.output : null);
    if (output != null && !tasks.some(t => t.output != null)) item.append(node("pre",JSON.stringify(output,null,2)));
    $("results").append(item);
  }
  const currency = children[0]?.usage?.currency;
  const known = children.length && children.every(t => usageInfo(t).cost !== "未知" && t.usage.currency === currency);
  const total = known && children.reduce((sum,t) => sum + t.usage.costMicrounits,0);
  $("total").textContent = children.length + " 个子任务 · 费用合计 " + (known && Number.isSafeInteger(total)
    ? (total/1e6).toFixed(6) + " " + currency + "（估算）" : "未知");
  $("trail").replaceChildren();
  for (const a of audit) {
    const item = node("div",null,"record");
    const detail = a.detail ?? {};
    const stepName = steps.find(s => s.id === detail.stepKey)?.title;
    item.append(node("strong",[events[a.action] || a.action,stepName].filter(Boolean).join(" · ")),
      node("small",a.actor + " · " + new Date(a.createdAt).toLocaleString()));
    if (detail.runId) item.append(node("code","子任务 " + detail.runId));
    if (detail.proposalId) item.append(node("code","提案 " + detail.proposalId));
    $("trail").append(item);
  }
  if (!audit.length) $("trail").textContent = "尚无审计记录";
}

function review(run,p) {
  if (p.proposalId !== run.currentProposalId || p.workflowRunId !== run.workflowRunId ||
      p.workflowStepKey !== "draft" || p.target !== approval.target || p.toolKey !== approval.toolKey ||
      p.toolVersion !== approval.toolVersion || p.requestedBy !== "w02-author" ||
      !/^[a-f0-9]{64}$/i.test(p.requestHash) || !p.input?.text ||
      p.input.text !== run.stepResults?.extract?.fields?.orderId || Object.keys(p.input).length !== 1)
    throw new Error("提案与订单、步骤或审批目标不匹配，已阻止决定。");
  if (p.status !== "PENDING" || !(Date.parse(p.expiresAt) > Date.now())) {
    notice("提案已处理或过期，等待执行状态更新。");
    return;
  }
  proposal = p;
  $("reviewer").replaceChildren(node("strong","审批人 w02-reviewer"),node("p","申请人 " + p.requestedBy),
    node("code",p.toolKey + " v" + p.toolVersion + " → " + p.target),
    node("p","草稿输入 · " + p.input.text),node("small","截止 " + new Date(p.expiresAt).toLocaleString()),
    node("small","提案 " + p.proposalId),node("code","摘要 " + p.requestHash));
  const memo = readLayout(storage+".canvas."+run.workflowVersion).note;
  if (memo) $("reviewer").append(node("p","本页签说明 · "+memo));
  $("decision").hidden = false;
}

const runPath = () => "/workflows/runs/" + $("runs").value;
let generation = 0;
async function refresh() {
  const current = ++generation;
  const path = runPath();
  sessionStorage.setItem(storage + ".current", $("runs").value);
  $("empty").hidden = !!$("runs").value;
  if (!$("runs").value) return;
  const run = await request(path,"GET");
  if (current !== generation) return;
  if (run.workflowRunId !== $("runs").value || run.workflowKey !== key) throw new Error("执行编号或流程不匹配。");
  const [children,audit] = await Promise.all([request(path+"/children","GET"),request(path+"/audit","GET")]);
  if (current !== generation) return;
  renderRun(run,children,audit);
  if (run.status === "WAITING_APPROVAL") {
    const p = await request("/tools/proposals/" + run.currentProposalId,"GET");
    if (current !== generation) return;
    review(run,p);
  }
  if (active.includes(run.status)) timer = setTimeout(() => {
    refresh().catch(e => {
      if (current+1 !== generation) return;
      $("decision").hidden = true;
      $("cancel").disabled = true;
      notice(e.message + "，自动刷新已暂停。",true);
    });
  },1000);
}
function switchView(history) {
  $("editor").hidden = history;
  $("historyView").hidden = !history;
  $(history ? "design" : "historyTab").removeAttribute("aria-current");
  $(history ? "historyTab" : "design").setAttribute("aria-current","page");
  sessionStorage.setItem(storage+".view",history ? "history" : "design");
  if (!history) { inspect(focus); fit(); }
  if (history) {
    $("details").hidden = true;
    return refresh();
  }
}
function records() {
  return JSON.parse(sessionStorage.getItem(storage+".runs") || "[]");
}
function listRuns() {
  $("runs").replaceChildren(...records().map(({version,id}) => new Option("v"+version+" · "+id,id)));
}
$("execute").onclick = () => perform(async () => {
  const version = selected.version;
  const pending = storage + ".pending." + version;
  const uuid = sessionStorage.getItem(pending) || crypto.randomUUID();
  sessionStorage.setItem(pending,uuid);
  validate();
  const run = await request(versionPath(version)+"/runs","POST",{input},uuid);
  const id = run.workflowRunId;
  if (!id || run.workflowKey !== key || run.workflowVersion !== version) throw new Error("执行回执与版本不符。");
  sessionStorage.setItem(storage+".runs",JSON.stringify([{id,version},...records().filter(r => r.id !== id)]));
  sessionStorage.removeItem(pending);
  validate();
  listRuns();
  await switchView(true);
  window.scrollTo(0,0);
});
$("design").onclick = () => perform(() => switchView(false));
$("historyTab").onclick = $("runs").onchange = () => perform(() => switchView(true));
$("refresh").onclick = () => perform(refresh);
$("cancel").onclick = () => perform(async () => {
  await request(runPath(),"DELETE");
  await refresh();
});
function decide(decision) {
  return perform(async () => {
    const {proposalId,requestHash,workflowRunId} = proposal;
    $("decision").hidden = true;
    const result = await request("/tools/proposals/"+proposalId+"/decisions","POST",{decision,requestHash});
    if (result.proposalId !== proposalId || result.workflowRunId !== workflowRunId ||
        result.requestHash !== requestHash || result.status !== decision || result.decidedBy !== "w02-reviewer")
      throw new Error("审批回执不匹配，请刷新核对执行状态。");
    await refresh();
    notice("w02-reviewer 已" + (decision === "APPROVED" ? "批准" : "拒绝") + " · " +
      new Date(result.decidedAt).toLocaleString());
  });
}
$("approve").onclick = () => decide("APPROVED");
$("reject").onclick = () => decide("REJECTED");

async function init() {
  const {workflow} = await (await fetch("/mode")).json();
  if (!["api","fixture"].includes(workflow)) throw new Error("未启用订单流程。");
  const offline = workflow === "fixture";
  $("mode").textContent = offline ? "浏览器模拟 · 未连接 API" : "W02 本机接口 · 合成身份";
  $("graphLink").hidden = offline;
  $("app").textContent = "product-a · 发起人 w02-author";
  request = offline ? (await import("./workflow-fixture.js")).fixture : api;
  storage = "w01." + workflow;
  const [catalog,list] = await Promise.all([request("/capabilities","GET"),request("/workflows","GET")]);
  for (const s of steps) s.bound = catalog.some(c => c.capabilityId === s.capability && c.version === 1);
  versions = list.filter(v => v.workflowKey === key).sort((a,b) => b.version-a.version);
  listVersions();
  listRuns();
  const current = sessionStorage.getItem(storage+".current");
  if (current) $("runs").value = current;
  $("workspace").hidden = false;
  $("retry").hidden = true;
  const history = sessionStorage.getItem(storage+".view") === "history";
  const design = sessionStorage.getItem(storage+".design");
  try { loadVersion(design==="" ? null : versions.find(v => String(v.version)===design) ?? versions[0]); }
  catch (e) {
    if (!history) throw e;
    notice(e.message,true);
  }
  await switchView(history);
}
$("retry").onclick = () => perform(init);
window.addEventListener("pageshow",e => { if (e.persisted) location.reload(); });
perform(init);
