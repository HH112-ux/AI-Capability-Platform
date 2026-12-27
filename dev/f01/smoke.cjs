// Optional browser check. Only point this at the local F01 service and synthetic data.
const assert = require("node:assert/strict");
const { mkdirSync } = require("node:fs");
const { chromium } = require("playwright-core");

async function exercise(browser) {
  const port = Number(process.argv[2] || 18080);
  const out = process.argv[3] || "target/f01-evidence";
  mkdirSync(out, {recursive: true});
  const page = await browser.newPage({viewport: {width: 1440, height: 900}});
  page.setDefaultTimeout(6000);
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  page.on("request", req => {
    if (req.headers().authorization || req.headers().cookie) errors.push("unexpected credentials");
  });
  const screen = async name => {
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
    const viewport = page.viewportSize();
    const height = await page.evaluate(() => document.documentElement.scrollHeight);
    if (!await page.isVisible("#modal")) await page.setViewportSize({...viewport, height});
    await page.evaluate(() => window.scrollTo(0, 0));
    await page.screenshot({path: out + "/" + name + ".png"});
    await page.setViewportSize(viewport);
  };
  async function action(selector, method, suffix, status) {
    const [response] = await Promise.all([
      page.waitForResponse(r => r.request().method() === method && r.url().endsWith(suffix)),
      page.click(selector)
    ]);
    assert.equal(response.status(), status);
    return response;
  }
  try {
    await page.goto("http://127.0.0.1:" + port);
    await page.waitForSelector("#schema:enabled");
    const mode = await page.innerText("#mode");
    assert.match(mode, /^隔离开发桩 · (本机 API|协议回放)$/);
    if (process.argv.includes("--require-api")) assert(mode.includes("本机 API"));
    assert.equal(await page.inputValue("#application"), "product-a");
    assert.equal(await page.inputValue("#capability"), "text-generation");
    assert.equal(await page.inputValue("#version"), "1");
    assert(await page.isDisabled("#submit"));
    await page.click("#schema");
    assert.match(await page.innerText("#modalBody"), /48000/);
    const hash = await page.innerText("#modalBody code");
    assert.match(hash, /^[0-9a-f]{64}$/);
    await screen("contract");
    await page.click("#dismiss");
    const path = "/api/v1/apps/product-a/capabilities/text-generation/versions/1/runs";
    const key = req => req.request().headers()["idempotency-key"];
    // Lose the response after the server accepts the request. Editing the form
    // must not change what the dedicated retry sends.
    let lost;
    if (process.argv.includes("--drop-response")) {
      await page.route("**" + path, async route => {
        const accepted = await route.fetch();
        assert.equal(accepted.status(), 202);
        lost = {id:(await accepted.json()).runId, key:route.request().headers()["idempotency-key"]};
        await route.abort("connectionreset");
      }, {times:1});
      const synthetic = "为一笔已发货的合成订单生成一句简短的物流提醒";
      await page.fill("#prompt", synthetic);
      await page.click("#submit");
      await page.waitForSelector("#submitError");
      await page.fill("#prompt", "编辑后的合成内容");
      const recovered = await action("#retry", "POST", path, 202);
      assert.equal(key(recovered), lost.key);
      assert.equal(recovered.request().postDataJSON().input.text, synthetic);
      assert.equal((await recovered.json()).runId, lost.id);
      await page.waitForSelector(".answer:has-text('" + synthetic + "')");
      if (mode.includes("本机 API")) {
        const recoveredRun = await action('button.row:has-text("' + lost.id + '")', "GET",
          "/product-a/runs/" + lost.id, 200);
        assert.deepEqual((await recoveredRun.json()).usage.calls.map(c => c.provider), ["stub"]);
      }
      console.log("Recovered dropped 202 with original request", lost.id);
    }
    const prompt = "为一笔订单生成简短确认语";
    await page.click("#example");
    assert.equal(await page.inputValue("#prompt"), prompt);
    const first = await action("#submit", "POST", path, 202);
    const {runId} = await first.json();
    const location = "/api/v1/apps/product-a/runs/" + runId;
    assert.equal(first.headers().location, location);
    assert(key(first));
    await page.click("#state .link");
    await screen("accepted");
    await page.click("#dismiss");
    assert.notEqual(key(first), lost?.key);
    assert.deepEqual(first.request().postDataJSON(), {input:{text:prompt},mode:"ASYNC"});
    const row = 'button.row:has-text("' + runId + '")';
    const result = async () => {
      await page.waitForSelector(".answer");
      assert.match(await page.innerText("#detail"), /离线模型桩已收到请求：为一笔订单生成简短确认语/);
      assert.match(await page.innerText(".summary"), /通过/);
      assert.match(await page.innerText(".summary"), /绑定修订\s*1/);
      assert.match(await page.innerText(".meter"), /估算/);
      assert.match(await page.innerText(".meter"), /费用 未知/);
      assert.match(await page.innerText(".counts"), /输入\s*3\s*输出\s*2/);
    };
    await result();
    await page.waitForSelector(row);
    const retry = await action("#retry", "POST", path, 202);
    assert.equal(key(retry), key(first));
    assert.deepEqual(first.request().postDataJSON(), retry.request().postDataJSON());
    assert.equal((await retry.json()).runId, runId);
    await result();
    const detail = await action(row, "GET", location, 200);
    const run = await detail.json();
    assert.equal(run.status, "SUCCEEDED");
    assert.equal(run.usage.usageStatus, "ESTIMATED");
    assert.equal(run.usage.costStatus, "UNKNOWN");
    if (mode.includes("本机 API")) {
      assert.equal(run.usage.providerAttempts, 1);
      assert.deepEqual(run.usage.calls.map(c => c.provider), ["stub"]);
    }
    assert.equal(await page.locator(row).count(), 1);
    await result();
    await page.waitForSelector("#toast", {state: "hidden"});
    await screen("desktop");
    await page.click("#state .link");
    assert((await page.innerText("#modalBody")).includes(key(first)));
    await page.click("#dismiss");
    await page.setViewportSize({width:390,height:844});
    await screen("mobile");
    await page.setViewportSize({width:320,height:700});
    assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await page.setViewportSize({width:1440,height:900});
    await page.fill("#prompt", prompt + "，附带发货提醒");
    const conflict = await action("#reuse", "POST", path, 409);
    assert.equal(key(conflict), key(first));
    assert.match(await page.innerText("#submitError"), /409/);
    await screen("conflict");
    const list = page.waitForResponse(r => r.url().endsWith("product-b/runs?limit=20"));
    await page.selectOption("#application", "product-b");
    assert(!(await (await list).json()).some(r => r.runId === runId));
    assert(await page.isDisabled("#retry"));
    assert.equal(await page.inputValue("#prompt"), "");
    await page.fill("#runId", runId);
    await action("#lookup button", "GET", "/product-b/runs/" + runId, 404);
    await page.waitForSelector("#detail .alert");
    assert.match(await page.innerText("#detail"), /404/);
    assert(!(await page.innerText("body")).includes(prompt));
    await screen("isolation");
    await page.selectOption("#application", "product-a");
    await page.waitForSelector(row);
    await page.reload();
    await action(row, "GET", location, 200);
    await result();
    await page.fill("#runId", runId);
    const byId = await action("#lookup button", "GET", location, 200);
    assert.equal((await byId.json()).runId, runId);
    await result();
    await page.click(".summary .link");
    assert.equal(await page.innerText("#modalBody code"), hash);
    assert.match(await page.innerText("#modalBody"), /输入 3 · 输出 2 token（估算） · 费用 未知/);
    await screen("snapshot");
    await page.click("#dismiss");
    if (mode.includes("协议回放")) {
      await page.click("button.row:has-text('失败')");
      await page.waitForSelector("#detail .danger");
      assert.match(await page.innerText("#detail"), /待核对/);
      assert.equal(await page.locator(".answer").count(), 0);
      await screen("failed");
    }
    assert.deepEqual(errors, []);
    console.log(JSON.stringify({mode, runId, status:run.status, bindingRevision:run.bindingRevision,
      valid:run.validation.valid, usage:run.usage.usageStatus, cost:run.usage.costStatus,
      attempts:run.usage.providerAttempts, input:run.usage.inputTokens, output:run.usage.outputTokens,
      submit:202, retry:202, conflict:409, crossApp:404, reloaded:true}));
  } catch (error) {
    console.error(errors, await page.locator("body").innerText());
    await page.screenshot({path: out + "/failure.png", fullPage:true});
    throw error;
  }
}

(async () => {
  const browser = await chromium.launch({channel:"chrome", headless:true});
  try { await exercise(browser); } finally { await browser.close(); }
})();
