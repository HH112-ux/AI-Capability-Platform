// Project browser test, local F01/F02 server and isolated P01 stub only.
const assert = require("node:assert/strict");
const {mkdirSync} = require("node:fs");
const {chromium} = require("playwright-core");

async function exercise(browser) {
  const port = Number(process.argv[2] || 18262);
  const out = process.argv[3] || "target/f02-evidence";
  mkdirSync(out, {recursive:true});
  const page = await browser.newPage({viewport:{width:1440, height:940}});
  page.setDefaultTimeout(9500);
  const root = "http://127.0.0.1:" + port;
  const api = "/api/v1/apps/product-a/runs/";
  const posts = [], cursors = [], errors = [];
  page.on("pageerror", e => errors.push(e.message));
  page.on("request", r => {
    if (r.method() === "POST") posts.push(r);
    if (r.url().endsWith("/events")) cursors.push([r.url(), r.headers()["last-event-id"]]);
    if (r.headers().authorization || r.headers().cookie) errors.push("unexpected credentials");
  });
  async function screen(name, width = 1440) {
    await page.setViewportSize({width, height:940});
    assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await page.evaluate(() => scrollTo(0,0));
    await page.screenshot({path:out + "/" + name + ".png",fullPage:true});
  }
  const run = async id => (await page.request.get(root + api + id)).json();
  async function submit() {
    const count = posts.length;
    const response = page.waitForResponse(r => r.request().method() === "POST");
    await page.evaluate(() => {
      document.getElementById("editor").requestSubmit();
      document.getElementById("editor").requestSubmit();
    });
    const r = await response;
    assert.equal(r.status(),202);
    assert.equal(posts.length, count + 1);
    assert(await page.isDisabled("#submit"));
    return (await r.json()).runId;
  }
  await page.goto(root);
  await page.waitForSelector("#schema:enabled");
  const replay = process.argv.includes("--replay");
  assert.match(await page.innerText("#mode"), replay ? /协议回放/ : /本机 API/);
  await page.selectOption("#capability","structured-extraction");
  await page.click("#example");
  await page.fill(".field:nth-child(2) .name","orderId");
  assert(await page.isDisabled("#submit"));
  assert.match(await page.innerText("#fieldHint"),/重复/);
  await page.click("#example");
  await page.waitForSelector("#submit:enabled");
  // Start just after a completed run so the isolated worker has time to poll again.
  if (!replay) {
    await page.fill("#prompt","订单编号：PO-2047\n实付金额：128.50\n备注：合成");
    const complete = await submit();
    await page.waitForSelector(".proof mark");
    assert.equal((await run(complete)).outcome,"COMPLETE");
    console.log({complete});
    await page.click("#example");
    posts.length = 0;
  }
  const cancelled = await submit();
  const response = page.waitForResponse(r => r.request().method() === "DELETE");
  await page.click(".cancel");
  const result = await (await response).json();
  assert.equal(result.run.runId,cancelled);
  assert.equal(result.cancelRequested,true);
  await page.waitForSelector("#state :text('已取消')");
  assert.equal((await run(cancelled)).status,"CANCELLED");
  await screen("cancelled");
  console.log({cancelled});
  await page.fill("#prompt","订单编号：PO-2049\n实付金额：128.50");
  const id = await submit();
  if (replay) {
    await page.waitForSelector(".proof mark");
    assert.match(await page.innerText("#detail"), /续读待验/);
    assert.match(await page.innerText("#detail"), /PO-2049/);
    assert.equal((await run(id)).outcome,"PARTIAL");
    assert.deepEqual(errors,[]);
    console.log({replay:id,transport:"poll"});
    return;
  }
  await page.waitForSelector(".monitor :text('事件 #1')");
  await page.click(".monitor :text('暂停接收')");
  await screen("paused");
  await page.click(".monitor :text('继续接收')");
  await page.waitForSelector("#state :text('已完成'), #state :text('失败')");
  const final = await run(id);
  console.log({id,status:final.status,outcome:final.outcome,events:final.lastEventId,cursors:cursors.filter(([url])=>url.includes(id)).map(x=>x[1])});
  assert.equal(final.status,"SUCCEEDED");
  assert.deepEqual(final.usage.calls.map(c=>c.provider),["stub"]);
  assert.deepEqual(cursors.filter(([url])=>url.includes(id)).map(x=>x[1]),["0","1"]);
  assert.match(await page.innerText("#detail"),/从 #1 续读/);
  assert.equal(await page.locator(".proof mark").count(),2);
  assert.match(await page.innerText("#detail"),/未找到/);
  await screen("evidence");
  await screen("mobile",390);
  await page.setViewportSize({width:1440,height:940});
  await page.fill("#prompt","改写后不应替换原始证据");
  await page.locator(".locate").first().click();
  assert.match(await page.innerText("#modalBody mark"),/PO-2049/);
  await page.click("#dismiss");
  const retry = page.waitForResponse(r => r.request().method() === "POST");
  await page.click("#retry");
  assert.equal((await (await retry).json()).runId,id);
  assert.equal(posts[1].headers()["idempotency-key"],posts[2].headers()["idempotency-key"]);
  assert.equal(posts[1].postData(),posts[2].postData());
  assert.equal((await run(id)).usage.calls.length,1);
  await page.waitForSelector(".proof");
  await page.route("**/events",r=>r.abort(),{times:1});
  await page.fill("#prompt","订单编号：PO-2050\n实付金额：128.50");
  const fallback = await submit();
  await page.waitForSelector("#detail :text('续读待验')");
  await page.waitForSelector(".proof");
  assert.match(await page.innerText("#detail"),/PO-2050/);
  assert.equal((await run(fallback)).usage.calls.length,1);
  await screen("polling");
  await page.fill("#prompt","订单编号：PO-2048\n订单金额：128.50");
  await page.fill(".field:nth-child(2) .description","订单金额");
  const failed = await submit();
  await page.waitForSelector("#detail :text('OUTPUT_INVALID')");
  assert.equal(await page.locator(".proof").count(),0);
  await screen("invalid");
  await page.reload();
  await page.fill("#runId",id);
  await page.click("#lookup button.plain");
  await page.waitForSelector(".proof mark");
  assert.equal(await page.locator(".locate").count(),0);
  await page.selectOption("#application","product-b");
  await page.fill("#runId",id);
  await page.click("#lookup button.plain");
  await page.waitForSelector("#detail :text('404')");
  assert.doesNotMatch(await page.innerText("body"),/PO-2049/);
  assert.equal(posts.length,5);
  assert.deepEqual(errors,[]);
  console.log({fallback,failed,posts:posts.length,attempts:final.usage.calls.length,crossApp:404});
}
(async()=>{
  const browser = await chromium.launch({channel:"chrome",headless:true});
  try { await exercise(browser); } finally { await browser.close(); }
})();
