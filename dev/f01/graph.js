import {canvas} from "./canvas.js";

const $ = id => document.getElementById(id);
const titles = {input:"合成文档",route:"判断文件类型",ocr:"OCR 识别",parse:"直接解析",
  analysis:"内容分析",fork:"并行扇出",summary:"生成摘要",keywords:"提取关键词",join:"汇合结果"};
const captions = {route:"匹配 / 默认",analysis:"接收选中结果",fork:"同时派发两路",summary:"文本生成",
  keywords:"结构化提取",join:"等待全部成功"};
const labels = {RUNNING:"执行中",QUEUED:"已排队",SUCCEEDED:"已完成",SKIPPED:"跳过",CANCELLED:"已取消",
  FAILED:"失败",TIMED_OUT:"超时",CANCEL_REQUESTED:"取消中"};
const template = [["input","route"],["route","ocr"],["route","parse"],["ocr","analysis"],["parse","analysis"],
  ["analysis","fork"],["fork","summary"],["fork","keywords"],["summary","join"],["keywords","join"]];
const allowed = (a,b) => template.some(([from,to]) => a===from && b===to);
const ids = () => Object.keys(titles);
const narrow = matchMedia("(max-width:790px)");
const width = 170, height = 84;
const viewport = $("viewport");
const model = {edges:structuredClone(template)};
const branches = id => model.edges.filter(([from]) => from===id).map(([,to]) => to);
const key = "w03.document.";
let generation=0;
let plan, workflowId, version, run, armed, focus, polling, busy=false, live=false;
function element(tag,text,style) {
  const el = document.createElement(tag);
  if (text) el.textContent = text;
  if (style) el.className = style;
  return el;
}
function notice(message="") {
  $("notice").hidden = !message;
  $("notice").textContent = message;
}
async function request(path,method="GET",body,token) {
  const headers = {"Content-Type":"application/json"};
  if (token) headers["Idempotency-Key"] = token;
  const response = await fetch("/w01"+path,{method,headers,body:JSON.stringify(body),
    credentials:"omit",redirect:"error",signal:AbortSignal.timeout(12000)});
  if (!response.ok) throw new Error("请求失败 · HTTP "+response.status+"，请核对版本、绑定和合成身份");
  return response.json();
}
async function perform(fn) {
  if (busy) return;
  busy=true;
  notice();
  validate();
  try { await fn(); }
  catch (error) { notice(error.message); }
  finally { busy=false; validate(); }
}
const layout = () => key+(narrow.matches?"phone":"desktop");
function remember() { sessionStorage.setItem(layout(),JSON.stringify(model.positions)); }
function restorePositions() {
  const saved = JSON.parse(sessionStorage.getItem(layout()) || "{}");
  const points = [[0,0],[1,0],[2,-1],[2,1],[3,0],[4,0],[5,-1],[5,1],[6,0]];
  model.positions = Object.fromEntries(ids().map((id,i) => {
    const [col,lane] = points[i];
    const pos = narrow.matches ? {x:lane*106,y:col*134} : {x:col*225,y:lane*99};
    return [id,saved[id] || pos];
  }));
}
function problem() {
  const wrong = model.edges.find(([a,b]) => !allowed(a,b));
  if (wrong) return "无效连线或回路 · "+wrong.map(id => titles[id]).join(" → ");
  const gap = template.find(([a,b]) => !branches(a).includes(b));
  if (gap) return "分支未闭合 · 请连接 "+gap.map(id => titles[id]).join(" → ");
}
function validate() {
  const error = problem();
  $("validation").textContent = armed ? "请选择下游输入端口" : error ||
    "✓ 扫描件 → "+titles[branches("route")[0]]+" · 文本 → "+titles[branches("route")[1]]+" · 并行两路汇合";
  $("validation").className = error ? "error" : "";
  $("revision").textContent = version ? "v"+version+" · 已发布" : "草稿";
  $("publish").disabled = !!(busy || !plan || live || error || version || armed);
  $("execute").disabled = !!(busy || live || error || !version || armed);
  const pending = sessionStorage.getItem(key+"pending");
  $("execute").textContent = pending ? "重试" : "执行";
  $("cancel").hidden = !live || !run;
  for (const id of ["clear","restore"]) $(id).disabled = busy || live;
  $("kind").disabled = busy || live || !!pending;
}
function edited() {
  if (live || busy) {
    model.edges = structuredClone(locked);
    notice("执行期间仅可调整布局");
  } else {
    version = run = null;
    sessionStorage.removeItem(key+"current");
    sessionStorage.removeItem(key+"pending");
    notice();
  }
  render();
}
let locked = structuredClone(template);
const {arm,connect,moveCard,fit,removeEdge} = canvas({
  model,viewport,narrow,width,height,ids,allowed,restorePositions,remember,render,validate,
  setArmed:id => armed=id,edited,inspect,notice
});
function inspect(id) {
  focus=id;
  $("inspector").hidden = !id;
  for (const card of viewport.querySelectorAll(".card")) card.classList.toggle("chosen",card.dataset.id===id);
  if (!id) return;
  $("heading").textContent=titles[id];
  const panel=$("config");
  panel.replaceChildren(element("small",caption(id)));
  if (id==="route") panel.append(element("p","第一条连线用于扫描件，第二条用于文本。断开后按目标顺序重新连接可改变选路。"));
  const step = plan?.steps.find(s => s.stepKey===id);
  if (step) panel.append(element("code",step.capabilityId+" · v1"),element("code",step.inputTemplate.text.$from));
  const state=run?.nodeStates[id];
  if (state?.runId) panel.append(element("code",state.runId),element("small","预留 "+state.reservation+" 微单位"));
  const value=run?.stepResults[id];
  if (value) panel.append(element("pre",JSON.stringify(value,null,2)));
  if (!live) model.edges.forEach(([a,b],index) => {
    if (id!==a && id!==b) return;
    const button=element("button","断开 "+titles[a]+" → "+titles[b],"link");
    button.onclick=()=>removeEdge(index);
    panel.append(button);
  });
}
function caption(id) {
  const status=$("card-"+id)?.dataset.state;
  const label=labels[status];
  if (id==="input") return $("kind").selectedOptions[0].text;
  if (["ocr","parse"].includes(id)) {
    const i=branches("route").indexOf(id);
    return (["扫描件","文本"][i] || "未连线")+(label ? " · "+label : "");
  }
  return label || captions[id];
}
function update() {
  $("state").textContent=run ? labels[run.status]+(run.errorCode ? " · "+run.errorCode : "") : "等待执行";
  for (const id of ids()) {
    const card=$("card-"+id);
    const states=run?.nodeStates;
    let status=states?.[id]?.status;
    if (id==="input" && run) status="SUCCEEDED";
    if (id==="fork" && states?.summary) status="SUCCEEDED";
    if (id==="route" && states?.ocr) status="SUCCEEDED";
    card.dataset.state=status || "";
    card.querySelector("small").textContent=caption(id);
  }
  $("evidence").hidden=!run;
  $("results").replaceChildren();
  if (run) {
    $("runId").textContent=run.workflowRunId;
    for (const id of ["summary","keywords"]) {
      const row=element("div",null,"record");
      const value=run.stepResults[id];
      row.append(element("strong",titles[id]),element("pre",value ? JSON.stringify(value,null,2) :
        labels[run.nodeStates[id]?.status] || "尚未派发"));
      $("results").append(row);
    }
  }
  inspect(focus);
  validate();
}
function render() {
  $("cards").replaceChildren();
  for (const id of ids()) {
    const card=element("div",null,"card"+(["route","fork","join"].includes(id) ? " control" : ""));
    card.id="card-"+id;
    card.dataset.id=id;
    card.style.width=width+"px";
    card.style.height=height+"px";
    card.tabIndex=0;
    card.onkeydown=e=>{ if (e.target===card && e.key==="Enter") inspect(id); };
    const title=element("button",titles[id],"node-title");
    title.onclick=e=>{ if (!e.detail) inspect(id); };
    card.append(title,element("small"));
    for (const side of ["in","out"]) {
      const out=side==="out";
      if (id===(out ? "join" : "input")) continue;
      const port=element("button",null,"port "+side);
      port.id=side+"-"+id;
      port.dataset.id=id;
      port.setAttribute("aria-label",titles[id]+(out?"输出":"输入"));
      port.onclick=e=>{ if (!out) connect(id); else if (!e.detail) arm(armed===id?null:id); };
      card.append(port);
    }
    $("cards").append(card);
    moveCard(id);
  }
  arm(null);
  update();
}
function compile() {
  const result=structuredClone(plan);
  const [route,,join]=result.graph.stages;
  route.branches=branches("route");
  join.branches=branches("fork");
  const byKey=new Map(result.steps.map(step=>[step.stepKey,step]));
  result.steps=result.graph.stages.flatMap(s=>s.branches.map(k=>byKey.get(k)));
  return result;
}
function save() {
  sessionStorage.setItem(key+"current",JSON.stringify({workflowId,version,edges:model.edges,kind:$("kind").value,id:run?.workflowRunId}));
}
async function refresh(id) {
  clearTimeout(polling);
  const epoch=++generation;
  const path="/workflows/runs/"+id;
  try {
    const next=await request(path);
    if (generation!==epoch) return;
    if (next.workflowVersion!==version || next.workflowKey!==plan.workflowKey) throw new Error("版本不匹配");
    notice();
    run=next;
    live=["QUEUED","RUNNING"].includes(run.status);
    update();
    const audit=await request(path+"/audit");
    if (generation!==epoch || run!==next) return;
    $("trail").replaceChildren(...audit.map(a=>element("small",
      [a.action,a.detail.stepKey,a.detail.status,a.detail.reservation,a.detail.reserved].filter(v=>v!=null).join(" · "))));
  } catch(error) {
    if (generation===epoch) notice(error.message);
  }
  if (generation===epoch && live && run?.workflowRunId===id) polling=setTimeout(()=>refresh(id),200);
}
$("restore").onclick=()=>{ model.edges=structuredClone(template);sessionStorage.removeItem(layout());restorePositions();edited();fit(); };
$("clear").onclick=()=>{ model.edges=[];edited(); };
$("close").onclick=()=>inspect(null);
$("kind").onchange=()=>{ run=null; save(); update(); };
$("publish").onclick=()=>perform(async()=>{
  locked=structuredClone(model.edges);
  const saved=await request("/admin/workflows","POST",compile());
  workflowId=saved.workflowId;
  version=saved.version;
  save();
});
$("execute").onclick=()=>perform(async()=>{
  locked=structuredClone(model.edges);
  const token=sessionStorage.getItem(key+"pending") || crypto.randomUUID();
  sessionStorage.setItem(key+"pending",token);
  run=await request("/workflows/document-flow/versions/"+version+"/runs","POST",
    {input:{kind:$("kind").value,text:"keyword: Platform"}},token);
  sessionStorage.removeItem(key+"pending");
  live=true;
  save();
  $("trail").replaceChildren();
  await refresh(run.workflowRunId);
});
$("cancel").onclick=()=>perform(async()=>{
  ++generation;
  clearTimeout(polling);
  try { await request("/workflows/runs/"+run.workflowRunId,"DELETE"); }
  finally { await refresh(run.workflowRunId); }
});
restorePositions();
render();
fit();
perform(async()=>{
  plan=await (await fetch("/graph.json")).json();
  const current=JSON.parse(sessionStorage.getItem(key+"current") || "null");
  if (!current?.version) return;
  const saved=await request("/workflows/document-flow/versions/"+current.version);
  if (saved.workflowId!==current.workflowId) {
    sessionStorage.removeItem(key+"pending");
    sessionStorage.removeItem(key+"current");
    throw new Error("本地数据库已重建，请重新发布");
  }
  workflowId=saved.workflowId;
  model.edges=current.edges;
  if (problem() || JSON.stringify(saved.graph.stages.map(s=>s.branches))!==JSON.stringify(compile().graph.stages.map(s=>s.branches))) {
    throw new Error("版本已变化，请恢复示例并重新发布");
  }
  version=current.version;
  locked=structuredClone(model.edges);
  $("kind").value=current.kind;
  render();
  if (current.id) { live=true; run={workflowRunId:current.id}; await refresh(current.id); }
});
