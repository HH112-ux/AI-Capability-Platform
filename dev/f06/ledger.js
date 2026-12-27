export const day = () => new Date().toISOString().slice(0,10)
export function amount(value) {
  if (value === null) return '未知'
  if (typeof value !== 'string' || !/^-?\d+$/.test(value)) throw new Error()
  const digits = value.replace('-', '').padStart(7,'0')
  return (value.startsWith('-') ? '−' : '') + digits.slice(0,-6) + '.' + digits.slice(-6)
}

export async function api(actor, path, body, signal) {
  const timeout = AbortSignal.timeout(12000)
  const response = await fetch('/api/v1/apps/' + actor + '/admin/' + path, {
    credentials:'omit', cache:'no-store', redirect:'error',
    signal: signal ? AbortSignal.any([signal,timeout]) : timeout,
    ...(body && {method:'POST',headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)})
  })
  if (response.status !== 200) {
    const error = await response.json().catch(() => null)
    throw Object.assign(new Error(), {status:response.status, code:error?.code})
  }
  return response.json()
}

export function ledgerLink(actor, run) {
  const link = document.createElement('a')
  link.href = '/billing#' + new URLSearchParams({actor, run})
  link.textContent = run ? '核对单笔用量与账本 →' : '查看当前预算 →'
  link.className = 'ledgerLink'
  return link
}

export async function refreshQuota(box, actor, capability) {
  const note = document.createElement('span')
  note.textContent = '正在核对当前预算…'
  box.append(note, ledgerLink(actor, ''))
  try {
    const today = day()
    const {budgets:b} = await api(actor, 'apps/' + actor + '/billing?from=' + today + '&to=' + today)
    const row = b.bindings.find(item => item.capabilityId === capability)
    // The original error element's children are removed on app changes or a new submission.
    note.textContent = '预算余额不足或超出单次上限，请核对活动修订。' +
      (row ? b.currency + ' 单次上限 ' + amount(row.perRunLimitMicrounits) +
        ' · 绑定日余额 ' + amount(row.daily.remainingMicrounits) : '未找到活动绑定。')
  } catch {
    note.textContent = '当前预算不可见，请联系管理员核对余额与单次上限。'
  }
}
