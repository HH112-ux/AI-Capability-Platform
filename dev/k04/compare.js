"use strict";
const $ = id => document.getElementById(id);
const key = location.hash.slice(1);
history.replaceState(null, "", "/");
let state, selected = 1;
const percent = value => (100 * value).toFixed(1).replace(/\.0$/, "") + "%";
const statusName = {ACTIVE:"活动", SUPERSEDED:"历史", CANDIDATE:"候选"};

function item(tag, text, cls) {
  const node = document.createElement(tag);
  node.textContent = text;
  if (cls) node.className = cls;
  return node;
}

function cost(rows) {
  const currency = rows[0].usage?.currency;
  if (!currency || rows.some(({usage:u}) => u?.costStatus !== "ESTIMATED" ||
      u.currency !== currency || !Number.isSafeInteger(u.costMicrounits))) return "费用未知";
  return rows.reduce((sum,r) => sum + r.usage.costMicrounits, 0) + " μ" + currency;
}

function summary({binding:b, prompt, run, rows}, other, original) {
  const box = document.createElement("article");
  box.append(item("strong", (original ? "原版" : "对比版") + " · #" + b.bindingRevision + "　" + statusName[b.status]));
  const lines = other.prompt.split("\n");
  prompt.split("\n").forEach((line, i) => {
    box.append(item(line === lines[i] ? "p" : original ? "del" : "ins", line));
  });
  box.append(item("h3", percent(run.weightedScore) + "　" + cost(rows)),
    item("small", "通过 " + run.passedCases + "/" + run.totalCases + "　已复核 " +
      rows.filter(r => r.review).length + "/" + rows.length));
  return box;
}

function command(index, action) {
  return {index, action, revision:state.current.revision, run:state.versions[index].run.evaluationRunId};
}

function cell(index, ordinal) {
  const {rows, binding} = state.versions[index], row = rows[ordinal];
  const box = document.createElement("article");
  const passed = row.status === "PASSED";
  box.append(item("small", "#" + binding.bindingRevision + " · " + (passed ? "通过" : "未通过") +
    " " + percent(row.score), passed ? "ok" : "bad"),
    item("p", row.output?.text ?? row.errorCode ?? "无输出"), item("small", cost([row])));
  if (row.review) {
    const {verdict, reviewer, at, reason} = row.review;
    box.append(item("strong", verdict === "ACCEPT" ? "已认可" : "已驳回", verdict === "ACCEPT" ? "ok" : "bad"),
      item("p", reason), item("small", reviewer + " · " + new Date(at).toLocaleString("zh-CN")));
  } else if (row.output) {
    const open = item("button", "待复核", "secondary");
    open.onclick = () => {
      $("subject").textContent = "样本 " + row.ordinal + " · 绑定 #" + binding.bindingRevision;
      $("output").textContent = row.output.text;
      $("decision").reset();
      $("decision").onsubmit = event => {
        event.preventDefault();
        const reason = $("reason").value.trim();
        if (!reason) return $("reason").focus();
        $("review").close();
        load({...command(index,"review"), caseId:row.caseId, reason, verdict:$("verdict").value});
      };
      $("review").showModal();
    };
    box.append(open);
  } else box.append(item("small", "无法复核"));
  return box;
}

function render() {
  const {versions, current, samples, timeline} = state;
  const base = versions[0], candidate = versions[selected], {run} = candidate;
  $("choice").replaceChildren(...versions.slice(1).map((v,i) =>
    new Option("绑定 #" + v.binding.bindingRevision, i + 1, false, i + 1 === selected)));
  $("dataset").textContent = run.datasetKey + " · 第 " + run.datasetRevision + " 版 · " + samples.length + " 例";
  const restored = current.version === 1 && current.contractHash === base.binding.contractHash && base.binding.status === "SUPERSEDED";
  $("current").textContent = "活动修订 R" + current.revision + " · #" + current.bindingRevision +
    (restored ? " · 与原版 #" + base.binding.bindingRevision + " 哈希一致" : "");
  $("summary").replaceChildren(summary(base,candidate,true), summary(candidate,base,false));
  const active = candidate.binding.status === "ACTIVE";
  const ready = base.binding.status === "ACTIVE" && candidate.binding.status === "CANDIDATE" && run.eligible;
  $("gate").textContent = "晋级门槛 " + percent(run.minimumScore) + " · " +
    (run.eligible ? "达标" : "未达标") + "　质量变化 " +
    ((run.weightedScore - base.run.weightedScore) * 100).toFixed(1) + " 个百分点";
  const btn = $("action");
  btn.textContent = active ? "回滚至原版 #" + base.binding.bindingRevision :
    (base.binding.status === "ACTIVE" ? "晋级候选" : "已结束对比");
  btn.disabled = !active && !ready;
  btn.onclick = () => {
    if (confirm(btn.textContent + "？将更新隔离应用的活动绑定。"))
      load(command(selected, active ? "rollback" : "promote"));
  };
  $("rows").replaceChildren(...samples.map((s,i) => {
    const block = document.createElement("section"), pair = item("div", "", "pair");
    pair.append(cell(0,i), cell(selected,i));
    block.append(item("strong", "0" + (i + 1) + "　输入与期望 · " + s), pair);
    return block;
  }));
  $("trace").replaceChildren(...timeline.map(b => item("p", "R" + b.revision + " · v" + b.version +
    " · #" + b.bindingRevision + " · " + statusName[b.status] + " · " + b.activatedAt + " · " + b.contractHash)),
    ...versions.map(v => item("p", "#" + v.binding.bindingRevision + " · 评测 " + v.run.evaluationRunId +
      " · " + v.run.contractHash)));
  $("report").hidden = false;
}

async function load(data) {
  $("notice").textContent = "正在核对绑定与评测…";
  $("choice").disabled = $("reload").disabled = $("report").inert = true;
  try {
    const response = await fetch("/comparison", {method:data ? "POST" : "GET",
      headers:{Authorization:"Bearer " + key, "Content-Type":"application/json"}, body:JSON.stringify(data)});
    if (!response.ok) throw Error();
    state = await response.json();
    render();
    $("notice").textContent = data ? "操作完成，已重新读取服务端回执。" : "";
    $("choice").disabled = false;
  } catch {
    state = null;
    $("report").hidden = true;
    $("notice").textContent = "无法确认结果。请检查会话、权限与修订，重新读取后再操作。";
  } finally {
    $("reload").disabled = $("report").inert = false;
  }
}
$("choice").onchange = () => { selected = Number($("choice").value); render(); };
$("cancel").onclick = () => $("review").close();
$("reload").onclick = () => load();
load();
