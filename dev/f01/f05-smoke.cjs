// Run via dev/f07/replay.py against the disposable integrated server.
const {chromium} = require("playwright-core");
const assert = require("node:assert/strict");
const {mkdirSync,writeFileSync} = require("node:fs");
const out = process.argv[2] || "target/f05";
const root = "http://127.0.0.1:18772";
const app = root+"/api/v1/apps/product-a/";
const key = "orders-"+Date.now().toString(36);
const path = app+"knowledge/"+key+"/";
const admin = app+"admin/knowledge/"+key+"/";
const receipts = {space:key, upload:[], revisions:[], denied:[]};
mkdirSync(out,{recursive:true});

async function exercise(browser) {
  const p = await browser.newPage({viewport:{width:1320,height:990}});
  const errors = [];
  p.setDefaultTimeout(10000);
  p.on("pageerror",e=>errors.push(e.message));
  p.on("request",r=>{
    if (!r.url().startsWith(root+"/") || r.headers().authorization || r.headers().cookie) errors.push("unexpected request");
  });
  p.on("response",async r=>{
    if (r.url().includes("/upload-tasks") && r.ok()) {
      const {taskId,status,attempts,documentRevision} = await r.json();
      receipts.upload.push({http:r.status(),taskId,status,attempts,documentRevision});
    }
  });
  const ready = ()=>p.waitForSelector("#workspace:not([inert])");
  const click = async s=>{await p.click(s);await ready();};
  const fill = (id,text)=>p.fill("#"+id,text);
  const show = async name=>{
    await ready();
    assert(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    await p.screenshot({fullPage:true,path:out+"/"+name+".png"});
  };
  const result = ()=>p.innerText("#results");
  const ask = async (query,action="answers")=>{
    await fill("question",query);
    await click('[value="'+action+'"]');
  };
  const deny = async (response,status)=>{
    const r = await response;
    assert.equal(r.status(),status);
    assert.doesNotMatch(await r.text(),/星河|蓝莓/);
    receipts.denied.push(status);
  };
  try {
    await p.goto(root+"/knowledge");
    await ready();
    if (!await p.isVisible("#create")) await click("#newSpace");
    await fill("key",key);
    await fill("summary","订单服务 · 合成演练");
    await click("#create button");
    assert.equal(await p.inputValue("#space"),key);
    await fill("source","delivery");
    await fill("docTitle","配送服务说明");
    await p.selectOption("#kind","file");
    await p.setInputFiles("#file",{name:"delivery.txt",mimeType:"text/plain",
      buffer:Buffer.from("SYNTHETIC_F07_KB 本说明适用于星河门店。配送时效为三个工作日。节假日顺延。")});
    await click("#save");
    const id = await p.inputValue("#taskId");
    await click("#cancel");
    assert.match(await p.innerText("#progress"),/CANCELLED/);
    await show("cancel");
    await click("#retry");
    assert.equal(await p.inputValue("#taskId"),id);
    await show("queue");
    await p.waitForSelector("#progress:has-text('SUCCEEDED')");
    await show("uploaded");
    assert.match(await p.innerText("#docs"),/配送服务说明/);
    const docId = await p.innerText("#docs code");
    const acl = admin+"documents/"+docId+"/acl";
    const setAcl = async readers=>{
      const r = await p.request.put(acl,{headers:{Origin:root},data:{applicationWide:false,readers}});
      assert.equal(r.status(),204);
    };
    await ask("配送时效","search");
    assert.match(await result(),/星河/);
    await show("search");
    await ask("配送时效");
    assert.match(await result(),/三个工作日/);
    await show("answer");
    await click("#results button");
    assert.equal(await p.innerText("mark"),"配送时效为三个工作日。");
    assert.match(await result(),/星河/);
    await show("source");
    await p.setViewportSize({width:390,height:844});
    await p.locator("#results").evaluate(el=>el.scrollIntoView({block:"center"}));
    await p.waitForFunction(()=>document.documentElement.scrollWidth<=innerWidth);
    await p.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
    await p.screenshot({path:out+"/mobile.png"});
    await p.setViewportSize({width:390,height:1650});
    await p.evaluate(()=>scrollTo(0,0));
    await p.screenshot({path:out+"/mobile-page.png"});
    await p.setViewportSize({width:1320,height:990});
    await click("#docs button:first-of-type");
    await fill("content","蓝莓分店专用。配送时效为两个工作日。");
    await click("#save");
    assert.match(await p.innerText("#docs"),/修订 2/);
    await ask("配送时效");
    assert.match(await result(),/两个工作日/);
    await click('[data-panel="index"]');
    for (const [revision,expected] of [["2",null],["3","两个"]]) {
      await fill("revision",revision);
      await click("#index button");
      assert.equal(await p.innerText("#active"),"活动索引 #"+revision);
      await ask("配送时效");
      if (!expected) {
        // HybridRetrievalService joins on current_revision even in a superseded index.
        assert.match(await result(),/证据不足/);
        receipts.revisions.push({active:revision,outcome:"INSUFFICIENT_EVIDENCE"});
        await show("index-"+revision);
        continue;
      }
      assert((await result()).includes(expected+"工作日"));
      await click("#results button");
      receipts.revisions.push({active:revision,quote:await p.innerText("mark")});
      await show("index-"+revision);
    }
    await click("#docs button:last-of-type");
    await p.selectOption("#scope","none");
    await show("acl");
    await click("#acl button");
    assert.equal(await p.textContent("#results"),"");
    assert.equal(await p.locator("#docs code").count(),0);
    await ask("配送时效");
    assert.match(await result(),/证据不足/);
    await show("revoked");
    const deniedHits=p.waitForResponse(r=>r.url()===path+"search");
    await ask("配送时效","search");
    const reply=await deniedHits;
    assert.equal(reply.status(),200);
    assert.deepEqual(await reply.json(),[]);
    assert.match(await result(),/检索片段 · 0/);
    receipts.revokedSearchHits=0;
    await show("empty");
    await p.selectOption("#scope","list");
    await fill("readers","local-development:product-a");
    await click("#acl button");
    await ask("配送时效");
    await click("#results button");
    assert.match(await result(),/蓝莓/);
    await setAcl([]);
    await p.waitForSelector("#results:empty",{state:"attached"});
    await ready();
    assert.doesNotMatch(await p.innerText("body"),/蓝莓|两个工作日|配送服务说明/);
    await setAcl(["local-development:product-a"]);
    await click("#refresh");
    await ask("配送时效");
    await click("#results button");
    await p.route("**/answers", async route=>{
      const response = await route.fetch();
      await setAcl([]);
      await route.fulfill({response});
    }, {times:1});
    await ask("配送时效");
    assert.equal(await p.textContent("#results"),"");
    assert.doesNotMatch(await p.innerText("body"),/蓝莓|两个工作日|配送服务说明/);
    await setAcl(["local-development:product-a"]);
    await click("#refresh");
    await p.selectOption("#space",key);
    await ready();
    await ask("配送时效");
    await click("#results button");
    await p.selectOption("#identity","product-b");
    await ready();
    assert.doesNotMatch(await p.innerText("body"),/蓝莓|两个工作日|配送服务说明/);
    await show("product-b");
    const b = path.replace("product-a","product-b");
    await deny(p.request.get(b+"documents"),404);
    await deny(p.request.get(b+"upload-tasks/"+id),403);
    await deny(p.request.put(acl.replace("product-a","product-b"),{headers:{Origin:root},data:{applicationWide:true,readers:[]}}),403);
    await deny(p.request.put(acl,{headers:{Origin:"http://127.0.0.1:1"},data:{applicationWide:true,readers:[]}}),403);
    assert.deepEqual(errors,[]);
    assert.equal(new Set(receipts.upload.map(t=>t.taskId)).size,1);
    assert.equal(receipts.upload[0].http,202);
    writeFileSync(out+"/receipts.json",JSON.stringify(receipts,null,2)+"\n");
    console.log("PASS F05",key,id,docId);
  } catch (e) {
    console.error(errors,await p.innerText("body"));
    throw e;
  }
}
(async()=>{
  const browser = await chromium.launch({channel:"chrome",headless:true,args:["--disable-gpu"]});
  try { await exercise(browser); } finally { await browser.close(); }
})().catch(e=>{console.error(e);process.exitCode=1;});
