const {chromium} = require("playwright-core");
const assert = require("node:assert/strict");
const [out, root, mode] = process.argv.slice(2);
const key = process.env.K04_SESSION;
delete process.env.K04_SESSION;

async function test(browser) {
  const page = await browser.newPage({viewport:{width:1360,height:980}});
  page.setDefaultTimeout(8000);
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  const loc = selector => page.locator(selector);
  const capture = async name => {
    assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await page.screenshot({path:out + "/" + name + ".png", fullPage:true});
  };
  assert.equal((await page.request.get(root + "/comparison")).status(),403);
  assert.equal((await page.request.post(root + "/comparison", {
    headers:{Authorization:"Bearer " + key, Origin:"https://untrusted.invalid"},data:{}
  })).status(),403);
  assert.equal((await page.request.get(root + "/api/v1/apps/product-b/admin")).status(),404);
  await page.goto(root + "/#" + key);
  await loc("#report").waitFor();
  assert(!page.url().includes(key));
  if (mode === "inspect") return page.waitForEvent("close",{timeout:0});
  const review = async (verdict, reason) => {
    await loc("#rows section:last-child article:last-child button").click();
    await loc("#verdict").selectOption(verdict);
    await loc("#reason").fill(reason);
    await loc("#decision button:last-child").click();
    await page.getByText(reason,{exact:true}).waitFor();
  };
  assert(await loc("#action").isDisabled());
  assert.match(await loc("#gate").innerText(), /未达标/);
  const headers = {Authorization:"Bearer " + key, Origin:root};
  const snapshot = await (await page.request.get(root + "/comparison",{headers})).json();
  const promote = {action:"promote", index:1, run:snapshot.versions[1].run.evaluationRunId,
    revision:snapshot.current.revision};
  for (const data of [promote, {...promote,index:2}, {...promote,index:2,revision:1,
      run:snapshot.versions[2].run.evaluationRunId}]) {
    assert.equal((await page.request.post(root + "/comparison",{headers,data})).status(),409);
  }
  await capture("before");
  await review("REJECT","缺少集合地点");
  await loc("#choice").selectOption("2");
  await review("ACCEPT","时间和地点均保留");
  assert.equal(await loc("#rows article").count(),6);
  assert.match(await loc("#summary").innerText(), /100%.*μUSD/);
  await capture("desktop");
  await page.setViewportSize({width:390,height:844});
  await capture("mobile");
  page.on("dialog", d => d.accept());
  await loc("#action").click();
  await page.getByText(/活动修订 R3/).waitFor();
  await capture("promoted");
  await loc("#action").click();
  await page.getByText(/哈希一致/).waitFor();
  assert(await loc("#action").isDisabled());
  await page.setViewportSize({width:1360,height:980});
  await loc("summary").click();
  await capture("rollback");
  assert.deepEqual(errors,[]);
}

(async () => {
  const browser = await chromium.launch({channel:"chrome", headless:mode !== "inspect"});
  try {await test(browser)} finally {await browser.close()}
})().catch(e => {console.error(e); process.exitCode = 1});
