import { count, percent, element, trend, models } from './charts.js'

const $ = id => document.getElementById(id)
const metrics = document.querySelector('.kpis')
const dialog = document.querySelector('dialog')
const actor = () => $('actor')?.value ?? 'product-a'
const blankApp = () => new Option('全部授权应用', '')
let current, request

function amount(value) {
  if (value == null) return '未知'
  const digits = value.padStart(7,'0')
  return BigInt(digits.slice(0,-6)).toLocaleString('zh-CN') + '.' + digits.slice(-6)
}

function card(title, value, note, partial = false) {
  const node = element('div', null, 'panel metric')
  node.append(element('span', title + (partial ? ' · 不完整' : ''), partial ? 'partial' : ''),
    element('strong', value), element('small', note))
  metrics.append(node)
}

function selected(id) {
  return $(id).querySelector('[aria-pressed=true]').textContent
}

function render() {
  if (!current || !$('calls').clientWidth) return
  const {daily, totals} = current
  const rate = selected('activity') === '成功率'
  const group = selected('usage') === '已确认' ? 'confirmed' : 'estimated'
  const currency = $('currency').value
  const cost = day => day.costs.find(c => c.currency === currency)
  const money = cost(totals)
  const fraction = d => '成功 ' + count(d.succeeded) + ' / 终态 ' + count(d.terminal)
  metrics.replaceChildren()
  card('调用量', count(totals.calls), '分派 ' + count(current.dispatches) + ' 次 · 重试 ' + count(current.retryAttempts) + ' 次')
  card('成功率', percent(totals.successRate), fraction(totals))
  for (const [label, field] of [['输入', 'inputTokens'], ['输出', 'outputTokens']]) {
    card(label + ' Token · 已确认', count(totals.confirmed[field]),
      (totals.estimated.runs ? '估算 ' + count(totals.estimated[field]) : '无估算回执') +
      (totals.unknownTokenRuns ? ' · 未知 ' + count(totals.unknownTokenRuns) + ' 次' : ''))
  }
  card('费率估算 · ' + (currency || '无币种'), amount(money?.estimatedMicrounits),
    '内部结算 ' + amount(money?.settledMicrounits), money?.unknownRuns)
  $('activityTitle').textContent = selected('activity') + '趋势'
  const calls = rate
    ? {legend:'成功率 (%)', label:'成功率', get:d => d.successRate == null ? null : d.successRate * 100,
       text:d => percent(d.successRate)}
    : {legend:'已受理 Run (次)', label:'调用量', get:d => d.calls, text:d => count(d.calls)}
  trend($('calls'), daily, [calls], fraction, rate ? 'rate' : 'calls', '无终态 Run，暂无成功率')
  const tokenSeries = [['输入','inputTokens'], ['输出','outputTokens']].map(([label, field]) => ({
    label, legend:label + ' ' + count(totals[group][field]), get:d => d[group][field],
    text:d => count(d[group][field])
  }))
  trend($('tokens'), daily, tokenSeries, d => '用量未知 ' + count(d.unknownTokenRuns) + ' 次',
    'tokens', '暂无' + selected('usage') + ' Token 回执')
  $('tokenNote').textContent = selected('usage') + ' ' + count(totals[group].runs) + ' 次 · 用量未知 ' +
    count(totals.unknownTokenRuns) + ' 次'
  const expenses = [['费率估算','estimatedMicrounits'], ['内部结算','settledMicrounits']].map(([label,field]) => ({
    label, legend:label + ' ' + amount(money?.[field]), text:d => amount(cost(d)?.[field]),
    get:d => cost(d)?.[field] == null ? null : Number(cost(d)[field]) / 1e6
  }))
  trend($('cost'), daily, expenses,
    d => currency + (cost(d) ? ' · 未知 ' + count(cost(d).unknownRuns) + ' 次' : ' · 当日无记录'),
    'money', money ? '费用未知' : '暂无费用记录')
  $('costNote').textContent = (money?.unknownRuns ? '不完整 · ' + count(money.unknownRuns) + ' 次费用未知。' : '') +
    '两项有重叠，不可相加，均非供应商账单。'
}

function clear() {
  request?.abort()
  current = null
  $('results').hidden = true
  for (const node of document.querySelectorAll('.kpis,.plot,.legend,#models,#modelNote,#costNote,#tokenNote,#currency')) {
    node.replaceChildren()
  }
}

function notice(title, detail, retry = false) {
  $('notice').hidden = false
  $('message').textContent = title
  $('hint').textContent = detail
  $('retry').hidden = !retry
}

const errors = {
  400:['筛选参数有误', '请检查日期范围与所选应用。'],
  401:['需要认证', '请重新登录管理后台后重试。'],
  403:['无权查看数据看板', '需要应用目录读取或管理权限，以及看板读取权限。'],
  404:['应用不可用', '请重置筛选并重新获取授权范围。']
}

const integer = n => Number.isSafeInteger(n) && n >= 0
const ratio = (rate, n, total) => total === 0 ? rate === null :
  Number.isFinite(rate) && Math.abs(rate - n / total) <= .00000051

function validBucket(d) {
  return [d.calls, d.succeeded, d.terminal, d.unknownTokenRuns].every(integer) &&
    d.succeeded <= d.terminal && d.terminal <= d.calls && ratio(d.successRate, d.succeeded, d.terminal) &&
    [d.confirmed,d.estimated].every(g => integer(g.runs) &&
      [g.inputTokens,g.outputTokens].every(n => g.runs ? integer(n) : n === null)) &&
    d.confirmed.runs + d.estimated.runs + d.unknownTokenRuns === d.calls &&
    d.costs.every(c => typeof c.currency === 'string' && c.currency && integer(c.unknownRuns) &&
      [c.estimatedMicrounits,c.settledMicrounits].every(v =>
        v === null || (typeof v === 'string' && /^\d+$/.test(v) && Number.isFinite(Number(v)))))
}

async function query() {
  const from = $('from').value, to = $('to').value, target = $('app').value
  const length = ($('to').valueAsNumber - $('from').valueAsNumber) / 86400000 + 1
  clear()
  if (!$('filters').checkValidity() || length < 1 || length > 93) {
    notice('日期范围有误', '请选择有效的 UTC 日期，起止顺序正确且含首尾共 1 至 93 天。')
    return
  }
  const params = new URLSearchParams({from, to})
  if (target) params.set('targetApplicationId', target)
  notice('正在查询…', '正在读取合成数据。')
  request = new AbortController()
  const {signal} = request
  const endpoint = '/api/v1/apps/' + actor() + '/admin/dashboard'
  let error
  try {
    const res = await fetch(endpoint + '?' + params, {signal:AbortSignal.any([signal,AbortSignal.timeout(10000)]),
      cache:'no-store', redirect:'error', credentials:'omit'})
    if (!res.ok) {
      error = errors[res.status]
      throw new Error()
    }
    const data = await res.json()
    if (signal.aborted) return
    if (data.from !== from || data.to !== to || data.targetApplicationId !== (target || null) ||
        !Array.isArray(data.applicationIds) || (target && !data.applicationIds.includes(target)) ||
        !validBucket(data.totals) || data.daily.length !== length || data.daily.some((day,i) =>
          !validBucket(day) || day.date !== new Date(Date.parse(from) + i * 86400000).toISOString().slice(0,10)) ||
        ![data.dispatches, data.retryAttempts, data.attributedCalls, data.runsWithoutSnapshot].every(integer) ||
        data.dispatches - data.retryAttempts !== data.totals.calls - data.runsWithoutSnapshot ||
        data.attributedCalls + data.runsWithoutSnapshot > data.totals.calls ||
        data.models.some(m => !m.model || !integer(m.calls) || !m.calls || !integer(m.dispatches) ||
          m.calls > m.dispatches || !ratio(m.share,m.calls,data.attributedCalls)) ||
        data.models.reduce((sum,m) => sum + m.calls, 0) !== data.attributedCalls) throw new Error()
    $('app').replaceChildren(blankApp(), ...data.applicationIds.map(id => new Option(id,id)))
    $('app').value = target
    if (!data.totals.calls) {
      notice('暂无调用记录', '请调整日期或应用，或点击重置查看合成数据。')
      return
    }
    $('currency').replaceChildren(...data.totals.costs.map(c => new Option(c.currency,c.currency)))
    $('currency').disabled = !data.totals.costs.length
    $('notice').hidden = true
    $('results').hidden = false
    current = data
    models($('models'), data)
    render()
  } catch {
    if (signal.aborted) return
    clear()
    const lostScope = [errors[401], errors[403], errors[404]].includes(error)
    if (lostScope) $('app').replaceChildren(blankApp())
    const [title, detail] = error ?? ['查询失败', '服务暂不可用或数据格式异常，请稍后重试。']
    notice(title, detail, !lostScope)
  }
}

function select(button) {
  for (const other of button.parentNode.children) other.setAttribute('aria-pressed', other === button)
}

for (const button of document.querySelectorAll('.switch button')) {
  button.onclick = () => { select(button); render() }
}
$('currency').onchange = render
$('explain').onclick = () => dialog.showModal()
$('close').onclick = () => dialog.close()
$('retry').onclick = query
$('filters').noValidate = true
$('filters').onsubmit = e => { e.preventDefault(); query() }
$('filters').oninput = () => { clear(); notice('筛选条件已更改', '点击查询以更新看板。') }
if ($('actor')) $('actor').onchange = () => {
  $('app').replaceChildren(blankApp())
  query()
}
$('resetFilters').onclick = () => {
  const previous = actor()
  $('filters').reset()
  if ($('actor')) $('actor').value = previous
  $('app').value = ''
  for (const group of document.querySelectorAll('.switch')) select(group.firstElementChild)
  query()
}
new ResizeObserver(render).observe(document.querySelector('main'))
window.addEventListener('pagehide',clear)
window.addEventListener('pageshow',e => {if (e.persisted) location.reload()})
query()
