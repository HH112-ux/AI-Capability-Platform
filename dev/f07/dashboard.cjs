const {chromium}=require('playwright-core'), fs=require('node:fs'), assert=require('node:assert/strict')
const out=process.argv[2], root='http://127.0.0.1:18772'
;(async()=>{
  const browser=await chromium.launch({channel:'chrome'})
  try{
    const p=await browser.newPage({viewport:{width:1390,height:960}})
    const responses={}
    await p.goto(root+'/dashboard')
    await p.waitForSelector('#calls svg')
    for(const [app,n] of [['demo-orders',4],['product-a',2]]){
      await p.selectOption('#app',app)
      const response=p.waitForResponse(r=>r.url().includes('/admin/dashboard?')&&r.url().endsWith('targetApplicationId='+app))
      await p.click('#query')
      const r=await response
      assert.equal(r.status(),200)
      const body=responses[app]=await r.json()
      assert.equal(body.targetApplicationId,app)
      assert.equal(body.totals.calls,n)
      assert.equal(body.totals.succeeded,n)
      await p.waitForSelector('#calls svg')
      await p.screenshot({path:out+'/dashboard-'+app+'.png',fullPage:true})
    }
    fs.writeFileSync(out+'/dashboard.json',JSON.stringify(responses,null,2)+'\n')
  }finally{await browser.close()}
})()
