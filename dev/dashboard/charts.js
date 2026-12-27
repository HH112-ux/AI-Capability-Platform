const colors = ['#098779', '#5275d6', '#e39a35', '#8796a5', '#a165ad', '#c96d65']
const ns = 'http://www.w3.org/2000/svg'
export const count = value => value == null ? '未知' : value.toLocaleString('zh-CN')
export const percent = value => value == null ? '无终态' : (value * 100).toFixed(2) + '%'

export function element(tag, text, cls) {
  const node = document.createElement(tag)
  if (text != null) node.textContent = text
  if (cls) node.className = cls
  return node
}

function draw(parent, tag, attrs, text) {
  const node = document.createElementNS(ns, tag)
  for (const [key, value] of Object.entries(attrs)) node.setAttribute(key, value)
  if (text != null) node.textContent = text
  parent.append(node)
  return node
}

function key(text, i) {
  const label = element('span', text)
  const mark = element('i')
  mark.style.backgroundColor = colors[i % colors.length]
  label.prepend(mark)
  return label
}

export function models(box, data) {
  const {models, dispatches, retryAttempts, attributedCalls, runsWithoutSnapshot} = data
  const missing = data.totals.calls - attributedCalls
  box.nextElementSibling.textContent = '分派 ' + count(dispatches) + ' 次 · 重试 ' + count(retryAttempts) +
    ' 次 · 未归属 ' + count(missing) + ' 次（无快照 ' + count(runsWithoutSnapshot) +
    '，末次缺名 ' + count(missing - runsWithoutSnapshot) + '）'
  box.replaceChildren()
  if (!attributedCalls) {
    box.textContent = '暂无已归属模型的调用'
    return
  }
  const ring = draw(box, 'svg', {viewBox:'0 0 180 180', 'aria-hidden':true})
  const list = element('ul', null, 'modelList')
  const header = element('li', null, 'modelHead')
  for (const field of ['模型', '调用', '分派', '占比']) header.append(element('span', field))
  list.append(header)
  box.append(list)
  let offset = 0
  const title = draw(ring, 'text', {x:90,y:90,class:'ringNumber'}, count(attributedCalls))
  const hint = draw(ring, 'text', {x:90,y:111}, '已归属调用')
  for (const [i, model] of models.entries()) {
    const length = model.calls / attributedCalls * 100
    const gap = models.length === 1 ? 0 : Math.min(.45, length * .12)
    const arc = draw(ring, 'circle', {cx:90,cy:90,r:73,transform:'rotate(-90 90 90)',
      pathLength:100,stroke:colors[i % colors.length], 'stroke-width':22,
      'stroke-linecap':'butt', 'stroke-dasharray':(length - gap) + ' 100', 'stroke-dashoffset':-offset})
    offset += length
    const row = element('li')
    row.tabIndex = 0
    row.append(key(model.model, i), element('span', count(model.calls)), element('span', count(model.dispatches)),
      element('strong', percent(model.share)))
    list.append(row)
    function highlight(active) {
      arc.setAttribute('stroke-width', active ? 28 : 22)
      row.classList.toggle('active', active)
      title.textContent = active ? percent(model.share) : count(attributedCalls)
      hint.textContent = active ? count(model.calls) + ' 次调用' : '已归属调用'
    }
    row.onpointerenter = arc.onpointerenter = row.onfocus = () => highlight(true)
    row.onpointerleave = arc.onpointerleave = row.onblur = () => highlight(false)
  }
}

// Display labels keep the exact value strings. Only SVG coordinates use floating point.
function axis(max, mode) {
  if (mode === 'rate') return [100, n => n + '%']
  const scale = 10 ** Math.floor(Math.log10((max || 4) / 4))
  let step = [1, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10].find(n => n * scale * 4 >= max) * scale
  if (mode !== 'money') step = Math.max(1, Math.ceil(step))
  return [step * 4, n => n >= 10000 ? +(n / 10000).toPrecision(3) + '万' : String(+n.toPrecision(4))]
}

export function trend(box, days, series, note, mode, empty) {
  box.previousElementSibling.replaceChildren(...series.map((s,i) => key(s.legend, i)))
  const values = series.map(s => days.map(s.get))
  const known = values.flat().filter(v => v != null)
  box.replaceChildren()
  if (!known.length) {
    box.append(element('span', empty))
    return
  }
  const [limit, format] = axis(Math.max(...known), mode)
  const width = box.clientWidth, left = Math.max(35, format(limit).length * 7 + 12)
  const bottom = 151, end = width - 20, size = days.length
  const slot = (end - left) / size
  const bars = mode === 'calls'
  const x = i => bars || size === 1 ? left + slot * (i + .5) : left + (end - left) * i / (size - 1)
  const y = n => bottom - 137 * n / limit
  const svg = draw(box, 'svg', {viewBox:'0 0 ' + width + ' 180','aria-hidden':true})
  for (let i = 0; i <= 4; i++) {
    const n = limit * i / 4
    draw(svg, 'line', {x1:left,y1:y(n),x2:end,y2:y(n),stroke:'#e4ebef','stroke-width':1})
    draw(svg, 'text', {x:left - 8,y:y(n) + 4,'text-anchor':'end'}, format(n))
  }
  const spacing = bars ? slot : (end - left) / (size - 1)
  const ticks = size === 1 ? 1 : Math.floor((size - 1) / Math.ceil(49 / spacing)) + 1
  for (let t = 0; t < ticks; t++) {
    const i = ticks === 1 ? 0 : Math.round(t * (size - 1) / (ticks - 1))
    draw(svg, 'text', {x:x(i), y:174}, days[i].date.slice(5).replace('-', '/'))
  }
  values.forEach((column, j) => {
    const color = colors[j]
    let path = ''
    column.forEach((n,i) => {
      if (n == null) return
      if (bars) {
        const w = Math.min(34, slot * .6)
        draw(svg, 'rect', {x:x(i) - w/2,y:y(n),width:w,height:bottom - y(n),rx:Math.min(w/5,4),fill:color})
      } else {
        path += (column[i-1] == null ? 'M' : 'L') + x(i) + ' ' + y(n)
      }
    })
    if (!bars) {
      draw(svg, 'path', {d:path,stroke:color,'stroke-width':2.4,'stroke-dasharray':j ? '6 4' : 'none'})
      column.forEach((n,i) => {
        if (n != null && (size < 32 || column[i-1] == null || column[i+1] == null)) {
          draw(svg, 'circle', {cx:x(i),cy:y(n),r:j ? 2.5 : 3.5,fill:j ? color : 'white',stroke:color})
        }
      })
    }
  })
  const cursor = draw(svg, 'line', {y1:9,y2:bottom,stroke:'#587d86','stroke-width':1,'stroke-dasharray':'4 3'})
  const tip = element('div', null, 'tip')
  const slider = element('input')
  slider.type = 'range'
  slider.min = 0
  slider.max = size - 1
  slider.value = 0
  slider.setAttribute('aria-label', box.parentElement.querySelector('h2').textContent + '，按左右键查看每日数值')
  box.append(tip, slider)
  function show(index) {
    const i = Math.min(size - 1, Math.max(0, index))
    slider.value = i
    const day = days[i]
    tip.replaceChildren(element('strong', day.date), ...series.map((s,j) => key(s.label + '  ' + s.text(day),j)),
      element('div', note(day)))
    slider.setAttribute('aria-valuetext', tip.innerText)
    tip.hidden = false
    tip.style.left = Math.min(width - tip.offsetWidth, Math.max(0, x(i) - tip.offsetWidth / 2)) + 'px'
    cursor.setAttribute('x1', x(i))
    cursor.setAttribute('x2', x(i))
    cursor.style.visibility = 'visible'
  }
  function hide() {
    tip.hidden = true
    cursor.style.visibility = 'hidden'
  }
  slider.oninput = slider.onfocus = () => show(+slider.value)
  slider.onpointermove = slider.onpointerdown = slider.onpointerup = e => {
    const px = e.clientX - box.getBoundingClientRect().left
    show(bars ? Math.floor((px - left) / slot) : Math.round((px - left) / (end - left) * (size - 1)))
  }
  slider.onpointerleave = e => { if (e.pointerType === 'mouse') hide() }
  slider.onblur = hide
  slider.onkeydown = e => { if (e.key === 'Escape') hide() }
  hide()
}
