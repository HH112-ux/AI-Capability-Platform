import {usageInfo} from "./usage.js";
const $ = id => document.getElementById(id);
const view = $("view");
const identity = () => $("identity").value;
const registered = new Set();
const enabled = new Set();
const seenBindings = new Set();
let page = "apps";
let busy = false;

function node(tag, text, cls) {
  const item = document.createElement(tag);
  if (cls) item.className = cls;
  if (text != null) item.textContent = text;
  return item;
}
function record(parent, title, ...details) {
  const row = node("div", null, "record");
  row.append(node("strong", title), ...details.map(t => node("code", t)));
  parent.append(row);
  return row;
}
function action(title, run, disabled = false) {
  const button = node("button", title);
  button.type = "button";
  button.disabled = disabled;
  button.onclick = () => perform(run);
  return button;
}
function submit(id, run) {
  $(id).onsubmit = e => { e.preventDefault(); perform(run); };
}
function notice(message = "", error = false) {
  $("notice").hidden = !message;
  $("notice").className = error ? "error" : "";
  $("notice").textContent = message;
}
function reset() {
  registered.clear();
  enabled.clear();
  seenBindings.clear();
  view.replaceChildren();
}
function fail() { throw new Error("Invalid API receipt"); }
async function api(path, method = "GET", body) {
  const response = await fetch("/api/v1/apps/" + identity() + "/admin/" + path, {
    method, credentials:"omit", redirect:"error", signal:AbortSignal.timeout(12000),
    headers:body ? {"Content-Type":"application/json"} : {},
    body:JSON.stringify(body)
  });
  const expected = path === "evaluations/runs" ? 202 :
    ["capabilities/releases","evaluations/datasets"].includes(path) ? 201 : 200;
  if (response.status !== expected) {
    throw Object.assign(new Error(), {status:response.status});
  }
  return response.json();
}

const errors = {
  400:"参数无效，请检查标识与字段。", 401:"身份已失效，请重新认证。",
  403:"无权访问，请核对管理权限、个人访问和应用启停状态。",
  404:"对象不可见，请重新查询。", 409:"已有记录发生冲突，请重新核对。",
  422:"内容未通过校验，请检查契约。", 503:"服务或部署暂不可用，请刷新授权列表。"
};
async function perform(run) {
  if (busy) return;
  busy = true;
  // Freeze the context through the entire operation, including readback.
  document.querySelector("main").inert = true;
  notice();
  try {
    await run();
  } catch (e) {
    reset();
    const msg = errors[e.status] || "未能核实回执。请先重新查询，避免重复写入。";
    notice((e.status ? e.status + " · " : "") + msg, true);
    view.append(action("重新查询", show));
  } finally {
    document.querySelector("main").inert = false;
    busy = false;
  }
}
async function show() {
  document.querySelectorAll("nav button").forEach(b => {
    if (b.dataset.page === page) b.setAttribute("aria-current", "page");
    else b.removeAttribute("aria-current");
  });
  view.replaceChildren($(page).content.cloneNode(true));
  await ({apps, access, release, binding, lab})[page]();
}

const auditActions = {APPLICATION_REGISTERED:"登记", APPLICATION_ENABLED:"启用", APPLICATION_DISABLED:"停用"};
const date = text => new Date(text).toLocaleString("zh-CN", {hour12:false});
async function audit(id) {
  const rows = await api("applications/" + id + "/audit");
  $("audit").replaceChildren(node("code", id));
  if (!rows.length) $("audit").append("暂无变更记录");
  for (const r of rows) record($("audit"), auditActions[r.action] || r.action, date(r.createdAt) + " · #" + r.auditId);
  return rows;
}
async function apps() {
  const {canManage, applications} = await api("applications");
  $("refresh").onclick = () => perform(show);
  const writable = canManage === true;
  if (!writable) notice("当前身份只可读取应用和审计记录。");
  for (const control of $("register").elements) control.disabled = !writable;
  if (!applications.length) $("list").append(node("p", "暂无应用", "row"));
  for (const app of applications) {
    const id = app.applicationId;
    const row = node("div", null, "row");
    const title = node("div");
    title.append(node("strong", app.displayName), node("code", id));
    const change = app.active ? "停用" : "启用";
    const toggle = action(change, async () => {
      if (!confirm(change + " " + id + "？" + (app.active ? "停用后将拒绝新调用。" : ""))) return;
      const updated = await api("applications/" + id + "/status", "PUT", {active:!app.active});
      if (updated.applicationId !== id || updated.active !== !app.active) fail();
      enabled.delete(id);
      await show();
      const rows = await audit(id);
      if (updated.active && registered.has(id) && rows.length === 2 &&
          rows[0].action === "APPLICATION_ENABLED" && rows[1].action === "APPLICATION_REGISTERED") {
        enabled.add(id);
      }
      notice(id + " 已" + change);
    }, !writable || id === identity());
    if (app.active) toggle.className = "warn";
    if (id === identity()) toggle.title = "不能停用当前管理应用";
    row.append(title, node("span", app.active ? "启用中" : "已停用", app.active ? "badge ok" : "badge"),
      action("审计", () => audit(id)), toggle);
    $("list").append(row);
  }
  submit("register", async () => {
    const data = new FormData($("register"));
    const id = data.get("id");
    const displayName = data.get("name").trim();
    if (!writable || !displayName) return notice("请检查权限和显示名称。", true);
    const existed = applications.some(a => a.applicationId === id);
    const result = await api("applications/" + id, "PUT", {displayName});
    if (result.applicationId !== id || result.displayName !== displayName) fail();
    if (!existed && result.active === false) registered.add(id);
    await show();
    await audit(id);
    notice(id + (existed ? " 已存在，状态未改变。" : " 已登记，请核对启停状态。"));
  });
}

function access() {
  const clear = () => {
    $("decision").hidden = true;
    $("decision").reset();
    $("state").replaceChildren();
    $("decision").onsubmit = null;
  };
  $("subject").oninput = clear;
  function display(s, id) {
    if (s.applicationId !== identity() || s.subject !== id || typeof s.blocked !== "boolean") fail();
    clear();
    $("decision").hidden = false;
    record($("state"), id + " · " + (s.blocked ? "已撤销" : "未阻止"), s.applicationId,
      s.changedAt ? date(s.changedAt) + " · " + s.source : "没有访问决定", s.reason || "");
    const change = s.blocked ? "恢复访问" : "撤销访问";
    $("decision").querySelector("button").textContent = change;
    submit("decision", async () => {
      const reason = $("reason").value.trim();
      if (!reason || $("subject").value !== id) return notice("重新查询主体并填写变更原因。", true);
      if (!confirm(identity() + " · " + id + " · " + change + "？")) return;
      const result = await api("access/subjects/" + id, "PUT", {blocked:!s.blocked, reason});
      if (result.blocked !== !s.blocked) fail();
      display(result, id);
      notice("已" + change + (s.blocked ? "，需使用新凭据。" : "。"));
    });
  }
  submit("person", async () => {
    clear();
    const id = $("subject").value;
    display(await api("access/subjects/" + id), id);
  });
}

const supported = new Map([
  ["text-generation", ["TEXT_GENERATION", "prompt-completion"]],
  ["structured-extraction", ["STRUCTURED_EXTRACTION", "structured-extraction"]]
]);
async function catalog() {
  return (await api("capabilities")).filter(r => supported.get(r.capabilityId)?.[0] === r.kind &&
    Number.isSafeInteger(r.version) && r.version > 0).sort((a,b) => b.version-a.version);
}
async function release() {
  const releases = await catalog();
  for (const r of releases) {
    const label = r.capabilityId + " · v" + r.version;
    $("base").add(new Option(label, $("base").length));
    record($("versions"), label, date(r.releasedAt), r.releaseDescription || "", r.contentHash);
  }
  if (!releases.length) {
    $("publish").hidden = true;
    return notice("暂无支持的已发布能力。", true);
  }
  function load() {
    const base = releases[$("base").selectedIndex];
    for (const name of ["inputSchema","outputSchema"]) $(name).value = JSON.stringify(JSON.parse(base[name]), null, 2);
    $("description").value = "";
  }
  $("base").onchange = load;
  load();
  submit("publish", async () => {
    const base = releases[$("base").selectedIndex];
    const body = {kind:base.kind, description:$("description").value.trim(),
      executionPlan:{executor:supported.get(base.capabilityId)[1], executorVersion:1}};
    for (const name of ["inputSchema","outputSchema"]) {
      try { body[name] = JSON.stringify(JSON.parse($(name).value)); }
      catch { return notice(name + " 需要合法 JSON。", true); }
    }
    if (!body.description || !confirm("发布 " + base.capabilityId + " 的新版本？发布后无法撤销。")) return;
    const r = await api("capabilities/releases", "POST", body);
    if (r.capabilityId !== base.capabilityId || !Number.isSafeInteger(r.version)) fail();
    await show();
    notice("已发布 " + r.capabilityId + " v" + r.version + " · " + r.contentHash + "。活动绑定未变。");
  });
}

const limits = ["maximumOutputTokens","timeoutSeconds","budgetLimit","dailyBudgetLimit"];
const slots = ["textModel","extractionModel"];
const positive = n => Number.isSafeInteger(n) && n > 0;
const validNumber = s => typeof s === "string" && /^[1-9]\d*$/.test(s) && positive(Number(s));
async function binding() {
  const {applications} = await api("applications");
  for (const app of applications) {
    if (app.active === true && /^[a-z0-9][a-z0-9-]{0,127}$/.test(app.applicationId))
      $("target").add(new Option(app.applicationId, app.applicationId));
  }
  if (!$("target").length) {
    view.replaceChildren();
    return notice("没有可管理的已启用应用，请先核对应用目录。", true);
  }
  const reload = () => perform(() => readBinding());
  $("target").onchange = $("cap").onchange = $("refresh").onclick = reload;
  await readBinding();
}

async function readBinding(draft) {
  const app = $("target").value;
  const cap = $("cap").value;
  const root = "apps/" + app;
  const path = root + "/capabilities/" + cap;
  const form = $("activate");
  const fields = form.querySelector("fieldset");
  fields.disabled = true;
  form.reset();
  form.onsubmit = null;
  for (const id of ["history","current","models","gate","versionId",...slots]) $(id).replaceChildren();
  const [deployments, snapshot, releases] = await Promise.all([api(root + "/deployments"), api(path + "/bindings"), catalog()]);
  const {current, history, historyComplete} = snapshot;
  const approved = new Set(deployments.map(m => m.reference));
  const visible = r => slots.every(k => typeof r[k] === "string" && approved.has(r[k]));
  const versions = releases.filter(r => r.capabilityId === cap);
  const known = version => versions.some(v => v.version === version);
  const existing = historyComplete === true && current?.status === "ACTIVE" &&
    positive(current.revision) && validNumber(current.bindingRevision) && known(current.version) && visible(current);
  // Never reclassify a previously observed binding as an initial activation.
  if (current || history.length) seenBindings.add(path);
  const first = enabled.has(app) && !seenBindings.has(path) && historyComplete === false &&
    !Object.hasOwn(snapshot,"current") && Array.isArray(history) && history.length === 0;
  const allowed = (existing || first) && versions.length > 0 && deployments.length > 0;
  const revision = existing ? current.revision : 0;
  function receipt(parent, r) {
    return record($(parent), "v" + r.version + " · 修订 " + r.revision + " · " + r.status,
      "版本内编号 " + r.bindingRevision + " · " + date(r.activatedAt),
      slots.map(k => approved.has(r[k]) ? r[k] : "未获准").join(" / "), r.contractHash);
  }
  if (current) receipt("current", current);
  else $("current").textContent = "未返回活动回执";
  if (!history.length) $("history").textContent = "暂无历史回执";
  for (const r of history) {
    const row = receipt("history", r);
    if (r.status === "SUPERSEDED") {
      row.append(action("回滚到此配置", async () => {
        if (!confirm(app + " · " + cap + " 从修订 " + revision + " 回滚到 v" + r.version + " #" + r.bindingRevision + "？")) return;
        await change("rollback", r.version, {targetBindingRevision:Number(r.bindingRevision), expectedCurrentRevision:revision});
      }, !allowed || !existing || !visible(r) || !validNumber(r.bindingRevision) || !known(r.version) ||
          !positive(r.revision) || r.revision >= revision));
    }
  }
  for (const d of deployments) {
    record($("models"), d.reference, d.provider + " · " + d.model,
      (d.local ? "本地" : "远程") + " · " + (d.ratesConfigured ? "已配置费率" : "费率未知"));
  }
  if (!deployments.length) $("models").textContent = "暂无获准部署";
  $("gate").className = allowed ? "" : "error";
  if (!allowed) {
    $("gate").textContent = "只读 · 历史不完整、当前配置不可核实或缺少授权。空回执不能证明首次开通。";
    return;
  }
  $("gate").textContent = first ? "本页已登记并启用该应用。请独立确认该能力从未开通。" :
    "以当前修订 " + revision + " 为准。提交将替换完整配置。";
  $("confirmLabel").textContent = first ? "确认是新应用首次开通，使用修订 0" : "已核对当前修订与完整的新提示词";
  for (const v of versions) $("versionId").add(new Option("v" + v.version + " · " + v.capabilityId, v.version));
  $("versionId").value = draft?.version ?? current?.version ?? "";
  for (const key of slots) {
    for (const d of deployments) $(key).add(new Option(d.reference + " · " + d.provider, d.reference));
    $(key).value = draft?.[key] ?? current?.[key] ?? "";
  }
  for (const key of limits) $(key).value = draft?.[key] ?? current?.[key] ?? "";
  $("prompt").value = draft?.systemPrompt ?? "";
  fields.disabled = false;
  submit("activate", async () => {
    const version = Number($("versionId").value);
    const body = {expectedRevision:revision, systemPrompt:$("prompt").value};
    for (const key of slots) body[key] = $(key).value;
    for (const key of limits) body[key] = $(key).valueAsNumber;
    if (!known(version) || !visible(body) || !$("confirm").checked || !body.systemPrompt.trim())
      return notice("请核对版本、部署和系统提示词。", true);
    if (!confirm(app + " · " + cap + " v" + version + " · 基于修订 " + revision + " 激活？")) return;
    await change("activate", version, body);
  });
  async function change(operation, version, body) {
    let result;
    try {
      result = await api(path + "/versions/" + version + "/" + operation, "POST", body);
    } catch (e) {
      if (e.status !== 409) throw e;
      seenBindings.add(path);
      await readBinding(operation === "activate" ? {...body, version} : null);
      notice("409 · 修订冲突，已重查部署与历史。请核对最新配置，未自动重试。", true);
      return;
    }
    seenBindings.add(path);
    if (result.status !== "ACTIVE" || result.revision !== revision + 1 || !positive(result.bindingRevision)) fail();
    await readBinding();
    notice(app + " · " + cap + " v" + version + (operation === "rollback" ? " 已回滚" : " 已激活") +
      " · 修订 " + result.revision + " · 版本内编号 " + result.bindingRevision + " · " + result.contractHash);
  }
}

async function lab(cap = "text-generation") {
  $("labCap").value = cap;
  const restart = () => {
    const next = $("labCap").value;
    view.replaceChildren($("lab").content.cloneNode(true));
    return lab(next);
  };
  $("labCap").onchange = $("another").onclick = () => perform(restart);
  const root = "apps/" + identity();
  const path = root + "/capabilities/" + cap;
  const keys = [...slots, ...limits];
  async function read() {
    const [snapshot, deployments] = await Promise.all([api(path + "/bindings"), api(root + "/deployments")]);
    const c = snapshot.current;
    const local = deployments.some(d => d.reference === "local-deterministic" && d.provider === "stub" && d.local === true);
    if (snapshot.historyComplete !== true || !Array.isArray(snapshot.history) ||
        c?.status !== "ACTIVE" || !positive(c.version) || !validNumber(c.bindingRevision) ||
        !positive(c.revision) || !/^[a-f0-9]{64}$/.test(c.contractHash) || !local ||
        !slots.every(k => c[k] === "local-deterministic") || !limits.every(k => positive(c[k]))) return null;
    return snapshot;
  }
  const active = (await read())?.current;
  if (!active) {
    $("system").disabled = true;
    return notice("只读 · 活动回执或历史不完整，或未获准使用本地桩。", true);
  }
  const {version, revision} = active;
  const base = cap + " v" + version + " · 活动修订 " + revision + " · 编号 " + active.bindingRevision;
  $("baseline").append(node("strong", base),
    node("code", active.textModel + " · 最多 " + active.maximumOutputTokens + " token · " + active.timeoutSeconds + " 秒"),
    node("code", active.contractHash));
  $("saveCandidate").disabled = false;
  const extract = cap === "structured-extraction";
  const example = extract ? "订单编号：PO-2047" : "为一笔订单生成简短确认语";
  $("sampleText").value = example;
  $("expected").value = extract ? "PO-2047" : "离线模型桩已收到请求：" + example;
  if (extract) $("expectLabel").textContent = "预期订单编号 · orderId";

  let candidate;
  async function verify() {
    const snapshot = await read();
    const same = snapshot && ["version","revision","bindingRevision","contractHash",...keys]
      .every(k => snapshot.current[k] === active[k]);
    if (!same || (candidate && !snapshot.history.some(r => r.status === "CANDIDATE" &&
        r.version === version && r.bindingRevision === String(candidate.bindingRevision) &&
        r.contractHash === candidate.contractHash))) {
      $("draft").querySelector("button").disabled = $("evaluate").disabled = true;
      $("another").hidden = false;
      $("phase").textContent = "需重查";
      notice("活动配置、候选或授权已变，无法核对。请重新读取后再编辑。", true);
      return false;
    }
    return true;
  }
  submit("draft", async () => {
    const systemPrompt = $("system").value;
    if (!systemPrompt.trim() || systemPrompt.length > 24000) return notice("请输入 1 至 24000 字的非空系统提示词。", true);
    if (candidate || !await verify()) return;
    const config = Object.fromEntries(keys.map(k => [k,active[k]]));
    candidate = await api(path + "/versions/" + version + "/candidates", "POST", {...config,systemPrompt});
    if (candidate.status !== "CANDIDATE" || !positive(candidate.bindingRevision) ||
        candidate.bindingRevision <= Number(active.bindingRevision) || candidate.revision !== revision + 1 ||
        !/^[a-f0-9]{64}$/.test(candidate.contractHash) || !keys.every(k => candidate[k] === active[k])) fail();
    $("system").readOnly = true;
    $("saveCandidate").hidden = true;
    $("candidateInfo").replaceChildren();
    record($("candidateInfo"), "候选 v" + version + " · 编号 " + candidate.bindingRevision,
      "CANDIDATE · 暂定修订 " + candidate.revision, candidate.contractHash);
    if (!await verify()) return;
    $("phase").textContent = "待评测";
    $("sample").hidden = $("another").hidden = false;
    notice("候选已创建，活动修订 " + revision + " 未变。请核对样本与预期。");
  });

  let started = false;
  submit("sample", async () => {
    const text = $("sampleText").value;
    const expected = $("expected").value;
    if (!text.trim() || !expected.trim()) return notice("样本和预期不能为空。", true);
    if (started || !candidate || !await verify()) return;
    started = true;
    $("sampleText").readOnly = $("expected").readOnly = true;
    $("evaluate").hidden = true;
    const input = extract ? {text,fields:[{name:"orderId",description:"订单编号",type:"string",required:true}]} : {text};
    const expectedOutput = extract ? {fields:{orderId:expected},validation:{valid:true,errors:[]}} : {text:expected};
    const datasetKey = "f04-" + crypto.randomUUID();
    const dataset = await api("evaluations/datasets","POST",{datasetKey,cases:[{input,expectedOutput,expectedOutcome:"COMPLETE"}]});
    if (dataset.datasetKey !== datasetKey || dataset.revision !== 1 || dataset.caseCount !== 1) fail();
    const request = {datasetKey,datasetRevision:dataset.revision,capabilityId:cap,version,
      bindingRevision:candidate.bindingRevision,minimumScore:1,timeoutSeconds:90};
    const run = await api("evaluations/runs","POST",request);
    const id = run.evaluationRunId;
    if (!/^[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/.test(id)) fail();
    const url = "evaluations/runs/" + id;
    record($("evaluation"),"202 · 样本契约校验通过",datasetKey + " · 版本 1","评测 ID " + id);
    const checkRun = r => {
      if (r.evaluationRunId !== id || r.totalCases !== 1 || r.contractHash !== candidate.contractHash ||
          !["datasetKey","datasetRevision","version","bindingRevision","capabilityId","minimumScore"]
            .every(k => r[k] === request[k])) fail();
    };
    checkRun(run);
    async function poll() {
      $("refreshEval").hidden = true;
      for (let i = 0; i < 16; i++) {
        const result = await api(url);
        checkRun(result);
        $("phase").textContent = result.status;
        if (!["QUEUED","RUNNING"].includes(result.status)) {
          const rows = await api(url + "/results");
          if (!await verify()) return;
          renderEvaluation(result, rows);
          notice("已复核活动修订 " + revision + "、编号和契约哈希均未变。");
          return;
        }
        await new Promise(resolve => setTimeout(resolve, 550));
      }
      $("refreshEval").hidden = false;
      notice("仍在评测，请刷新本次结果。费用待核对。");
    }
    $("refreshEval").onclick = () => perform(poll);
    await poll();
  });
}

function renderEvaluation(run, rows) {
  const done = run.status === "SUCCEEDED";
  if (!Array.isArray(rows) || rows.length > 1 ||
      (done && (rows.length !== 1 || run.passedCases + run.failedCases !== 1 || run.pendingUsage))) fail();
  const passed = done && run.eligible === true && run.passedCases === 1 && rows[0].status === "PASSED" &&
    run.weightedScore === 1 && rows[0].score === 1 && rows[0].validation?.valid === true &&
    rows[0].outcome === "COMPLETE" && rows[0].output != null;
  $("phase").textContent = passed ? "通过" : done ? "未达标" : "未完成";
  $("phase").className = "badge " + (passed ? "ok" : "bad");
  record($("cases"), done ? "得分 " + run.weightedScore + " / 1 · 通过 " + run.passedCases + " / 1" :
    "评测异常 · 费用待核对", run.status + " · " + (run.errorCode || "门槛 100%"));
  for (const row of rows) {
    const info = usageInfo(row);
    const output = v => v == null ? "未返回" : v.text ?? JSON.stringify(v.fields ?? v);
    const valid = row.validation?.valid;
    const check = valid === true ? "通过" : valid === false ? "未通过" : "未返回";
    record($("cases"), "样本 1 · " + row.status + " · " + (row.outcome ?? "无终态"),
      "实际 " + output(row.output), "预期 " + output(row.expectedOutput),
      "输出校验 " + check, ...(row.errorCode ? ["错误 " + row.errorCode] : []),
      "输入 " + info.input + " · 输出 " + info.output + " token（" + info.label + "）",
      "费用 " + info.cost);
    const detail = node("details");
    detail.append(node("summary","查看校验与评分明细"),
      node("code",JSON.stringify({validation:row.validation,assessment:row.assessment}, null, 2)));
    $("cases").append(detail);
  }
}

async function init() {
  const mode = await (await fetch("/mode")).json();
  $("mode").textContent = mode.replay ? "协议回放" : "隔离开发桩";
  if (mode.workflow) {
    const link = node("a", "订单流程", "manage");
    link.href = "/admin/workflows";
    $("mode").before(link);
  }
  if (!mode.admin || mode.replay) {
    $("identity").disabled = true;
    document.querySelectorAll("nav button").forEach(b => b.disabled = true);
    if (mode.k03) {
      notice("离线只读模式，仅开放合成数据复演。");
      const link = node("a", "查看模型路由与降级 →", "manage");
      link.href = "/admin/k03";
      const guide = node("details");
      guide.append(node("summary", "提示词对比与回滚 · 独立复演"),
        node("p", "请在已完成构建和浏览器依赖安装的仓库根目录执行下方命令。它会用独立空库打开专用窗口，关闭标签即可结束。"),
        node("code", "python3 -B dev/k04/replay.py --inspect"));
      $("notice").append(" ", link, guide);
      return;
    }
    if (mode.workflow) return notice("订单流程已单独开放。应用和能力管理未启用。");
    return notice("管理未开放。仅可从任务页查看示例目录。", true);
  }
  $("identity").onchange = () => perform(() => { reset(); return show(); });
  for (const b of document.querySelectorAll("nav button")) {
    b.onclick = () => perform(() => { page = b.dataset.page; return show(); });
  }
  await show();
}
window.addEventListener("pagehide", reset);
window.addEventListener("pageshow", e => { if (e.persisted) location.reload(); });
perform(init);
