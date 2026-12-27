import {api, amount} from './ledger.js'
import {usageInfo} from './usage.js'

const $ = id => document.getElementById(id)
const dialog = document.querySelector('dialog')
const hash = new URLSearchParams(location.hash.slice(1))
const archive = $('mode').textContent.includes('只读')
const uuid = /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i
const states = {RESERVED:'预留中', RELEASED:'已释放', RECONCILING:'待核对，预留仍占用',
  SETTLED:'内部已结算', LATE_SETTLED:'迟到回执已结算', INCONSISTENT:'账本异常，请人工核对'}
const types = {RESERVATION:'预留', RELEASE:'释放', RECONCILIATION:'待核对', SETTLEMENT:'内部结算'}
const messages = {400:'参数无效，请检查筛选条件。',401:'身份已过期，请重新认证。',
  403:'权限不足，请核对管理身份、应用状态与授权。',404:'应用或任务不可见，请核对 ID 和授权范围。',
  409:'修订冲突，请重新核对当前配置。',422:'配置未通过校验，请重新核对。'}
let request, detail, editor, busy = false

function el(tag, text, cls) {
  const item = document.createElement(tag)
  if (text != null) item.textContent = text
  if (cls) item.className = cls
  return item
}

function notice(message = '', bad = false) {
  $('notice').hidden = !message
  $('notice').textContent = message
  $('notice').className = bad ? 'error' : ''
}

function reset() {
  request?.abort()
  detail?.abort()
  dialog.close()
  editor = null
  $('run').value = ''
  $('change').reset()
  for (const name of ['basis','models','conflict','balances','currencies','receipt','clock','warning']) {
    $(name).replaceChildren()
  }
  $('workspace').hidden = true
  notice()
}

function fail(e) {
  reset()
  if ([401,403].includes(e.status)) $('target').replaceChildren()
  notice(messages[e.status] ? e.status + ' · ' + messages[e.status] :
    '无法核实回执。请先重查预算及绑定修订，勿重复提交。', true)
}

function values(parent, fields) {
  const group = el('div', null, 'values')
  for (const [title, value] of fields) {
    const item = el('div')
    item.append(el('small',title), el('strong',amount(value),value === null ? 'problem' : 'known'))
    group.append(item)
  }
  parent.append(group)
}

function currencies(list) {
  if (!list.length) $('currencies').append(el('p','此日期范围内没有调用记录。','money'))
  for (const m of list) {
    const box = el('div',null,'money')
    box.append(el('h3', m.currency + '　' + m.runs + ' 次调用'))
    values(box, [['费率估算',m.estimatedMicrounits],['内部结算',m.settledMicrounits],
      ['历史预留',m.reservedMicrounits],['显式释放',m.releasedMicrounits],['仍占用',m.outstandingMicrounits]])
    box.append(el('small','预留中 ' + m.reservedRuns + ' · 已释放 ' + m.releasedRuns + ' · 待核对 ' +
      m.pendingRuns + ' · 已结算 ' + m.settledRuns + '（含迟到 ' + m.lateRuns + '）'))
    if (m.unknownCostRuns) box.append(el('p',m.unknownCostRuns + ' 次费用未知，金额仅含已知部分。','problem'))
    if (m.inconsistentRuns) box.append(el('p',m.inconsistentRuns + ' 次账本异常，请人工核对。','problem'))
    $('currencies').append(box)
  }
}

function balances(ctx, b) {
  $('clock').textContent = b.currency + ' · ' + b.asOf + ' · ' + b.timeZone
  const warnings = []
  if (!b.active) warnings.push('应用已停用，仅可查阅历史。')
  if (!b.currencyConsistent) warnings.push('历史涉及不同币种，仅展示配置上限，已用、预留和余额未知。')
  if (archive) warnings.push('历史库只读。')
  function row(name, balance, item) {
    const block = el('div',null,'balance')
    const label = el('div')
    label.append(el('strong',name))
    if (item) {
      label.append(el('small','v' + item.version + ' · 版本内编号 ' + item.bindingRevision),
        el('small','单次上限 ' + amount(item.perRunLimitMicrounits)))
    }
    block.append(label)
    for (const [title,key] of [['上限','limit'],['已用','spent'],['预留','reserved'],['剩余','remaining']]) {
      const field = el('div')
      const value = key === 'limit' || b.currencyConsistent ? balance[key + 'Microunits'] : null
      const exhausted = key === 'remaining' && value !== null && BigInt(value) <= 0n
      if (exhausted) warnings.push(name + ' 余额不足。')
      field.append(el('small',title),el('b',amount(value),exhausted ? 'problem' : ''))
      block.append(field)
    }
    if (item && !archive && b.active && b.currencyConsistent &&
        ['text-generation','structured-extraction'].includes(item.capabilityId)) {
      const button = el('button','调整上限')
      button.dataset.cap = item.capabilityId
      button.onclick = () => edit(ctx,item,b.currency)
      block.append(button)
    }
    $('balances').append(block)
  }
  row('租户总预算', b.tenant)
  row('应用日预算', b.application)
  for (const item of b.bindings) row(item.capabilityId, item.daily, item)
  $('warning').hidden = !warnings.length
  $('warning').textContent = warnings.join(' ')
}

async function inspect(ctx) {
  detail?.abort()
  detail = new AbortController()
  const {signal} = detail
  const id = $('run').value.trim().toLowerCase()
  const box = $('receipt')
  if (!uuid.test(id)) {
    box.textContent = '请输入完整的 Run ID。'
    return
  }
  box.textContent = '正在读取账本…'
  try {
    const r = await api(ctx.actor, ctx.base + '/billing/runs/' + id, null, signal)
    if (signal.aborted) return
    if (r.runId !== id || !Object.hasOwn(states,r.state)) throw new Error()
    const settlement = r.entries.find(e => e.type === 'SETTLEMENT')
    box.replaceChildren(el('h3', states[r.state] + ' · ' + r.currency),
      el('code', id), el('p',r.capabilityId + ' v' + r.version + ' · 版本内编号 ' + r.bindingRevision + ' · ' + r.status))
    const known = r.costStatus === 'ESTIMATED'
    values(box,[['费率估算',known ? r.estimatedMicrounits : null],
      ['内部结算',known && settlement ? settlement.amountMicrounits : null]])
    if (!known) box.append(el('p','费用未知。预留及结算占位不能作为实际消费。','problem'))
    for (const e of r.entries) {
      const value = !known && e.type === 'SETTLEMENT' ? null : e.amountMicrounits
      box.append(el('code',e.recordedAt + '　' + (types[e.type] ?? e.type) + '　' + amount(value)))
    }
    // Only request task usage under the task owner's own application context.
    if (ctx.actor === ctx.target) {
      const res = await fetch('/api/v1/apps/' + ctx.actor + '/runs/' + id,
        {credentials:'omit',redirect:'error',cache:'no-store',signal:AbortSignal.any([signal,AbortSignal.timeout(10000)])})
      if ([401,403].includes(res.status)) throw {status:res.status}
      if (!res.ok) return
      const run = await res.json()
      if (signal.aborted || run.runId !== id) return
      const u = usageInfo(run)
      box.append(el('p','Token · ' + u.label + '　输入 ' + u.input + '　输出 ' + u.output))
    }
  } catch(e) {
    if (signal.aborted) return
    if ([401,403].includes(e.status)) return fail(e)
    box.textContent = messages[e.status] ?? '无法核实此笔账本，请重新查询。'
  }
}

async function query(directory = false, run = '') {
  reset()
  request = new AbortController()
  const {signal} = request
  const actor = $('actor').value
  const from = $('from').value, to = $('to').value
  const days = ($('to').valueAsNumber - $('from').valueAsNumber) / 86400000 + 1
  if (!$('range').checkValidity() || days < 1 || days > 93) {
    notice('请选择有效的 UTC 日期，含首尾共 1 至 93 天。',true)
    return
  }
  notice('正在核对授权范围与账本…')
  try {
    if (directory || !$('target').value) {
      $('target').replaceChildren()
      const list = await api(actor,'applications',null,signal)
      if (signal.aborted) return
      for (const a of list.applications) {
        if (!/^[a-z0-9][a-z0-9-]{0,127}$/.test(a.applicationId)) throw new Error()
        $('target').add(new Option(a.applicationId + (a.active ? '' : '（停用）'),a.applicationId))
      }
      $('target').value = actor
    }
    const target = $('target').value
    if (!target) throw {status:404}
    const ctx = {actor,target,base:'apps/' + target,signal}
    const r = await api(actor,ctx.base + '/billing?' + new URLSearchParams({from,to}),null,signal)
    if (signal.aborted) return
    if (r.from !== from || r.to !== to || r.targetApplicationId !== target) throw new Error()
    currencies(r.currencies)
    balances(ctx,r.budgets)
    $('run').value = run
    $('lookup').onsubmit = e => {e.preventDefault();inspect(ctx)}
    $('workspace').hidden = false
    notice()
    if (run) await inspect(ctx)
    return !signal.aborted
  } catch(e) {
    if (!signal.aborted) fail(e)
  }
}

function lock(locked) {
  busy = locked
  $('workspace').inert = locked
  $('change').inert = locked
  $('range').inert = locked
  $('actor').disabled = locked
  $('close').disabled = locked
}

async function settings(ctx, capability) {
  const path = ctx.base + '/capabilities/' + capability
  const [snapshot,deployments] = await Promise.all([
    api(ctx.actor,path + '/bindings',null,ctx.signal),
    api(ctx.actor,ctx.base + '/deployments',null,ctx.signal)
  ])
  const c = snapshot.current
  const allowed = new Set(deployments.map(d => d.reference))
  if (snapshot.historyComplete !== true || c?.status !== 'ACTIVE' ||
      ![c.revision,Number(c.bindingRevision),c.version,c.timeoutSeconds,c.maximumOutputTokens,
        c.budgetLimit,c.dailyBudgetLimit].every(n => Number.isSafeInteger(n) && n > 0) ||
      ![c.textModel,c.extractionModel].every(name => name && allowed.has(name)) ||
      !/^[a-f0-9]{64}$/.test(c.contractHash)) throw new Error()
  return c
}

async function edit(ctx,item,currency) {
  if (busy) return
  lock(true)
  detail?.abort()
  notice()
  try {
    const c = await settings(ctx,item.capabilityId)
    if (ctx.signal.aborted) return
    if (c.version !== item.version || c.bindingRevision !== String(item.bindingRevision) ||
        String(c.budgetLimit) !== item.perRunLimitMicrounits || String(c.dailyBudgetLimit) !== item.daily.limitMicrounits) {
      if (await query()) notice('当前绑定已变化，已刷新预算。请重新核对。',true)
      return
    }
    editor = {ctx,c,item}
    $('change').reset()
    $('basis').textContent = ctx.target + ' · ' + item.capabilityId + ' v' + c.version + ' · 生效修订 ' + c.revision + ' · ' + currency
    $('models').textContent = '保留模型 ' + c.textModel + ' / ' + c.extractionModel + '，输出上限 ' +
      c.maximumOutputTokens + ' Token，超时 ' + c.timeoutSeconds + ' 秒。'
    $('single').value = amount(item.perRunLimitMicrounits)
    $('daily').value = amount(item.daily.limitMicrounits)
    $('conflict').hidden = true
    $('activate').disabled = false
    dialog.showModal()
  } catch(e) {
    if (!ctx.signal.aborted) fail(e)
  } finally {lock(false)}
}

function micros(text) {
  if (!/^(?:0|[1-9]\d{0,2})(?:\.\d{1,6})?$/.test(text)) return null
  const [whole,part=''] = text.split('.')
  const n = Number(whole + part.padEnd(6,'0'))
  return n >= 1 && n <= 100000000 ? n : null
}

$('change').onsubmit = async e => {
  e.preventDefault()
  if (!editor || busy || $('activate').disabled) return
  const {ctx,c,item} = editor
  const budgetLimit = micros($('single').value), dailyBudgetLimit = micros($('daily').value)
  const systemPrompt = $('prompt').value
  $('conflict').hidden = false
  if (!budgetLimit || !dailyBudgetLimit || !systemPrompt.trim() || !$('confirm').checked ||
      (budgetLimit === c.budgetLimit && dailyBudgetLimit === c.dailyBudgetLimit)) {
    $('conflict').textContent = '请修改至少一个上限，检查金额范围及完整提示词。'
    return
  }
  if (!confirm(ctx.target + ' · ' + item.capabilityId + ' · 基于修订 ' + c.revision +
    ' 激活完整新配置？单次 ' + $('single').value + '，每日 ' + $('daily').value)) return
  const {textModel,extractionModel,maximumOutputTokens,timeoutSeconds} = c
  const body = {textModel,extractionModel,maximumOutputTokens,timeoutSeconds,systemPrompt,
    budgetLimit,dailyBudgetLimit,expectedRevision:c.revision}
  lock(true)
  try {
    const path = ctx.base + '/capabilities/' + item.capabilityId + '/versions/' + c.version + '/activate'
    let result
    try {
      result = await api(ctx.actor,path,body,ctx.signal)
    } catch(error) {
      if (error.status !== 409 || error.code !== 'BINDING_REVISION_CONFLICT') throw error
      const latest = await settings(ctx,item.capabilityId)
      if (ctx.signal.aborted) return
      $('activate').disabled = true
      $('confirm').checked = false
      $('conflict').textContent = '409 · 修订冲突。当前修订 ' + latest.revision + '，单次 ' +
        amount(String(latest.budgetLimit)) + '，每日 ' + amount(String(latest.dailyBudgetLimit)) +
        '。草稿已保留，未自动重试。请关闭并重新核对。'
      return
    }
    if (ctx.signal.aborted) return
    const read = await settings(ctx,item.capabilityId)
    if (ctx.signal.aborted) return
    if (result.status !== 'ACTIVE' || result.revision !== c.revision + 1 || read.revision !== result.revision ||
        read.bindingRevision !== String(result.bindingRevision) || read.contractHash !== result.contractHash ||
        read.version !== c.version || read.dailyBudgetLimit !== dailyBudgetLimit || read.budgetLimit !== budgetLimit) {
      throw new Error()
    }
    if (await query()) notice(ctx.target + ' · ' + item.capabilityId + ' 已激活修订 ' + read.revision +
      ' · 版本内编号 ' + read.bindingRevision + ' · ' + read.contractHash)
  } catch(error) {
    if (!ctx.signal.aborted) fail(error)
  } finally {lock(false)}
}

dialog.oncancel = e => { if (busy) e.preventDefault() }
dialog.onclose = () => {
  if (!editor) return
  const reload = $('activate').disabled
  editor = null
  $('change').reset()
  if (reload) query()
}
$('close').onclick = () => dialog.close()
$('actor').onchange = () => { $('target').replaceChildren(); query(true) }
$('target').onchange = () => query()
$('run').oninput = () => {detail?.abort();$('receipt').replaceChildren()}
for (const id of ['from','to']) $(id).oninput = () => {reset();notice('日期已更改，点击查询更新账本。')}
$('range').onsubmit = e => {e.preventDefault(); query()}
$('range').noValidate = true
window.addEventListener('pagehide',reset)
window.addEventListener('pageshow',e => {if (e.persisted) location.reload()})
if (['product-b','demo-orders'].includes(hash.get('actor'))) $('actor').value = hash.get('actor')
query(true,hash.get('run') || '')
