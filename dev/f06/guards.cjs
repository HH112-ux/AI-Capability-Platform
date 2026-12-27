// UI fault injection over local GET receipts. Never forward a write.
const {chromium}=require('playwright-core')
const assert=require('node:assert/strict')
const root='http://127.0.0.1:18682'
async function test(browser) {
  const p=await browser.newPage({viewport:{width:320,height:760}})
  p.setDefaultTimeout(5000)
  let writes=0
  await p.route('**/*',route=>{
    const r=route.request()
    if (r.method()==='GET' && new URL(r.url()).origin===root) return route.continue()
    writes++
    return route.abort()
  })
  const edit='[data-cap=text-generation]'
  await p.goto(root+'/billing')
  await p.waitForSelector(edit)
  assert(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
  const base=root+'/api/v1/apps/product-a/admin/'
  const path=base+'apps/product-a/capabilities/text-generation/bindings'
  const fixture=await (await p.request.get(path)).json()
  const missing=structuredClone(fixture)
  delete missing.current.textModel
  for (const failure of [{json:missing},{json:{...fixture,historyComplete:false}}, {status:403,json:{}}]) {
    await p.route(path,r=>r.fulfill(failure),{times:1})
    await p.click(edit)
    await p.waitForSelector('#notice.error')
    assert.equal(await p.locator('.balance,dialog[open]').count(),0)
    await p.click('#load')
    await p.waitForSelector(edit)
  }
  let release, began
  const gate=new Promise(resolve=>release=resolve)
  const started=new Promise(resolve=>began=resolve)
  await p.route('**/apps/product-a/billing?*',async route=>{
    const response=await route.fetch()
    began()
    await gate
    await route.fulfill({response})
  },{times:1})
  await p.click('#load')
  await started
  await p.selectOption('#actor','product-b')
  await p.waitForSelector('#notice:has-text("403")')
  release()
  await p.waitForLoadState('networkidle')
  assert.equal(await p.locator('#target option,.balance,.money').count(),0)
  await p.selectOption('#actor','product-a')
  await p.waitForSelector(edit)
  await p.route('**/apps/product-a/billing?*',r=>r.fulfill({status:401,json:{}}),{times:1})
  await p.click('#load')
  await p.waitForSelector('#notice:has-text("401")')
  assert.equal(await p.locator('#target option,.balance,.money').count(),0)
  assert.equal(writes,0)
  console.log('F06 guard PASS: hidden deployment, incomplete history, 403, delayed response, 401, zero writes, 320px')
}
chromium.launch({channel:'chrome'}).then(async browser=>{
  try { await test(browser) } finally { await browser.close() }
}).catch(e=>{console.error(e);process.exitCode=1})
