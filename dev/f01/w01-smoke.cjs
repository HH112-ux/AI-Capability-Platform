// Same local Chrome / Playwright setup as phase2/navigation.cjs.
const {chromium} = require("playwright-core");
const {spawn} = require("node:child_process");
const {once} = require("node:events");
const {mkdirSync,readFileSync} = require("node:fs");
const assert = require("node:assert/strict");

// Optional W02-only checks. Tokens stay in the Node process, outside Playwright.
async function checkRoles(file, proposal, port) {
  assert(/^[1-9]\d{0,4}$/.test(port) && Number(port) <= 65535);
  async function check(role,path,status,data) {
    const token = JSON.parse(readFileSync(file,"utf8"))[role];
    assert(token);
    const response = await fetch("http://127.0.0.1:"+port+"/api/v1/apps/product-a"+path, {
      method:data ? "POST" : "GET",redirect:"error",signal:AbortSignal.timeout(10000),
      headers:{Authorization:"Bearer "+token,"Content-Type":"application/json"},
      body:JSON.stringify(data)
    });
    await response.body?.cancel();
    assert.equal(response.status,status,role+" "+path);
  }
  await check("author","/capabilities",200);
  for (const role of ["reviewer","outsider"]) await check(role,"/capabilities",403);
  const path = "/tools/proposals/"+proposal.proposalId+"/decisions";
  for (const role of ["author","outsider"])
    await check(role,path,403,{decision:"APPROVED",requestHash:proposal.requestHash});
  console.log("PASS bindings author 200, reviewer/outsider 403; author/outsider approval 403");
}

async function exercise(browser,root,mode) {
  const dir = "target/w01/"+mode;
  mkdirSync(dir,{recursive:true});
  const page = await browser.newPage({hasTouch:true,viewport:{width:1360,height:970}});
  page.setDefaultTimeout(8000);
  const errors = [], outgoing = [], decisions = [];
  page.on("pageerror",e => errors.push(e.message));
  page.on("request",req => {
    if (!req.url().startsWith(root) || req.headers().authorization) outgoing.push(req.method());
    if (req.url().endsWith("/decisions")) decisions.push(req.postDataJSON());
  });
  const at = id => page.locator("#"+id);
  const live = mode === "api";
  const api = async (path,data,status=200,headers={}) => {
    const response = await page.request.fetch(root+"w01"+path,{method:data?"POST":"GET",
      headers:{Origin:new URL(root).origin,...headers}, data, maxRedirects:0});
    assert.equal(response.status(),status,path);
    return response.json();
  };
  const click = id => at(id).click();
  const wait = text => page.getByText(text,{exact:true}).first().waitFor({timeout:30000});
  async function shot(name) {
    assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),name + " overflow");
    await page.screenshot({path:dir+"/"+name+".png",fullPage:true});
  }
  async function start() {
    await click("execute");
    await at("approve").waitFor({timeout:30000});
    assert.match(await at("results").innerText(),/A12345/);
    assert.match(await at("reviewer").innerText(),/w02-reviewer/);
  }
  try {
    await page.goto(root);
    await page.locator('a[href="/admin"]').click();
    await page.locator('a[href="/admin/workflows"]').click();
    await at("workspace").waitFor();
    assert.match(await at("mode").innerText(),live ? /W02 本机接口/ : /未连接 API/);
    const chain = ["input","extract","approval","draft","output"];
    const tapWire = async (a,b) => { await at("out-"+a).tap(); await at("in-"+b).tap(); };
    const blocked = async reason => {
      assert.match(await at("validation").innerText(),reason);
      assert(await at("publish").isDisabled() && await at("execute").isDisabled());
    };
    const center = async id => {
      const b = await at(id).boundingBox();
      return [b.x+b.width/2,b.y+b.height/2];
    };
    async function drag(id,dx,dy) {
      const [x,mid] = await center(id);
      const y = mid+(id==="viewport" ? 130 : 0);
      await page.mouse.move(x,y);
      await page.mouse.down();
      await page.mouse.move(x+dx,y+dy,{steps:8});
      if (id==="card-approval") await shot("dragging");
      await page.mouse.up();
    }
    await click("newFlow");
    const box = await at("viewport").boundingBox();
    for (const [id,fraction] of [["extract",.29],["draft",.71]]) {
      await at("add-"+id).dragTo(at("viewport"),{targetPosition:{x:box.width*fraction,y:box.height*.32}});
    }
    await blocked(/断链/);
    const before = await center("card-input");
    await drag("viewport",22,14);
    assert(Math.abs((await center("card-input"))[0]-before[0]-22)<1);
    await click("plus");
    await click("minus");
    const zoom = await at("scale").innerText();
    await page.mouse.move(...await center("viewport"));
    await page.mouse.wheel(0,-120);
    await page.waitForFunction(previous => document.getElementById("scale").textContent!==previous,zoom);
    await click("reset");
    assert.equal(await at("scale").innerText(),"100%");
    await click("fit");
    const old = await center("card-approval");
    await drag("card-approval",-34,62);
    assert(Math.abs((await center("card-approval"))[1]-old[1]-62)<1);
    const moved = await at("card-approval").evaluate(el=>el.style.transform);
    await page.reload();
    await at("card-approval").waitFor();
    assert.equal(await at("card-approval").evaluate(el=>el.style.transform),moved);
    for (let i=1;i<chain.length;i++) {
      const from = await center("out-"+chain[i-1]);
      const to = await center("in-"+chain[i]);
      await page.mouse.move(...from);
      await page.mouse.down();
      await page.mouse.move(...to,{steps:10});
      if (i===4) await shot("connecting");
      await page.mouse.up();
    }
    assert.equal(await page.locator(".hit").count(),4);
    await tapWire("extract","draft");
    await blocked(/顺序错误/);
    await shot("topology-error");
    await page.mouse.click(...await center("edge-extract-draft"));
    await tapWire("draft","extract");
    await blocked(/成环/);
    await click("card-draft");
    await page.getByText("断开 生成答复草稿 → 提取订单字段").click();
    await at("map-draft").selectOption("");
    await blocked(/映射缺失/);
    await at("map-draft").selectOption("steps.extract.fields.missing");
    await blocked(/映射无效/);
    await shot("mapping-error");
    await at("map-draft").selectOption("steps.extract.fields.orderId");
    await click("card-approval");
    await at("note").fill("核对订单号与提取结果一致后，再批准生成草稿。");
    await shot("inspector");
    await click("close");
    const publish = live && page.waitForRequest("**/w01/admin/workflows");
    await click("publish");
    await page.locator("#execute:enabled").waitFor();
    if (live) {
      const spec = (await publish).postDataJSON();
      const version = await api("/workflows/order-draft/versions/"+await at("versions").inputValue());
      for (const name of ["inputSchema","outputSchema"]) {
        assert.equal(version[name].$schema,"https://json-schema.org/draft/2020-12/schema");
        assert.deepEqual(version[name],JSON.parse(spec[name]));
      }
      spec.steps[1].inputTemplate.text.$from="steps.extract.fields.missing";
      await api("/admin/workflows",spec,400);
      await api("/workflows/order-draft/versions/"+version.version+"/runs",{input:{text:""}},422,
        {"Idempotency-Key":crypto.randomUUID()});
      console.log("PASS schemas 2020-12, invalid mapping 400, empty text 422");
    }
    const firstVersion = await at("versions").inputValue();
    await shot("editor");
    await page.reload();
    await page.locator("#execute:enabled").waitFor();
    assert.equal(await at("card-approval").evaluate(el=>el.style.transform),moved);
    await click("card-input");
    await page.getByText("断开 触发输入 → 提取订单字段").click();
    await blocked(/断链/);
    await at("versions").selectOption(firstVersion);
    await page.locator("#execute:enabled").waitFor();
    const launch = live && page.waitForRequest("**/versions/*/runs");
    await start();
    const id = await at("runId").innerText();
    const runPath = "/workflows/runs/"+await at("runs").inputValue();
    await page.reload();
    await at("approve").waitFor();
    assert.equal(await at("runId").innerText(),id);
    assert.match(await at("reviewer").innerText(),/核对订单号/);
    await shot("paused");
    let decisionPath;
    if (live) {
      const original = await launch;
      const duplicate = await api(new URL(original.url()).pathname.slice(4),original.postDataJSON(),202,
        {"Idempotency-Key":original.headers()["idempotency-key"]});
      assert.equal(duplicate.workflowRunId,await at("runs").inputValue());
      const run = await api(runPath);
      assert.equal(run.status,"WAITING_APPROVAL");
      const path = "/tools/proposals/"+run.currentProposalId;
      const proposal = await api(path);
      assert.deepEqual(proposal.input,{text:"A12345"});
      decisionPath = path+"/decisions";
      if (process.argv[3]) await checkRoles(process.argv[3],proposal,process.argv[4] ?? "18082");
      // Alter only the outbound digest. The refusal comes from W02.
      await page.route("**/decisions",route => route.continue({
        postData:JSON.stringify({decision:"APPROVED",requestHash:"0".repeat(64)})
      }),{times:1});
      await click("approve");
      await page.locator("#notice.error").waitFor();
      assert.match(await at("notice").innerText(),/HTTP 409/);
      await shot("digest-conflict");
      await click("refresh");
      await at("approve").waitFor();
      decisions.length = 0;
    }
    await click("approve");
    await wait("已完成");
    await page.locator("#results .record pre").nth(1).waitFor();
    assert.match(await at("total").innerText(),/2 个子任务/);
    assert.match(await at("trail").innerText(),/w02-reviewer/);
    assert.match(await at("total").innerText(),/费用合计 未知/);
    if (live) {
      const receipt = await api(decisionPath,decisions[0]);
      assert.equal(receipt.decidedBy,"w02-reviewer");
      assert.equal(receipt.status,"APPROVED");
      const children = await api(runPath+"/children");
      assert.deepEqual(children.map(c=>c.stepKey),["extract","draft"]);
      const audit = await api(runPath+"/audit");
      assert.equal(audit.filter(a=>a.action==="WORKFLOW_STEP_APPROVED").length,1);
      assert.equal(audit.filter(a=>a.action==="WORKFLOW_CHILD_STARTED").length,2);
      const draft = children[1].output.text;
      assert.match(draft,process.argv[5] === "draft" ? /模拟答复草稿 · 未发送/ : /离线模型桩已收到请求：A12345/);
      assert.match(draft,/A12345/);
      assert((await page.locator("#results .record").nth(1).innerText()).includes(JSON.stringify(draft)));
      for (const [i,c] of children.entries()) {
        const u = c.usage;
        assert(u.costStatus === "UNKNOWN" && u.costMicrounits === 0);
        if (process.argv[5] !== "draft") assert(u.estimated);
        const label = u.estimated ? "估算" : "已确认";
        assert((await page.locator("#results .record").nth(i).innerText()).includes(
          "模拟用量 · 输入 "+u.inputTokens+" / 输出 "+u.outputTokens+" tokens · "+label+" · 费用 未知"));
      }
      console.log("PASS digest 409, duplicate approval, 1 decision / 2 children, simulated tokens",
        children.map(c=>[c.usage.inputTokens,c.usage.outputTokens]),"unknown cost",id);
    }
    await shot("approved");
    await click("design");
    await click("card-draft");
    assert.match(await at("config").innerText(),/tokens/);
    assert.match(await at("config").innerText(),/w02-reviewer/);
    await shot("node-audit");
    await click("close");
    await page.setViewportSize({width:390,height:844});
    await click("design");
    await at("newFlow").tap();
    await at("add-extract").tap();
    await at("add-draft").tap();
    for (let i=1;i<chain.length;i++) await tapWire(chain[i-1],chain[i]);
    await at("card-extract").tap();
    await at("map-extract").selectOption("");
    await blocked(/映射缺失/);
    await at("map-extract").selectOption("input.text");
    await shot("mobile-config");
    await at("close").tap();
    await click("publish");
    await page.locator("#execute:enabled").waitFor();
    await shot("mobile-editor");
    await start();
    await shot("mobile-paused");
    await click("reject");
    await wait("失败");
    await page.reload();
    await wait("失败");
    assert.match(await at("checkpoint").innerText(),/APPROVAL_REJECTED/);
    assert.match(await at("total").innerText(),/1 个子任务/);
    assert.match(await at("trail").innerText(),/w02-reviewer/);
    await shot("mobile-rejected");
    await click("design");
    await start();
    await click("cancel");
    await wait("已取消");
    await page.reload();
    await wait("已取消");
    assert.match(await at("total").innerText(),/1 个子任务/);
    await shot("mobile-cancelled");
    await at("runs").selectOption({index:2});
    await wait("已完成");
    assert.equal(await at("runId").innerText(),id);
    assert.match(await at("total").innerText(),/2 个子任务/);
    await click("design");
    assert.notEqual(await at("versions").inputValue(),firstVersion);
    await at("versions").selectOption(firstVersion);
    await page.locator("#execute:enabled").waitFor();
    assert.equal(await at("versions").inputValue(),firstVersion);
    assert.deepEqual(errors,[]);
    assert.deepEqual(outgoing,[]);
    if (mode === "api") {
      assert.deepEqual(decisions.map(d=>d.decision),["APPROVED","REJECTED"]);
      assert(decisions.every(d=>Object.keys(d).length===2 && /^[a-f0-9]{64}$/.test(d.requestHash)));
    }
    console.log("PASS",mode,"drag, mapping, publish, refresh, approve, usage, audit, reject, cancel, history, widths");
  } catch (e) {
    await page.screenshot({path:dir+"/failure.png",fullPage:true});
    console.error("UI:",await at("validation").innerText(),await at("notice").textContent().catch(()=>""), errors);
    throw e;
  } finally { await page.close(); }
}

(async () => {
  const port = process.argv[2];
  if (port) assert(/^\d{1,5}$/.test(port));
  assert(["echo","draft"].includes(process.argv[5] ?? "echo"));
  const browser = await chromium.launch({channel:"chrome"});
  let server;
  try {
    if (port) return await exercise(browser,"http://127.0.0.1:"+port+"/","api");
    server = spawn("python3",["-B","dev/f01.py","--port","0","--w01"]);
    const [line] = await once(server.stdout,"data");
    await exercise(browser,line.toString().match(/http:\/\/127\.0\.0\.1:\d+\//)[0],"fixture");
  } finally { server?.kill(); await browser.close(); }
})();
