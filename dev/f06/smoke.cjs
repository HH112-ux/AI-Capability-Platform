// Run on fresh, isolated instances of dev/f06.py and dev/f06.py --archive only.
const {chromium} = require('playwright-core')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const integrated = process.argv.includes('--integrated')
const live = integrated ? 'http://127.0.0.1:18772' : 'http://127.0.0.1:18682'
const archive = 'http://127.0.0.1:18684'
const dir = process.argv[2] || 'target/f06/evidence'
const admin = '/api/v1/apps/product-a/admin/'
const billing = admin + 'apps/product-a/billing'
const cap = admin + 'apps/product-a/capabilities/text-generation'
const runs = '/api/v1/apps/product-a/capabilities/text-generation/versions/1/runs'
const today = new Date().toISOString().slice(0,10)
const report = billing + '?from=' + today + '&to=' + today
const activity = {fixture:'v0.4.0-beta.1',date:today,synthetic:true}
const errors = []
fs.mkdirSync(dir,{recursive:true})

async function get(p,url) {
  const res = await p.request.get(url)
  assert.equal(res.status(),200,url)
  return res.json()
}
async function capture(p,name,width=1360) {
  await p.setViewportSize({width,height:960})
  await p.evaluate(() => new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))))
  assert(await p.evaluate(()=>document.documentElement.scrollWidth <= innerWidth), name)
  await p.screenshot({path:path.join(dir,name+'.png'),fullPage:true})
}
async function action(p,selector,suffix,status) {
  const [res] = await Promise.all([p.waitForResponse(r=>r.url().endsWith(suffix)),p.click(selector)])
  assert.equal(res.status(),status,suffix)
  return res.json()
}
async function page(browser) {
  const p=await browser.newPage({viewport:{width:1360,height:960}})
  p.setDefaultTimeout(14000)
  p.on('dialog', d => d.accept())
  p.on('pageerror',e=>errors.push(e.message))
  p.on('request',r=>{
    if (![live,archive].includes(new URL(r.url()).origin) || r.headers().cookie || r.headers().authorization)
      errors.push('Unexpected request')
  })
  return p
}

async function history(browser) {
  const p=await page(browser)
  await p.goto(archive+'/billing')
  await p.waitForSelector('#balances .balance')
  const response=p.waitForResponse('**/product-b/billing?*')
  await p.selectOption('#target','product-b')
  const data=await (await response).json()
  await p.waitForSelector('.money:has-text("CNY")')
  assert.equal(data.budgets.currencyConsistent,false)
  assert.equal(data.budgets.tenant.remainingMicrounits,null)
  assert.equal(await p.locator('[data-cap]').count(),0)
  assert.match(await p.innerText('#currencies'),/CNY.*未知.*USD.*0.000137.*0.000120/s)
  activity.currencies=data.currencies
  activity.mixedCurrencyBudget=data.budgets.tenant
  await capture(p,'currencies')
  await capture(p,'currencies-mobile',390)
  await p.click('.f06-nav a[href="/dashboard"]')
  await p.waitForSelector('#calls svg')
  await p.selectOption('#app','product-b')
  await p.fill('#to','2026-12-25')
  const query='dashboard?from=2026-12-25&to=2026-12-25&targetApplicationId=product-b'
  const result=await action(p,'#query',query,200)
  const contract=fs.readFileSync('docs/dashboard-contract.md','utf8')
  const sample=JSON.parse(contract.split(String.fromCharCode(96).repeat(3)+'json')[1].split(String.fromCharCode(96).repeat(3))[0])
  assert.deepEqual(result,sample)
  activity.dashboard=result
  await p.waitForSelector('#modelNote:has-text("重试 1 次")')
  assert.equal(await p.locator('.modelList strong').count(),2)
  assert.match(await p.innerText('#cost'),/费用未知/)
  await p.selectOption('#currency','USD')
  assert.match(await p.innerText('#costLegend'),/0.000120.*0.000120/s)
  await capture(p,'dashboard')
  await p.fill('#from','2026-12-26')
  await p.fill('#to','2026-12-26')
  await p.click('#query')
  await p.waitForSelector('#models:has-text("暂无已归属")')
  await capture(p,'unassigned',390)
  await p.fill('#from','2026-09-24')
  await p.click('#query')
  assert.match(await p.innerText('#message'),/日期范围有误/)
  await p.fill('#from','2026-09-25')
  const days=await action(p,'#query','dashboard?from=2026-09-25&to=2026-12-26&targetApplicationId=product-b',200)
  assert.equal(days.daily.length,93)
  await p.waitForSelector('#calls svg')
  await p.selectOption('#actor','product-b')
  await p.waitForSelector('#message:has-text("无权")')
  assert.equal(await p.locator('.metric').count(),0)
  assert.equal(await p.locator('#app option').count(),1)
  await p.click('#resetFilters')
  await p.waitForSelector('#message:has-text("无权")')
  assert.equal(await p.inputValue('#actor'),'product-b')
  activity.dashboardChecks={inclusiveDays:93,invalidDays:94,denied:true}
  await p.close()
}

async function edit(p,single,daily) {
  await p.click('[data-cap=text-generation]')
  await p.waitForSelector('dialog[open]')
  await p.fill('#single',single)
  await p.fill('#daily',daily)
  await p.fill('#prompt',"Provide a concise and accurate response to the user's request.")
  await p.check('#confirm')
}
async function activate(p,status=200) {
  const result=await action(p,'#activate',cap+'/versions/1/activate',status)
  if (status===409) {
    await p.waitForSelector('#conflict:has-text("409")')
    assert.equal(result.code,'BINDING_REVISION_CONFLICT')
    assert(await p.isDisabled('#activate'))
    return {http:status,code:result.code}
  }
  await p.waitForSelector('#notice:has-text("已激活修订")')
  const {bindingRevision,revision,status:state,budgetLimit,dailyBudgetLimit,contractHash}=result
  return {http:status,bindingRevision,revision,state,budgetLimit,dailyBudgetLimit,contractHash}
}
async function tasks(browser) {
  const p=await page(browser)
  await p.goto(live+'/billing')
  assert.equal(await p.innerText('#mode'),'隔离合成 · P06 本机 API')
  const original=(await get(p,live+cap+'/bindings')).current
  assert.equal(original.revision,1,'Use a fresh disposable F06 database')
  await p.click('.f06-nav a[href="/"]')
  await p.click('#example')
  const {runId}=await action(p,'#submit',runs,202)
  await p.waitForSelector('#state :text("已完成")')
  assert.equal((await action(p,'#retry',runs,202)).runId,runId)
  await p.waitForSelector('#detail .ledgerLink')
  await capture(p,'task')
  await p.click('#detail .ledgerLink')
  await p.waitForSelector('#receipt:has-text("Token")')
  assert.equal(await p.inputValue('#run'),runId)
  const line=await get(p,live+billing+'/runs/'+runId)
  assert.equal(line.costStatus,'UNKNOWN')
  assert.deepEqual(line.entries.map(e=>e.type),['RESERVATION','SETTLEMENT'])
  assert.equal(line.entries[1].amountMicrounits,null)
  assert.match(await p.innerText('#receipt'),/费用未知/)
  activity.ledger=line
  activity.idempotentReplay=true
  await capture(p,'ledger')
  await capture(p,'ledger-mobile',390)
  await p.setViewportSize({width:1360,height:960})
  await p.selectOption('#target','product-b')
  await p.waitForSelector('#balances .balance')
  assert.equal(await p.inputValue('#run'),'')
  await p.fill('#run',runId)
  await action(p,'#lookup button','/product-b/billing/runs/'+runId,404)
  await p.waitForSelector('#receipt:has-text("不可见")')
  await p.selectOption('#actor','product-b')
  await p.waitForSelector('#notice:has-text("403")')
  assert.equal(await p.locator('.balance,.money,#target option').count(),0)
  await capture(p,'denied')
  await p.selectOption('#actor','product-a')

  const other=await page(browser)
  await other.goto(live+'/billing')
  await edit(other,'8','10')
  await edit(p,'0.0000001','0.000001')
  await p.click('#activate')
  assert.match(await p.innerText('#conflict'),/金额范围/)
  await p.fill('#single','10')
  await capture(p,'edit')
  activity.lowered=await activate(p)
  assert.equal(activity.lowered.dailyBudgetLimit,1)
  await capture(p,'revision')
  activity.conflict=await activate(other,409)
  assert.equal(await other.inputValue('#single'),'8')
  await capture(other,'conflict')
  await other.click('#close')
  await other.waitForSelector('.balance:has-text("0.000001")')
  await other.close()
  const before=await get(p,live+report)
  assert.equal(before.budgets.bindings.find(b=>b.capabilityId==='text-generation').bindingRevision,2)
  await p.goto(live+'/')
  await p.click('#example')
  const rejection=await action(p,'#submit',runs,429)
  assert.equal(rejection.code,'QUOTA_EXCEEDED')
  await p.waitForSelector('#submitError:has-text("绑定日余额")')
  assert.match(await p.innerText('#submitError'),/0.000001/)
  const after=await get(p,live+report)
  assert.deepEqual(after,before)
  activity.quota={http:429,code:rejection.code,totalsUnchanged:true,after}
  await capture(p,'quota')
  await p.click('#submitError .ledgerLink')
  await edit(p,'100','100')
  activity.restored=await activate(p)
  assert.equal(activity.restored.revision,3)
  const history=await get(p,live+cap+'/bindings')
  assert.equal(history.current.revision,3)
  assert.equal(history.current.bindingRevision,'3')
  assert.equal(history.history.length,2)
  assert.deepEqual(await get(p,live+billing+'/runs/'+runId),line)

  const base=live+'/api/v1/apps/product-b/admin/apps/product-a/'
  const denied=await p.request.post(base+'capabilities/text-generation/versions/1/activate',{
    headers:{Origin:live},data:{textModel:original.textModel,extractionModel:original.extractionModel,
      systemPrompt:'Synthetic denial check',maximumOutputTokens:2048,timeoutSeconds:90,
      expectedRevision:3,budgetLimit:1000000,dailyBudgetLimit:1000000}})
  assert.equal(denied.status(),403)
  assert.deepEqual(await get(p,live+cap+'/bindings'),history)
  activity.protection={wrongApplication:404,deniedActivation:403,revisionUnchanged:true,originalLedgerUnchanged:true}
  await p.close()
}

async function run() {
  const browser=await chromium.launch({channel:'chrome'})
  try {
    if (!integrated) await history(browser)
    await tasks(browser)
    assert.deepEqual(errors,[])
    fs.writeFileSync(path.join(dir,'receipts.json'),JSON.stringify(activity,null,2)+'\n')
    console.log('F06 PASS',activity.ledger.runId,activity.conflict.code,activity.quota.code)
  } finally {await browser.close()}
}
run().catch(e=>{console.error(e);process.exitCode=1})
