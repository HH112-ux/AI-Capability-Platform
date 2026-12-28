const {chromium} = require("playwright-core");
const assert = require("node:assert/strict");
const {mkdirSync} = require("node:fs");
const port = process.argv[2];
assert(/^\d{1,5}$/.test(port));
const root="http://127.0.0.1:"+port+"/";
const dir="target/w03";
mkdirSync(dir,{recursive:true});

(async()=>{
  const browser=await chromium.launch({channel:"chrome"});
  const page=await browser.newPage({hasTouch:true,viewport:{width:1440,height:940}});
  const errors=[];
  page.setDefaultTimeout(9000);
  page.on("pageerror",e=>errors.push(e.message));
  page.on("request",req=>{
    if (!req.url().startsWith(root) || req.headers().authorization) errors.push(req.method());
  });
  const at=id=>page.locator("#"+id);
  const wire=async(a,b)=>{await at("out-"+a).tap();await at("in-"+b).tap();};
  const shot=async name=>{
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    await page.screenshot({path:dir+"/"+name+".png",fullPage:true});
  };
  const done=async()=>{
    await page.locator('#card-join[data-state="SUCCEEDED"]').waitFor();
    assert.match(await at("results").innerText(),/Platform/);
    await page.getByText(/WORKFLOW_RUN_COMPLETED/).first().waitFor({state:"attached"});
    console.log(await at("runId").innerText(),await at("validation").innerText());
  };
  try {
    await page.goto(root+"admin/workflows");
    await at("graphLink").click();
    await page.locator("#publish:enabled").waitFor();
    const b=await at("card-ocr").boundingBox();
    await page.mouse.move(b.x+50,b.y+30);
    await page.mouse.down();
    await page.mouse.move(b.x+68,b.y+5,{steps:6});
    await page.mouse.up();
    assert((await at("card-ocr").boundingBox()).y<b.y);
    await at("clear").click();
    await wire("analysis","route");
    assert.match(await at("validation").innerText(),/回路/);
    assert(await at("publish").isDisabled());
    await at("clear").click();
    for (const pair of [["input","route"],["route","ocr"],["route","parse"],["ocr","analysis"],
      ["parse","analysis"],["analysis","fork"],["fork","summary"],["fork","keywords"],["summary","join"]]) {
      await wire(...pair);
    }
    assert(await at("publish").isDisabled());
    await shot("incomplete");
    await wire("keywords","join");
    await at("publish").click();
    await at("execute").click();
    await page.locator('#card-summary[data-state="RUNNING"]').waitFor();
    assert.equal(await at("card-keywords").getAttribute("data-state"),"RUNNING");
    await shot("fanout");
    await done();
    assert.equal(await at("card-parse").getAttribute("data-state"),"SKIPPED");
    await shot("scan");
    await page.reload();
    await done();
    await page.setViewportSize({width:390,height:844});
    await at("kind").selectOption("text");
    await at("execute").tap();
    await done();
    assert.equal(await at("card-ocr").getAttribute("data-state"),"SKIPPED");
    await at("card-keywords").tap();
    await at("config").getByText(/Platform/).waitFor();
    await shot("mobile");
    await at("close").tap();
    await at("execute").tap();
    await at("cancel").tap();
    await page.locator("#state").filter({hasText:"已取消"}).waitFor();
    await shot("cancel");
    await page.setViewportSize({width:320,height:780});
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    await page.setViewportSize({width:1440,height:940});
    await at("card-route").click();
    await page.getByRole("button",{name:"断开 判断文件类型 → OCR 识别"}).click();
    await at("close").click();
    await wire("route","ocr");
    assert.match(await at("validation").innerText(),/文本 → OCR/);
    await at("publish").click();
    await at("execute").click();
    await done();
    assert.equal(await at("card-parse").getAttribute("data-state"),"SKIPPED");
    await shot("rewired");
    assert.deepEqual(errors,[]);
    console.log("PASS drag, graph checks, routing, join, restore, mobile inspector, cancel, widths");
  } catch(e) {
    await shot("failure");
    console.error(await page.locator("body").innerText(),errors);
    throw e;
  } finally {await browser.close();}
})();
