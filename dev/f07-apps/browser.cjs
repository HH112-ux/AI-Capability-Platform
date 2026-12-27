// Inject only the original test issuer's bearer into the corresponding isolated Chrome context.
// No response mocking. No token in a URL, rendered page, screenshot or saved receipt.
const {chromium}=require('playwright-core')
const assert=require('node:assert/strict')
const fs=require('node:fs')
const {origin,identities,manual,out}=JSON.parse(fs.readFileSync(0,'utf8'))
const app=identities.caller.app
const manager=identities.manager.app
const prefix=id=>'/api/v1/apps/'+id
const admin=prefix(manager)+'/admin/'
const target=admin+'apps/'+app+'/'
const gen='text-generation', ext='structured-extraction'
const proof={app,manager,bindings:[],runs:[],denials:[],adminWrites:[]}
const screen=(page,key)=>page.screenshot({path:out+'/'+key+'.png',fullPage:true})
const errors=[]
const roles=new WeakMap()
async function open(browser,key,path) {
  const ctx=await browser.newContext({viewport:{width:1410,height:980},serviceWorkers:'block'})
  await ctx.route('**/*',route=>{
    const req=route.request()
    if(new URL(req.url()).origin!==origin)return route.abort()
    return route.continue({headers:{...req.headers(),authorization:'Bearer '+identities[key].token}})
  })
  ctx.setDefaultTimeout(12000)
  const p=await ctx.newPage()
  roles.set(p,key)
  p.on('pageerror',()=>errors.push(key))
  // Leave native confirmations to the person in headed mode. Without a listener Playwright dismisses them.
  p.on('dialog',dialog=>{if(!manual)return dialog.accept()})
  if(key==='manager')p.on('response',r=>{
    if(r.request().method()!=='GET')proof.adminWrites.push([r.request().method(),new URL(r.url()).pathname,r.status()])
  })
  await p.goto(origin+path)
  return p
}

async function call(page,path,status=200,method='GET',data){
  const result=await page.evaluate(async({path,method,data})=>{
    const r=await fetch(path,{method,redirect:'error',headers:data?{'Content-Type':'application/json','Idempotency-Key':crypto.randomUUID()}: {},
      body:data?JSON.stringify(data):undefined})
    return {status:r.status,body:await r.json().catch(()=>null)}
  },{path,method,data})
  assert.equal(result.status,status,path)
  if(status>=400){
    assert.doesNotMatch(JSON.stringify(result.body),/SYNTHETIC_F07|PO-2047|订单编号|离线模型桩/)
    proof.denials.push({actor:roles.get(page),method,path,status,code:result.body?.code})
  }
  return result.body
}
async function clickFor(page,selector,end,status,method='POST'){
  const resp=page.waitForResponse(r=>r.url().endsWith(end)&&r.request().method()===method)
  await page.click(selector)
  const r=await resp
  assert.equal(r.status(),status,end)
  return r
}
async function test(browser,p,t){
  const ready=()=>p.waitForSelector('main:not([inert])')
  async function click(sel){await p.click(sel);await ready()}
  async function select(id,val){await p.selectOption('#'+id,val);await ready()}
  const go=id=>click('[data-page='+id+']')
  const toggle=()=>click('.row:has-text("'+app+'") button:last-child')
  const directory=()=>call(p,admin+'applications')
  const entry=async()=> (await directory()).applications.find(x=>x.applicationId===app)
  await ready()
  assert.equal(await p.inputValue('#identity'),manager)
  assert.equal(await entry(),undefined)
  const unauthenticated=await browser.newContext()
  const anon=await unauthenticated.request.get(origin+prefix(app)+'/capabilities')
  assert.equal(anon.status(),401)
  proof.missingBearerAtProxy=401
  await unauthenticated.close()
  await p.fill('[name=id]',app)
  await p.fill('[name=name]','合成订单服务')
  await click('#register button')
  assert.match(await p.innerText('#notice'),/已登记/)
  assert.equal((await entry()).active,false)
  await call(t,prefix(app)+'/capabilities',403)
  await toggle()
  proof.directoryEntry=await entry()
  assert.equal(proof.directoryEntry.active,true)
  await screen(p,'registered')
  // Directory visibility is not authority to mint a token for another application.
  const extra='unassigned-'+require('node:crypto').randomBytes(4).toString('hex')
  await p.fill('[name=id]',extra)
  await p.fill('[name=name]','未委托的对照应用')
  await click('#register button')
  await click('.row:has-text("'+extra+'") button:last-child')
  proof.undelegated=(await directory()).applications.find(a=>a.applicationId===extra)
  assert.equal(proof.undelegated.active,true)
  await call(t,prefix(extra)+'/capabilities',403)
  await call(t,prefix(extra)+'/runs?limit=20',403)
  await screen(p,'directory')
  assert.deepEqual(await call(t,prefix(app)+'/capabilities'),[])
  await go('binding')
  await select('target',app)
  proof.approved=await call(p,target+'deployments')
  const grant=proof.approved.find(x=>x.provider==='stub'&&x.local===true)
  assert(grant)
  assert((await p.innerText('#models')).includes(grant.reference))
  await screen(p,'approved')
  await go('release')
  const versions={}
  for(const cap of [gen,ext]){
    await p.selectOption('#base',{label:cap+' · v1'})
    await p.fill('#description','隔离验收 · '+app)
    const response=await clickFor(p,'#publish button','/releases',201)
    await ready()
    const release=await response.json()
    const {capabilityId,version,contentHash,executionPlan}=release
    assert.equal(capabilityId,cap)
    const {executor,executorVersion}=JSON.parse(executionPlan)
    assert.equal(executor,cap===gen?'prompt-completion':ext)
    assert.equal(version,2)
    versions[cap]={version,contentHash,executor,executorVersion}
    await screen(p,'published-'+cap)
  }
  proof.releases=versions
  await go('binding')
  await select('target',app)
  for(const cap of [gen,ext]){
    await select('cap',cap)
    const v=versions[cap].version
    for(const [key,value] of Object.entries({versionId:String(v),textModel:grant.reference,extractionModel:grant.reference}))
      await select(key,value)
    for(const [key,value] of Object.entries({maximumOutputTokens:256,timeoutSeconds:60,budgetLimit:50000000,dailyBudgetLimit:100000000,prompt:'SYNTHETIC_F07_CONFIG'}))
      await p.fill('#'+key,String(value))
    await p.check('#confirm')
    const suffix=target+'capabilities/'+cap+'/versions/'+v+'/activate'
    const response=await clickFor(p,'#activate button',suffix,200)
    await ready()
    const binding=await response.json()
    assert.equal(binding.status,'ACTIVE')
    assert.equal(binding.revision,1)
    assert.equal(binding.textModel,grant.reference)
    assert.equal(binding.extractionModel,grant.reference)
    const state=await call(p,target+'capabilities/'+cap+'/bindings')
    assert.equal(state.current.contractHash,binding.contractHash)
    assert.equal(state.current.version,v)
    proof.bindings.push({cap,version:v,...binding})
    await screen(p,'bound-'+cap)
  }
  await t.reload()
  await t.waitForSelector('#schema:enabled')
  assert.deepEqual(await t.locator('#application option').allTextContents(),[app])
  const catalog=await call(t,prefix(app)+'/capabilities')
  assert.equal(catalog.length,2)
  for(const b of proof.bindings){
    assert(catalog.some(c=>c.capabilityId===b.cap && c.version===b.version && c.contractHash===b.contractHash))
    await t.selectOption('#capability',b.cap)
    await t.waitForSelector('#schema:enabled')
    assert.equal(await t.inputValue('#version'),String(b.version))
    await t.click('#example')
    const prompt=b.cap===gen?'为一笔订单生成简短确认语':'订单编号：PO-2047\n实付金额：128.50\n备注：合成'
    await t.fill('#prompt',prompt)
    const suffix=prefix(app)+'/capabilities/'+b.cap+'/versions/'+b.version+'/runs'
    const accepted=await clickFor(t,'#submit',suffix,202)
    assert.equal(accepted.request().postDataJSON().input.text,prompt)
    const {runId}=await accepted.json()
    const path=prefix(app)+'/runs/'+runId
    assert.equal(accepted.headers().location,path)
    await t.waitForSelector(b.cap===gen?'.answer':'.proof mark')
    await screen(t,'result-'+b.cap)
    await t.reload()
    await t.waitForSelector('#schema:enabled')
    const row='button.row:has-text("'+runId+'")'
    const receipt=await (await clickFor(t,row,path,200,'GET')).json()
    await t.waitForSelector('.meter')
    assert.equal(receipt.runId,runId)
    assert.equal(receipt.status,'SUCCEEDED')
    assert.equal(receipt.validation.valid,true)
    assert.equal(receipt.contractHash,b.contractHash)
    assert.equal(receipt.bindingRevision,b.bindingRevision)
    assert.equal(receipt.capabilityVersion,b.version)
    assert.equal(receipt.usage.providerAttempts,1)
    assert.equal(receipt.usage.calls[0].provider,'stub')
    assert.match(await t.innerText('.meter'),/估算/)
    if(b.cap===gen)assert(receipt.output.text.includes(prompt))
    else assert.deepEqual(receipt.output.fields,{orderId:'PO-2047',amount:128.5,note:'合成'})
    await t.fill('#runId',runId)
    const lookup=await clickFor(t,'#lookup button',path,200,'GET')
    assert.deepEqual(await lookup.json(),receipt)
    await t.waitForSelector('.summary .link')
    await t.click('.summary .link')
    assert.equal(await t.innerText('#modalBody code'),b.contractHash)
    await screen(t,'usage-'+b.cap)
    await t.click('#dismiss')
    const {status,contractHash,bindingRevision,capabilityId,capabilityVersion,output,usage}=receipt
    proof.runs.push({runId,status,contractHash,bindingRevision,capabilityId,capabilityVersion,output,usage,accepted:202,reloaded:true})
  }
  const first=proof.runs[0].runId
  const runPath=prefix(app)+'/runs/'+first
  const other=await open(browser,'other','/')
  const peer=await open(browser,'peer','/')
  await call(other,runPath,403)
  await call(other,prefix(app)+'/capabilities/'+gen+'/versions/2/runs',403,'POST',{mode:'ASYNC',input:{text:'scope check'}})
  await call(peer,runPath,404)
  assert.deepEqual(await call(peer,prefix(app)+'/runs?limit=20'),[])
  assert.equal((await call(t,prefix(app)+'/runs?limit=20')).length,2)
  await other.waitForSelector('#schema:enabled')
  await other.fill('#runId',first)
  const hidden=await clickFor(other,'#lookup button',prefix(identities.other.app)+'/runs/'+first,404,'GET')
  proof.otherLookup={status:hidden.status(),code:(await hidden.json()).code}
  await other.waitForSelector('#detail .alert')
  assert.doesNotMatch(await other.innerText('body'),/PO-2047|离线模型桩已收到请求/)
  await screen(other,'cross-app')
  const unpriv=prefix(app)+'/admin/'
  await call(t,unpriv+'applications',403)
  await call(t,unpriv+'applications/'+app+'/status',403,'PUT',{active:false})
  await call(t,unpriv+'apps/'+app+'/deployments',403)
  const configPath='apps/'+app+'/capabilities/'+gen
  const before=await call(p,admin+configPath+'/bindings')
  await call(t,unpriv+configPath+'/versions/2/activate',403,'POST',{
    textModel:grant.reference,extractionModel:grant.reference,systemPrompt:'SYNTHETIC_F07_DENIED',
    maximumOutputTokens:256,timeoutSeconds:60,budgetLimit:50000000,dailyBudgetLimit:100000000,expectedRevision:1})
  await call(p,admin+configPath+'/versions/2/activate',403,'POST',{
    textModel:'unlisted',extractionModel:grant.reference,systemPrompt:'SYNTHETIC_F07_NOT_GRANTED',
    maximumOutputTokens:256,timeoutSeconds:60,budgetLimit:50000000,dailyBudgetLimit:100000000,expectedRevision:1})
  assert.deepEqual(before,await call(p,admin+configPath+'/bindings'))
  assert.equal((await entry()).active,true)
  proof.deniedWriteUnchanged=true
  const billingDenied=t.waitForResponse(r=>r.url().endsWith(unpriv+'applications'))
  await t.click('.ledgerLink')
  proof.callerLedger=(await billingDenied).status()
  assert.equal(proof.callerLedger,403)
  await t.waitForSelector('#notice:has-text("403")')
  assert.equal(await t.inputValue('#actor'),app)
  assert.equal(await t.locator('.money,.balance,#target option').count(),0)
  await screen(t,'caller-denied')
  await t.goto(origin+'/billing#actor='+manager+'&run='+first)
  await t.reload()
  await t.waitForSelector('#notice:has-text("403")')
  assert.equal(await t.inputValue('#actor'),app)
  assert.equal(await t.inputValue('#run'),'')
  proof.hashCannotChangeIdentity=true
  const ledger=await p.context().newPage()
  await ledger.goto(origin+'/billing')
  await ledger.waitForSelector('#balances .balance')
  await ledger.selectOption('#target',app)
  await ledger.waitForSelector('#balances .balance')
  assert.equal(await ledger.inputValue('#actor'),manager)
  for(const row of proof.runs){
    await ledger.fill('#run',row.runId)
    const r=await clickFor(ledger,'#lookup button',target+'billing/runs/'+row.runId,200,'GET')
    row.ledger=await r.json()
    assert.equal(row.ledger.bindingRevision,row.bindingRevision)
    assert.equal(row.ledger.runId,row.runId)
    assert.deepEqual(row.ledger.entries.map(x=>x.type),['RESERVATION','SETTLEMENT'])
    await ledger.waitForSelector('#receipt:has-text("'+row.runId+'")')
    await screen(ledger,'ledger-'+row.capabilityId)
  }
  await go('apps')
  await toggle()
  assert.equal((await entry()).active,false)
  await call(t,runPath,403)
  await t.goto(origin+'/')
  await t.waitForSelector('#catalogError:has-text("403")')
  assert.equal(await t.locator('.answer,.meter,.row').count(),0)
  await screen(t,'disabled')
  await toggle()
  assert.equal((await entry()).active,true)
  assert.equal((await call(t,runPath)).runId,first)
  proof.reenabled=true
  assert.deepEqual(errors,[])
}
async function main(){
  const browser=await chromium.launch({channel:'chrome',headless:!manual})
  try{
    const p=await open(browser,'manager','/admin')
    const t=await open(browser,'caller','/')
    if(manual){
      console.log('受委托应用 ID',app,'· 请在管理窗口登记并启用，完成绑定后刷新任务窗口。四分钟后退出。')
      await new Promise(resolve=>{browser.on('disconnected',resolve);setTimeout(resolve,240000).unref()})
    }else{
      await test(browser,p,t)
      fs.writeFileSync(out+'/receipts.json',JSON.stringify(proof,null,2)+'\n')
    }
  }finally{await browser.close()}
}
main().catch(e=>{
  console.error(e.name, String(e.message).split('\n').slice(0,4).join('\n'),e.stack.match(/browser\.cjs:\d+:\d+/g)?.slice(0,2))
  process.exitCode=1
})
