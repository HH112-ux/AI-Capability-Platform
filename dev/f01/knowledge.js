const $ = id => document.getElementById(id);
const value = id => $(id).value.trim();
const uuid = /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i;
const spaceKey = /^[a-zA-Z0-9][a-zA-Z0-9_-]{0,127}$/;
const panels = [...document.querySelectorAll("[data-panel]")];
let active, controller, poll, snapshot, checking = false, uploadKey;

function node(tag,text,style) {
  const item = document.createElement(tag);
  item.textContent = text;
  if (style) item.className = style;
  return item;
}
function button(label,action) {
  const b = node("button",label);
  b.type = "button";
  b.onclick = action;
  return b;
}
function notice(message="",error=false) {
  $("notice").hidden = !message;
  $("notice").textContent = message;
  $("notice").classList.toggle("error",error);
}
function tab(id) {
  for (const b of panels) {
    b.toggleAttribute("aria-current",b.dataset.panel === id);
    $(b.dataset.panel).hidden = b.dataset.panel !== id;
  }
}
function clearPreview() {
  $("results").replaceChildren();
  $("results").hidden = true;
}
function clearTask() {
  clearTimeout(poll);
  $("progress").replaceChildren();
  $("retry").hidden = $("cancel").hidden = true;
}
function reset() {
  clearTask();
  clearPreview();
  active = snapshot = uploadKey = null;
  $("docs").replaceChildren();
  $("count").textContent = $("description").textContent = $("active").textContent = "";
  $("view").hidden = true;
  $("space").replaceChildren();
  for (const f of document.forms) f.reset();
  $("create").hidden = true;
  $("kind").onchange();
  $("scope").onchange();
  tab("edit");
}

// Every action owns one context. A prior response must never render after a switch.
async function run(action,{wipe=false,background=false}={}) {
  controller?.abort();
  const current = controller = new AbortController();
  const app = value("identity");
  const key = value("space");
  let uploading = false;
  const request = async (path,body,manage=false,method=body ? "POST" : "GET") => {
    const headers = {};
    uploading = body instanceof FormData;
    if (uploading) headers["Idempotency-Key"] = uploadKey;
    else if (body) {
      headers["Content-Type"] = "application/json";
      body = JSON.stringify(body);
    }
    const response = await fetch("/api/v1/apps/"+app+(manage?"/admin":"")+"/knowledge/"+path,
      {method,body,headers,signal:AbortSignal.any([current.signal,AbortSignal.timeout(15000)]),
       cache:"no-store",credentials:"omit"});
    if (!response.ok) throw response.status;
    const data = response.status === 204 ? null : await response.json();
    current.signal.throwIfAborted();
    return data;
  };
  clearTimeout(poll);
  if (wipe) reset();
  if (!background) {
    clearPreview();
    notice();
  }
  $("workspace").inert = true;
  try {
    await action(request,key,current.signal);
  } catch (error) {
    if (current.signal.aborted) return;
    clearPreview();
    clearTask();
    if (uploading && (typeof error !== "number" || error >= 500)) {
      notice("上传回执不明。保持表单不变重新提交，可用原幂等键查询同一任务。",true);
      return;
    }
    if ([401,403,404].includes(error) || typeof error !== "number") reset();
    const messages = {400:"请检查输入和文件格式。",403:"当前身份无权操作。",404:"资源已不可见或不存在。",
      409:"状态已变化或标识冲突，请刷新后核对。",422:"请检查必填项和标识格式。"};
    notice((messages[error] || "请求未完成，请刷新核对写入结果。")+" 已清除旧预览。",true);
  } finally {
    if (controller === current) {
      $("workspace").inert = false;
      if (!$("cancel").hidden) poll = setTimeout(()=>taskAction(""),1200);
    }
  }
}

async function load(api,preferred) {
  const spaces = await api("spaces");
  const available = spaces.filter(s=>spaceKey.test(s.spaceKey));
  active = available.find(s=>s.spaceKey===preferred) || available[0];
  $("space").replaceChildren(...available.map(s=>new Option(s.spaceKey,s.spaceKey)));
  $("space").disabled = !active;
  $("subject").textContent = "当前主体 · local-development:"+value("identity");
  $("controls").hidden = $("newSpace").hidden = value("identity") !== "product-a";
  $("view").hidden = !active;
  if (!active) {
    $("active").textContent = "无可用空间";
    $("create").hidden = $("newSpace").hidden;
    return;
  }
  $("space").value = active.spaceKey;
  $("active").textContent = "活动索引 #"+active.activeIndexRevision;
  $("description").textContent = active.description;
  const docs = await api(active.spaceKey+"/documents");
  snapshot = JSON.stringify(docs);
  $("count").textContent = docs.length;
  $("docs").replaceChildren();
  if (!docs.length) $("docs").append(node("small","没有当前主体可读的文档。","pad"));
  for (const doc of docs) {
    const row = node("div","","row"), info = node("div","");
    info.append(node("strong",doc.title),node("small",doc.sourceKey+" · 修订 "+doc.revision),node("code",doc.documentId));
    row.append(info);
    if (!$("controls").hidden) row.append(button("新修订",()=>{
      $("edit").reset();
      $("kind").onchange();
      uploadKey = null;
      $("source").value = doc.sourceKey;
      $("docTitle").value = doc.title;
      $("restricted").checked = false;
      tab("edit");
      $("content").focus();
    }),button("权限",()=>{
      $("documentId").value = doc.documentId;
      tab("acl");
      $("scope").focus();
    }));
    $("docs").append(row);
  }
}

const refresh = () => run((api,key)=>load(api,key),{wipe:true});
$("identity").onchange = $("space").onchange = $("refresh").onclick = refresh;
$("newSpace").onclick = () => { $("create").hidden = !$("create").hidden; $("key").focus(); };
panels.forEach(b=>b.onclick=()=>tab(b.dataset.panel));
function submit(id,handler) {
  $(id).onsubmit = event=>{
    event.preventDefault();
    run((api,key)=>handler(api,key,event.submitter?.value));
  };
}
submit("create",async api=>{
  const s = await api("spaces",{spaceKey:value("key"),description:value("summary")},true);
  reset();
  await load(api,s.spaceKey);
  notice("空间已创建。");
});
$("kind").onchange = () => {
  const file = value("kind")==="file";
  $("textBox").hidden = $("file").required = file;
  $("fileBox").hidden = $("content").required = !file;
  $("save").textContent = file ? "提交上传任务" : "保存文本修订";
};
$("edit").oninput = ()=>{ uploadKey = null; };
submit("edit",async (api,key)=>{
  const sourceKey = value("source"), title = value("docTitle"), restricted = $("restricted").checked;
  if (!sourceKey || !title) throw 400;
  if (value("kind")==="file") {
    const file = $("file").files[0];
    if (!file?.size || file.size>1000000) throw 400;
    const body = new FormData();
    for (const [name,item] of Object.entries({sourceKey,title,restricted,file})) body.append(name,item);
    uploadKey ||= crypto.randomUUID();
    const task = await api(key+"/upload-tasks",body,true);
    $("edit").reset();
    $("kind").onchange();
    uploadKey = null;
    tab("tasks");
    await showTask(api,key,task);
    return;
  }
  if (!value("content")) throw 400;
  const doc = await api(key+"/documents?restricted="+restricted,{sourceKey,title,content:$("content").value},true);
  reset();
  await load(api,key);
  notice("已保存文档修订 "+doc.revision+" · "+doc.documentId);
});

async function showTask(api,key,task) {
  clearTask();
  $("taskId").value = task.taskId;
  const pending = ["QUEUED","RUNNING"].includes(task.status);
  const state = {QUEUED:"等待处理",RUNNING:"入库中",SUCCEEDED:"已入库",CANCELLED:"已取消",FAILED:"入库失败"};
  $("progress").append(node("strong",state[task.status]+" · "+task.status),
    node("small","处理尝试 "+task.attempts+" / "+task.maximumAttempts+(task.errorCode?" · "+task.errorCode:"")));
  $("cancel").hidden = !pending;
  $("retry").hidden = !["CANCELLED","FAILED"].includes(task.status);
  if (task.status==="SUCCEEDED") {
    clearPreview();
    await load(api,key);
    $("progress").append(node("code","修订 "+task.documentRevision+" · "+task.documentId));
  }
}
function taskAction(action) {
  return run(async (api,key)=>{
    const id = value("taskId");
    if (!uuid.test(id)) throw 400;
    const path = key+"/upload-tasks/"+id;
    const task = action ? await api(path+"/"+action,{},true) : await api(path);
    await showTask(api,key,task);
  },{background:!action});
}
$("taskId").oninput = clearTask;
$("tasks").onsubmit = e=>{e.preventDefault();taskAction("");};
$("cancel").onclick = ()=>taskAction("cancel");
$("retry").onclick = ()=>taskAction("retry");
$("scope").onchange = ()=>{
  $("readerBox").hidden = value("scope")!=="list";
  $("readers").required = !$("readerBox").hidden;
};
submit("acl",async (api,key)=>{
  const id = value("documentId"), scope = value("scope");
  const readers = scope==="list" ? value("readers").split("\n").map(s=>s.trim()).filter(Boolean) : [];
  if (!uuid.test(id) || (scope==="list" && !readers.length)) throw 400;
  await api(key+"/documents/"+id+"/acl",{applicationWide:scope==="all",readers},true,"PUT");
  reset();
  await load(api,key);
  tab("acl");
  $("documentId").value = id;
  notice("ACL 已替换，旧预览已清除。可见文档已重新查询。");
});
submit("index",async (api,key)=>{
  const expectedCurrentRevision = active.activeIndexRevision;
  const target = Number(value("revision"));
  if (!Number.isSafeInteger(target) || target<1) throw 400;
  await api(key+"/indexes/"+target+"/activate",{expectedCurrentRevision},true);
  reset();
  await load(api,key);
  tab("index");
  notice("索引切换已受理 · #"+expectedCurrentRevision+" → #"+target);
});

const result = $("results");
$("question").oninput = clearPreview;
const search = (api,key,query)=>api(key+"/search",{query,topK:5});
function locationText(c) {
  return c.title+" · 修订 "+c.documentRevision+" · 索引 #"+c.indexRevision+" · ["+c.startOffset+", "+c.endOffset+")";
}
// A delayed answer may have been computed before an external ACL or index change.
async function requireVisible(api,key,items) {
  const [spaces,docs] = await Promise.all([api("spaces"),api(key+"/documents")]);
  const space = spaces.find(s=>s.spaceKey===key);
  if (document.hidden || !space || items.some(item=>
      space.activeIndexRevision!==item.indexRevision ||
      !docs.some(doc=>doc.documentId===item.documentId && doc.revision===item.documentRevision))) throw 404;
}
function locate(query,citation) {
  run(async (api,key)=>{
    const hits = await search(api,key,query);
    const hit = hits.find(h=>["chunkId","documentId","documentRevision","indexRevision"].every(k=>h[k]===citation[k]));
    if (!hit) throw 404;
    await requireVisible(api,key,[hit]);
    const start = citation.startOffset-hit.startOffset, end = citation.endOffset-hit.startOffset;
    if (start<0 || end>hit.text.length || start>=end || hit.text.slice(start,end)!==citation.quote) throw 404;
    const article = node("article","");
    const p = node("p","");
    p.append(hit.text.slice(0,start),node("mark",hit.text.slice(start,end)),hit.text.slice(end));
    article.append(node("strong",locationText(citation)),p,node("small","来源 "+hit.sourceKey+" · UTF-16 偏移，右界不含"),
      node("code",hit.documentId));
    result.append(node("h2","引用原文 · 可见片段"),article);
    result.hidden = false;
    article.scrollIntoView({block:"nearest"});
  });
}
submit("ask",async (api,key,action)=>{
  const question = value("question");
  if (!question) throw 400;
  if (action==="search") {
    const hits = await search(api,key,question);
    await requireVisible(api,key,hits);
    result.append(node("h2","检索片段 · "+hits.length));
    for (const hit of hits) {
      const article = node("article","");
      article.append(node("strong",locationText(hit)),node("p",hit.text));
      result.append(article);
    }
  } else {
    const answer = await api(key+"/answers",{question,topK:5,localSelection:false});
    if (answer.outcome==="COMPLETE" && answer.citations?.length) {
      await requireVisible(api,key,answer.citations);
      result.append(node("h2","抽取答案"),node("p",answer.answer));
      for (const c of answer.citations) {
        result.append(button("["+c.number+"] 定位原文 · "+locationText(c),()=>locate(question,c)));
      }
    } else result.append(node("h2","可见证据不足，无法作答"));
  }
  result.hidden = false;
});

// No source cache. Recheck metadata without invoking search or inference on a timer.
async function recheck() {
  if (checking || !active || !snapshot || $("workspace").inert || document.hidden) return;
  const current = controller, key = active.spaceKey;
  checking = true;
  try {
    const base = "/api/v1/apps/"+value("identity")+"/knowledge/";
    const read = async path=>{
      const res = await fetch(base+path,{cache:"no-store",credentials:"omit",
        signal:AbortSignal.any([current.signal,AbortSignal.timeout(4000)])});
      if (!res.ok) throw res.status;
      return res.json();
    };
    const [spaces,docs] = await Promise.all([read("spaces"),read(key+"/documents")]);
    if (current!==controller) return;
    if (JSON.stringify(docs)!==snapshot || !spaces.some(s=>s.spaceKey===key && s.activeIndexRevision===active.activeIndexRevision)) {
      clearPreview();
      if (!$("cancel").hidden) {
        $("docs").replaceChildren();
        $("count").textContent = "待刷新";
        return;
      }
      await refresh();
      notice("可见文档或活动索引已变化，旧预览已清除。");
    }
  } catch {
    if (current===controller) {
      reset();
      notice("无法复核权限，已清空页面。请刷新。",true);
    }
  } finally { checking = false; }
}
setInterval(recheck,2500);
window.addEventListener("focus",recheck);
document.addEventListener("visibilitychange",()=>{
  if (document.hidden) clearPreview();
  else recheck();
});
window.addEventListener("pagehide",()=>{controller?.abort();reset();});
window.addEventListener("pageshow",e=>{if (e.persisted) refresh();});
refresh();
