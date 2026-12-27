// Run after the standalone K03 replay, using the same Playwright dependency as K04.
const {chromium} = require("playwright-core");
const {spawn} = require("node:child_process");
const {once} = require("node:events");
const assert = require("node:assert/strict");

async function check(browser, enabled) {
  const server = spawn("python3", ["-B", "dev/f01.py", "--port", "0", ...(enabled ? ["--k03"] : [])]);
  const page = await browser.newPage();
  page.setDefaultTimeout(5000);
  const errors = [];
  page.on("pageerror", e => errors.push(e.message));
  try {
    const [output] = await once(server.stdout, "data");
    const root = output.toString().match(/http:\/\/127\.0\.0\.1:\d+\//)[0];
    await page.goto(root);
    const follow = path => page.locator('a[href="' + path + '"]').click();
    await follow("/admin");
    await page.locator("#notice").waitFor();
    assert.equal(await page.locator("nav button:enabled").count(), 0);
    assert.equal(await page.locator('a[href="/admin/k03"]').count(), Number(enabled));
    assert.equal(await page.locator("#notice details").count(), Number(enabled));
    if (enabled) {
      await page.locator("#notice summary").click();
      assert.equal(await page.locator("#notice code").innerText(), "python3 -B dev/k04/replay.py --inspect");
      await follow("/admin/k03");
      assert.equal(await page.locator("article").count(), 10);
      await follow("/admin");
    }
    await follow("/knowledge");
    await follow("/admin");
    await follow("/");
    assert.equal(page.url(), root);
    assert.deepEqual(errors, []);
    console.log("PASS navigation", enabled ? "K03 + isolated K04 instructions" : "default");
  } finally {
    server.kill();
    await page.close();
  }
}
(async () => {
  const browser = await chromium.launch({channel:"chrome"});
  try { for (const mode of [false, true]) await check(browser, mode); }
  finally { await browser.close(); }
})();
