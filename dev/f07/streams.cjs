const {chromium}=require('playwright-core'), assert=require('node:assert/strict')
const out=process.argv[2]
;(async()=>{
  const browser=await chromium.launch({channel:'chrome'})
  try{
    const p=await browser.newPage({viewport:{width:1440,height:1024}})
    await p.goto('http://127.0.0.1:18772/streams')
    const sections=p.locator('section')
    assert.equal(await sections.count(),3)
    assert.match(await sections.nth(0).innerText(),/Java 后端实战/)
    assert.match(await sections.nth(1).innerText(),/第三条候选/)
    const failed=await sections.nth(2).textContent()
    assert.match(failed,/FAILED.*|OUTPUT_INVALID/)
    assert.doesNotMatch(failed,/候选文案内容/)
    await p.screenshot({path:out+'/snapshots.png',fullPage:true})
    for(const summary of await p.locator('summary').all())await summary.click()
    await p.screenshot({path:out+'/events.png',fullPage:true})
  }finally{await browser.close()}
})()
