import {usageInfo} from "./usage.js";
const $ = id => document.getElementById(id);
const example = "为一笔订单生成简短确认语";
const uuid = /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i;
const states = {
  QUEUED: ["排队中", "busy"], RUNNING: ["运行中", "busy"], SUCCEEDED: ["已完成", "ok"],
  FAILED: ["失败", "bad"], CANCELLED: ["已取消", ""], TIMED_OUT: ["已超时", "bad"]
};
const guidance = {
  400: "请检查输入内容和请求格式。",
  401: "身份已失效，请核对本机开发身份。",
  403: "没有访问权限，请核对应用和授权范围。",
  404: "记录不存在或当前应用无权查看。请核对应用和 ID。",
  409: "幂等键与请求参数冲突。请用原键重试原请求，或修改输入后使用新键。",
  422: "输入不符合契约，请检查原文、字段或用户输入长度和输入规范。",
  429: "已达到预算或并发限制，请核对额度后再试。",
  502: "无法连接本机 API，请检查隔离开发桩。"
};

function node(tag, cls, ...children) {
  const el = document.createElement(tag);
  el.className = cls;
  el.append(...children);
  return el;
}

function icon(id) {
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  const use = document.createElementNS(svg.namespaceURI, "use");
  use.setAttribute("href", "#" + id);
  svg.append(use);
  return svg;
}

function button(name, action, cls = "link") {
  const el = node("button", cls, name);
  el.type = "button";
  el.onclick = action;
  return el;
}

let toastTimer;
function notify(message) {
  $("toast").textContent = message;
  $("toast").hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $("toast").hidden = true, 2000);
}

function copy(label, value) {
  const el = button(icon("copy"), async () => {
    try {
      await navigator.clipboard.writeText(value);
      notify(label + "已复制");
    } catch {
      notify("复制失败，请手动选择文字");
    }
  }, "plain copy");
  el.title = "复制" + label;
  el.setAttribute("aria-label", el.title);
  return el;
}

function modal(title, ...children) {
  $("modalTitle").textContent = title;
  $("modalBody").replaceChildren(...children);
  $("modal").showModal();
}
$("dismiss").onclick = () => $("modal").close();
$("helpBtn").onclick = () => modal("使用说明",
  node("p", "", "此页仅供隔离开发，请使用合成数据。协议回放保存在本机服务内存，使用合成哈希和用量。接入 P01 后以本机 API 回执为准。"),
  node("p", "", "选择应用、能力和版本，核对输入规范后提交。提取桩按标签匹配，证据位置从 0 起算，不含结束位置。"),
  node("p", "", "同一页面中相同参数请用原键重试。暂停接收不会取消任务，续读使用最后收到的事件序号。若未收到回执，原键重试会重发上次请求的原始参数。修改输入后沿用已受理的键会返回 409。切换应用、版本或刷新页面会清空重试信息。"),
  node("p", "", "点击近期任务或输入完整 Run ID 可重新查询。用量仅对应单次任务，估算费用不代表实际账单。"));

function errorAt(id, error, again) {
  const element = $(id);
  element.hidden = !error;
  element.replaceChildren();
  if (error) {
    element.append(error.message);
    if (again) element.append(button("重新加载", again));
  }
}

async function request(path, post, cancel = false) {
  let response;
  try {
    response = await fetch(path, {
      credentials: "omit", redirect: "error", signal: AbortSignal.timeout(12000),
      ...(cancel && {method:"DELETE"}),
      ...(post && { method: "POST", headers: {"Content-Type": "application/json", "Idempotency-Key": post.key},
        body: JSON.stringify({mode: "ASYNC", input: post.input}) })
    });
  } catch {
    throw new Error("网络中断或请求超时。请检查本机服务。" + (post ? "受理状态未知，请原键重试。" : ""));
  }
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    const code = /^[A-Z][A-Z_0-9]{1,64}$/.test(data?.code) ? " " + data.code : "";
    throw new Error("HTTP " + response.status + code + " · " +
      (guidance[response.status] || "服务暂不可用，请稍后重试。") +
      (post && response.status >= 500 ? "如未收到回执，请原键重试。" : ""));
  }
  if (!data || (post && (response.status !== 202 || !uuid.test(data.runId)))) {
    throw new Error("响应与 R3 契约不符。" + (post ? "受理状态未知，请原键重试。" : ""));
  }
  return data;
}

// Each app selection owns its requests. A late response must never update a new selection.
let context;
const extraction = "structured-extraction";
const names = {"text-generation": "文本生成", [extraction]: "结构化提取"};
const sampleFields = [
  {name:"orderId", description:"订单编号", type:"string", required:true},
  {name:"amount", description:"实付金额", type:"number", required:true},
  {name:"note", description:"备注", type:"string"}
];

function addField(field = {}) {
  const row = node("div", "field");
  function input(key, title, max) {
    const el = node("input", key);
    el.placeholder = title;
    el.setAttribute("aria-label", title);
    el.value = field[key] ?? "";
    el.maxLength = max;
    return el;
  }
  const type = node("select", "type");
  type.setAttribute("aria-label", "字段类型");
  for (const [key, label] of Object.entries({string:"文本", number:"数字", integer:"整数", boolean:"布尔"}))
    type.add(new Option(label, key));
  type.value = field.type || "string";
  const required = node("input", "required");
  required.type = "checkbox";
  required.checked = !!field.required;
  const remove = button("移除", () => { row.remove(); fields(); });
  row.append(input("name", "字段名", 64), input("description", "字段说明", 500),
    type, node("label", "", required, "必填"), remove);
  $("fields").append(row);
  return row;
}

function formInput() {
  const input = {text: $("prompt").value};
  if ($("capability").value === extraction) {
    input.fields = Array.from($("fields").children, row => ({
      name: row.querySelector(".name").value.trim(),
      description: row.querySelector(".description").value.trim(),
      type: row.querySelector(".type").value,
      required: row.querySelector(".required").checked
    }));
  }
  return input;
}

function fieldError(rows) {
  if (!rows) return "";
  if (!rows.length) return "请添加至少一个字段。";
  if (rows.some(f => !/^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(f.name)))
    return "字段名以英文字母开头，限英文字母、数字和下划线，最多 64 位。";
  if (new Set(rows.map(f => f.name)).size !== rows.length) return "字段名重复，请修改。";
  return rows.some(f => !f.description) ? "请填写每个字段的说明。" : "";
}

function selectCapability() {
  const key = $("capability").value;
  const extract = key === extraction;
  $("version").replaceChildren();
  for (const c of context.catalog.filter(c => c.capabilityId === key))
    $("version").add(new Option("v" + c.version, c.version));
  $("title").textContent = names[key];
  document.title = names[key] + " · AI 能力平台";
  $("promptLabel").textContent = extract ? "原文" : "用户输入";
  $("submitLabel").textContent = extract ? "开始提取" : "开始生成";
  $("prompt").placeholder = extract ? "粘贴含字段标注的合成原文…" : "描述希望生成的内容，仅填写合成数据…";
  $("prompt").value = "";
  $("extraction").hidden = !extract;
  $("fields").replaceChildren();
  if (extract) addField();
  loadVersion(context);
}
$("capability").onchange = selectCapability;
$("fields").oninput = () => { errorAt("submitError"); fields(); };
$("addField").onclick = () => { addField().firstChild.focus(); fields(); };

function evidence(run) {
  const rows = run.validation?.fieldEvidence;
  const values = run.output?.fields;
  if (!Array.isArray(rows) || !rows.length || !values)
    return node("div", "output danger", "缺少字段证据，无法核对结果。");
  const found = rows.filter(r => r.status === "FOUND");
  const box = node("div", "output evidence",
    node("div", "line", node("strong", "", run.outcome === "PARTIAL" ? "原文证据 · 部分提取" : "原文证据"), node("small", "", found.length + " / " + rows.length + " 项有依据")));
  const original = context.sources.get(run.runId);
  for (const item of rows) {
    const {field, status, startOffset:start, endOffset:end, text} = item;
    const has = status === "FOUND" && typeof text === "string" && Number.isInteger(start) &&
      Number.isInteger(end) && start >= 0 && end > start && values[field] != null;
    const row = node("div", "proof", node("div", "line", node("code", "", field),
      node("strong", has ? "" : "muted", has ? String(values[field]) : item.required ? "必填项缺失" : "未找到")));
    if (has) {
      row.append(node("div", "excerpt", node("mark", "", text), node("small", "", "位置 [" + start + ", " + end + ")")));
      if (original?.slice(start, end) === text) row.append(button("定位原文", () =>
        modal("原文 · " + field, node("pre", "", original.slice(0, start), node("mark", "", text), original.slice(end))),
        "link locate"));
    }
    box.append(row);
  }
  if (run.outcome === "INSUFFICIENT_EVIDENCE") box.append(node("p", "danger", "必填字段证据不足，请核对原文。"));
  return box;
}


function fields() {
  const {contract, last, sending} = context;
  const input = formInput();
  const {text} = input;
  const issue = fieldError(input.fields);
  $("fieldHint").textContent = issue;
  $("fieldCount").textContent = (input.fields?.length ?? 0) + " / 50";
  $("addField").disabled = input.fields?.length >= 50;
  const same = last && JSON.stringify(last.input) === JSON.stringify(input);
  const length = Array.from(text).length;
  const spec = contract?.inputSchema.properties.text;
  const maximum = Math.min(spec?.maxLength ?? Infinity, contract?.maximumInputCharacters ?? Infinity);
  const invalid = !!issue || !text.trim() || length < (spec?.minLength ?? 1) || length > maximum;
  $("counter").textContent = length.toLocaleString() + (contract ? " / " + maximum.toLocaleString() : "");
  $("counter").classList.toggle("danger", length > maximum);
  $("prompt").setAttribute("aria-invalid", String(length > maximum));
  $("submit").disabled = !contract || invalid || sending || !!same;
  $("retry").disabled = !last || sending;
  $("reuse").disabled = invalid || sending;
  $("changed").hidden = !last?.runId || same;
  $("schema").disabled = !contract;
  $("version").disabled = sending || !$("version").options.length;
  $("capability").disabled = sending || !$("capability").options.length;
  $("application").disabled = sending;
}

async function loadVersion(ctx) {
  const version = $("version").value;
  const ticket = ++ctx.versionRequest;
  ctx.contract = ctx.last = null;
  $("hash").replaceChildren();
  errorAt("catalogError");
  errorAt("submitError");
  fields();
  try {
    const c = await request(ctx.root + "/capabilities/" + $("capability").value + "/versions/" + version);
    if (context !== ctx || ctx.versionRequest !== ticket) return;
    const spec = c.inputSchema?.properties?.text;
    if (c.capabilityId !== $("capability").value || (c.capabilityId === extraction && !c.inputSchema.properties.fields) || c.version !== Number(version) ||
        spec?.type !== "string" || !c.contractHash || !c.maximumInputCharacters) {
      throw new Error("此版本的输入契约与表单不匹配。");
    }
    ctx.contract = c;
    const hash = node("code", "", c.contractHash.slice(0, 10) + "…" + c.contractHash.slice(-6));
    hash.title = c.contractHash;
    $("hash").append("契约哈希 ", hash, copy("契约哈希", c.contractHash));
    fields();
  } catch (e) {
    if (context === ctx && ctx.versionRequest === ticket) errorAt("catalogError", e, () => switchApp());
  }
}

$("schema").onclick = () => {
  const c = context.contract;
  modal("输入规范 · " + c.capabilityId + " v" + c.version,
    node("p", "", "input.text 为必填字符串，最多 " + c.maximumInputCharacters.toLocaleString() + " 个字符。"),
    node("pre", "", JSON.stringify(c.inputSchema, null, 2)),
    node("h3", "", "契约哈希 ", copy("契约哈希", c.contractHash)), node("code", "", c.contractHash));
};

async function switchApp() {
  context?.stop?.();
  $("title").textContent = "文本生成";
  document.title = "文本生成 · AI 能力平台";
  $("promptLabel").textContent = "用户输入";
  $("submitLabel").textContent = "开始生成";
  $("prompt").placeholder = "描述希望生成的内容，仅填写合成数据…";
  $("fields").replaceChildren();
  $("extraction").hidden = true;
  $("modal").close();
  $("modalBody").replaceChildren();
  const ctx = context = { root: "/api/v1/apps/" + $("application").value, versionRequest: 0,
    listRequest: 0, detailRequest: 0, runs: [], sending: false, sources: new Map(), cursors: new Map() };
  for (const id of ["version", "capability", "hash", "list", "state"]) $(id).replaceChildren();
  for (const id of ["catalogError", "submitError", "listError"]) errorAt(id);
  $("prompt").value = $("runId").value = "";
  $("detail").replaceChildren(node("p", "empty", icon("result"), "提交任务或从近期任务中查看结果"));
  fields();
  refresh(ctx, true);
  try {
    const list = await request(ctx.root + "/capabilities");
    if (context !== ctx) return;
    ctx.catalog = list.sort((a, b) => a.version - b.version);
    for (const [id, label] of Object.entries(names))
      if (list.some(c => c.capabilityId === id)) $("capability").add(new Option(label + " · " + id, id));
    if (!$("capability").options.length) throw new Error("当前应用暂无可用能力。");
    selectCapability();
  } catch (e) {
    if (context === ctx) errorAt("catalogError", e, () => switchApp());
  }
}

$("application").onchange = switchApp;
$("version").onchange = () => loadVersion(context);
$("prompt").oninput = () => { errorAt("submitError"); fields(); };
$("example").onclick = () => {
  if ($("capability").value === extraction) {
    $("prompt").value = "订单编号：PO-2048\n实付金额：128.50";
    $("fields").replaceChildren();
    sampleFields.forEach(addField);
  } else $("prompt").value = example;
  $("prompt").oninput();
  $("prompt").focus();
};

async function submit(action) {
  const ctx = context;
  if (ctx.sending || !ctx.contract) return;
  if (action === "new" && $("submit").disabled) return;
  if (action === "new") ctx.last = {key: crypto.randomUUID(), input: formInput()};
  const post = action === "reuse" ? {...ctx.last, input: formInput()} : ctx.last;
  ctx.sending = true;
  fields();
  errorAt("submitError");
  try {
    const path = ctx.root + "/capabilities/" + ctx.contract.capabilityId + "/versions/" + ctx.contract.version + "/runs";
    const receipt = await request(path, post);
    if (ctx !== context) return;
    if (post.runId && post.runId !== receipt.runId) throw new Error("重试返回了不同的 Run ID，请停止提交并核查。");
    post.runId = receipt.runId;
    ctx.last = post;
    if (post.input.fields) {
      ctx.sources.set(receipt.runId, post.input.text);
      if (ctx.sources.size > 20) ctx.sources.delete(ctx.sources.keys().next().value);
    }
    selectRun(receipt.runId, receipt);
    refresh(ctx);
    if (action === "retry") notify("已用原键重试，收到 202 回执");
  } catch (e) {
    if (ctx === context) errorAt("submitError", e);
  } finally {
    ctx.sending = false;
    if (ctx === context) fields();
  }
}
$("editor").onsubmit = e => { e.preventDefault(); submit("new"); };
$("retry").onclick = () => submit("retry");
$("reuse").onclick = () => submit("reuse");

function badge(status) {
  const [label, cls] = states[status] ?? ["未知", ""];
  return node("span", "badge " + cls, label);
}

function renderRun(run, receiptOnly = false) {
  const {runId, status, validation, usage, output, bindingRevision} = run;
  $("state").replaceChildren();
  if (context.last?.runId === runId) {
    const key = context.last.key;
    $("state").append(button("202 已受理", () => modal("异步回执",
      node("p", "", "HTTP 202 · ASYNC"), node("h3", "", "Run ID"), node("code", "", runId),
      node("h3", "", "幂等键"), node("code", "", key))));
  }
  $("state").append(badge(status));
  const body = $("detail");
  body.replaceChildren(node("div", "runid", node("small", "", "Run ID"), node("code", "", runId), copy("Run ID", runId)));
  // A retry can return a terminal status in the 202 without any output or usage.
  if (receiptOnly) {
    body.append(node("p", "empty", "正在查询任务详情…"));
    return;
  }
  const pending = ["QUEUED", "RUNNING"].includes(status);
  const valid = validation?.valid;
  if (pending) {
    const progress = node("progress", "");
    progress.max = 100;
    if (run.progressPercent != null) progress.value = run.progressPercent;
    body.append(node("div", "output waiting", status === "QUEUED" ? "等待执行" : "正在执行，完成后自动更新", progress));
  } else if (status === "CANCELLED") {
    body.append(node("div", "output", "任务已取消。请以用量回执为准。"));
  } else if (status === "SUCCEEDED" && run.capabilityId === extraction) {
    body.append(evidence(run));
  } else if (status === "SUCCEEDED" && valid !== false && output != null) {
    const text = typeof output.text === "string" ? output.text : JSON.stringify(output, null, 2);
    body.append(node("div", "output", node("div", "line", node("small", "", "输出内容"), copy("输出内容", text)),
      node("div", "answer", text)));
  } else {
    const reason = run.errorCode || (valid === false ? "校验未通过" : "没有可用输出");
    const hint = run.errorCode === "OUTPUT_INVALID" ? "输出未通过校验，请检查字段类型、标签和原文依据。"
      : run.errorCode === "EXTERNAL_OUTCOME_UNKNOWN" ? "外部结果未知，请核对回执，避免重复提交。"
      : status === "TIMED_OUT" ? "任务超时，请核对用量及服务状态。" : "请核对输入和任务状态。";
    body.append(node("div", "output", node("strong", "danger", reason), node("p", "", hint)));
  }
  const check = valid === true ? node("span", "valid", icon("check"), "通过") : valid === false ? "未通过" : "—";
  const summary = node("div", "summary", node("span", "", "输出校验 ", check),
    node("span", "", "绑定修订 ", node("b", "", String(bindingRevision ?? "—"))));
  const info = usageInfo(run);
  if (run.contractHash) summary.append(button("任务快照", () => modal("任务快照",
    node("p", "", run.capabilityId + " v" + run.capabilityVersion + " · 绑定修订 " + bindingRevision),
    node("h3", "", "契约哈希"), node("code", "", run.contractHash),
    node("h3", "", "输出校验"), node("pre", "", JSON.stringify(validation ?? null, null, 2)),
    node("h3", "", "用量与费用"),
    node("p", "", "输入 " + info.input + " · 输出 " + info.output + " token（" + info.label + "） · 费用 " + info.cost),
    node("p", "", "模型调用次数 " + (usage?.providerAttempts ?? "—") + " · 结果 " + (run.outcome || run.errorCode || status)))));
  body.append(summary, node("div", "meter", node("div", "line",
    node("strong", "", "Token 用量", node("small", "", info.label)), node("small", "", "费用 " + info.cost)),
    node("div", "counts", node("span", "", "输入 ", node("b", "", info.input)),
      node("span", "", "输出 ", node("b", "", info.output)), node("code", "", usage?.model || ""))));
}

// Only commit an event cursor once a complete SSE frame has arrived.
async function streamRun(path, cursor, signal, consume) {
  const res = await fetch(path + "/events", {
    credentials:"omit", redirect:"error", signal,
    headers: {Accept:"text/event-stream", "Last-Event-ID":String(cursor)}
  });
  if (!res.ok || !res.headers.get("content-type")?.startsWith("text/event-stream"))
    throw new Error("事件连接不可用");
  let buffer = "";
  for await (const chunk of res.body.pipeThrough(new TextDecoderStream())) {
    buffer += chunk;
    const frames = buffer.split(/\r?\n\r?\n/);
    buffer = frames.pop();
    for (const frame of frames) {
      const lines = frame.split(/\r?\n/);
      const read = key => lines.filter(l => l.startsWith(key + ":"))
        .map(l => l.slice(key.length + 1).trimStart()).join("\n");
      const type = read("event");
      if (!type) continue;
      const data = JSON.parse(read("data"));
      if (type === "snapshot") return data;
      const next = Number(read("id"));
      if (!Number.isSafeInteger(next) || next <= 0) throw new Error("事件序号无效");
      if (next <= cursor) continue;
      if (next !== cursor + 1) throw new Error("事件不连续");
      cursor = next;
      consume(cursor, type, data);
    }
  }
  throw new Error("事件流中断");
}

function selectRun(id, receipt, move = true) {
  const ctx = context;
  ctx.stop?.();
  const ticket = ++ctx.detailRequest;
  const active = () => context === ctx && ticket === ctx.detailRequest;
  const path = ctx.root + "/runs/" + id;
  let controller, timer, paused = false, cancelling = false, done = false;
  let cursor = ctx.cursors.get(id) ?? 0;
  let transport = "";
  ctx.stop = () => { controller?.abort(); clearTimeout(timer); };
  ctx.selected = id;
  renderList();
  $("state").replaceChildren();
  $("detail").replaceChildren(node("p", "empty", "正在查询任务…"));
  if (receipt) renderRun(receipt, true);
  if (move) $("details").focus();

  const note = node("small", "channel");
  const problem = node("div", "alert");
  problem.hidden = true;
  const cancel = button("取消任务", async () => {
    if (!active() || done || cancelling) return;
    cancelling = cancel.disabled = true;
    cancel.textContent = "正在取消…";
    try {
      const result = await request(path, null, true);
      if (!active() || done) return;
      check(result.run);
      paused = false;
      ctx.stop();
      if (pending(result.run)) {
        cancel.textContent = result.cancelRequested ? "已申请取消" : "未接受取消";
        fallback();
      } else show(result.run);
    } catch (e) {
      if (!active() || done) return;
      cancelling = cancel.disabled = false;
      cancel.textContent = "取消任务";
      problem.hidden = false;
      problem.textContent = "取消未确认，请重新查询。 " + e.message;
      fallback();
    }
  }, "cancel");
  const pause = button("暂停接收", () => {
    if (!active() || done) return;
    paused = !paused;
    ctx.stop();
    pause.textContent = paused ? "继续接收" : "暂停接收";
    if (paused) note.textContent = "接收已暂停 · 事件 #" + cursor + " · 任务仍在执行";
    else watch();
  });
  const controls = node("div", "monitor", note, pause, cancel);
  const pending = run => ["QUEUED","RUNNING"].includes(run.status);
  function check(run) {
    if (run?.runId !== id || !Object.hasOwn(states, run.status)) throw new Error("回执不一致，请重新查询。");
  }
  function show(run) {
    check(run);
    done = !pending(run);
    renderRun(run);
    ctx.latest = run;
    ctx.runs = ctx.runs.map(r => r.runId === id ? run : r);
    renderList();
    if (!done) {
      $("detail").querySelector(".waiting").append(controls, problem);
    } else {
      ctx.stop();
      if (transport) $("detail").querySelector(".runid").after(node("small", "channel", transport));
    }
  }
  async function poll(initial = false) {
    if (!active() || done) return;
    try {
      const run = await request(path);
      if (!active() || done) return;
      show(run);
      if (done) return;
      if (initial) watch();
      else timer = setTimeout(poll, 900);
    } catch (e) {
      if (!active() || done) return;
      ctx.stop();
      $("state").replaceChildren();
      $("detail").replaceChildren(node("div", "alert", e.message, button("重新查询", () => selectRun(id))));
      if (ctx.last?.runId === id) $("detail").prepend(node("div", "runid", "202 已受理 ", node("code", "", id), copy("Run ID", id)));
    }
  }
  function fallback() {
    ctx.stop();
    transport = note.textContent = "已改为轮询同一任务 · SSE 续读待验";
    pause.hidden = true;
    poll();
  }
  async function watch(retries = 0) {
    controller = new AbortController();
    const signal = controller.signal;
    const from = cursor;
    const label = from ? "SSE 从 #" + from + " 续读" : "SSE 实时进度";
    note.textContent = label;
    try {
      const run = await streamRun(path, from, AbortSignal.any([signal, AbortSignal.timeout(15000)]),
        (seq, type, data) => {
          if (!active() || signal.aborted) return;
          cursor = seq;
          ctx.cursors.set(id, seq);
          if (type === "started" || type === "progress") {
            $("state").lastChild.replaceWith(badge("RUNNING"));
            const waiting = $("detail").querySelector(".waiting");
            waiting.firstChild.textContent = "正在执行，完成后自动更新";
            if (Number.isFinite(data.percent)) waiting.querySelector("progress").value = data.percent;
          }
          note.textContent = label + " · 事件 #" + seq + (data.percent != null ? " · " + data.percent + "%" : "");
        });
      if (!active() || signal.aborted) return;
      if (pending(run) || run.lastEventId !== cursor) throw new Error("终态序号不一致");
      transport = label + " · 已接收至 #" + cursor;
      show(run);
    } catch {
      if (!active() || signal.aborted || paused) return;
      if (!retries && cursor) {
        note.textContent = "连接中断，正在续读…";
        timer = setTimeout(() => watch(1), 350);
      } else fallback();
    }
  }
  if (receipt && pending(receipt)) {
    show(receipt);
    watch();
  } else poll(true);
}


function renderList() {
  const {runs, selected} = context;
  const list = $("list");
  if (!runs.length) return list.replaceChildren(node("p", "empty", "当前应用暂无任务"));
  const header = node("div", "row headings", ...["Run ID", "能力版本", "状态", "Token（输入 / 输出）", "提交时间", ""]
    .map(label => node("span", "", label)));
  list.replaceChildren(header);
  for (const run of runs) {
    const row = button(node("code", "", run.runId), () => selectRun(run.runId), "row");
    row.setAttribute("aria-current", String(selected === run.runId));
    const u = usageInfo(run);
    const date = new Date(run.createdAt);
    const when = date.toLocaleString("sv-SE").slice(5);
    row.append(node("span", "cap", run.capabilityId + " v" + run.capabilityVersion), badge(run.status),
      node("span", "tokens", u.input + " / " + u.output, node("small", "", u.label)),
      node("time", "", when), icon("arrow"));
    list.append(row);
  }
}

async function refresh(ctx, initial = false) {
  const ticket = ++ctx.listRequest;
  const current = () => ctx === context && ticket === ctx.listRequest;
  errorAt("listError");
  try {
    const runs = await request(ctx.root + "/runs?limit=20");
    if (!current()) return;
    // A list request started before the final poll can still contain a queued snapshot.
    ctx.runs = runs.map(r => r.runId === ctx.latest?.runId && ctx.latest.completedAt &&
      !r.completedAt ? ctx.latest : r);
    renderList();
    if (initial && !ctx.selected && runs.length) selectRun(runs[0].runId, null, false);
  } catch (e) {
    if (!current()) return;
    ctx.runs = [];
    $("list").replaceChildren();
    errorAt("listError", e, () => refresh(ctx));
  }
}
$("refreshBtn").onclick = () => refresh(context);
$("lookup").onsubmit = e => {
  e.preventDefault();
  const id = $("runId").value.trim().toLowerCase();
  if (!uuid.test(id)) return errorAt("listError", new Error("请输入完整的 Run ID。"));
  errorAt("listError");
  selectRun(id);
};

try {
  const mode = await request("/mode");
  $("mode").textContent = mode.replay ? "隔离开发桩 · 协议回放" : "隔离开发桩 · 本机 API";
  $("mode").classList.add(mode.replay ? "replay" : "ok");
  switchApp();
} catch (e) {
  errorAt("catalogError", e, () => location.reload());
}
