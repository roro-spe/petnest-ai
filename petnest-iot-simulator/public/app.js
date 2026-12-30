const el = id => document.getElementById(id)
const statusText = { local: '未发送', sending: '发送中', accepted: '已接收', duplicate: '重复已确认',
  partial: '部分接收', rejected: '接收方拒绝', unknown: '结果未知', busy: '上一组仍在发送' }
const scenarios = { normal: '正常波动', fixed: '固定数值', highTemperature: '高温', highHumidity: '高湿', recovery: '恢复正常', manual: '手动采样' }
const time = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false })
const displayTime = value => value ? time.format(new Date(value)) : '—'
const num = value => value == null ? '—' : value.toFixed(2).replace(/(\.\d)0$/, '$1')
let state, active, shown = '', metric = 'temperature', revision = 0, working = false, refreshing = false
const cards = new Map()

function element(tag, text, className) {
  const node = document.createElement(tag)
  if (text != null) node.textContent = text
  if (className) node.className = className
  return node
}

async function api(path, data, method = 'POST') {
  const response = await fetch('/api' + path, data === undefined ? { signal: AbortSignal.timeout(6500) } : {
    method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data), signal: AbortSignal.timeout(6500)
  })
  const result = await response.json()
  if (!response.ok) throw Error(result.message ?? '操作未完成。')
  return result
}
function announce(message, error = false) {
  el('notice').hidden = !message
  el('notice').dataset.error = error
  el('notice').textContent = message
}

function renderDevice(device) {
  if (!cards.has(device.id)) {
    const button = element('button', null, 'device')
    const heading = element('span', device.room)
    const badge = element('span', null, 'badge')
    const top = element('span', null, 'card-top')
    top.append(heading, badge)
    const temp = element('strong'), humidity = element('strong')
    const line = element('span', null, 'readouts')
    for (const [value, unit] of [[temp, '°C'], [humidity, '%RH']]) {
      const reading = element('span')
      reading.append(value, element('small', unit))
      line.append(reading)
    }
    button.append(top, element('span', device.name, 'name'), line)
    button.addEventListener('click', () => {
      active = device.id
      revision++
      render()
      el('chart').textContent = '正在读取采样…'
      el('samples').replaceChildren()
      void refresh()
    })
    el('devices').append(button)
    cards.set(device.id, { button, badge, temp, humidity })
  }
  const { button, badge, temp, humidity } = cards.get(device.id)
  button.setAttribute('aria-pressed', String(active === device.id))
  badge.textContent = device.running ? '采样中' : '已停报'
  badge.dataset.on = device.running
  temp.textContent = num(device.latest?.temperature)
  humidity.textContent = num(device.latest?.humidity)
}

function render() {
  if (!state || !active) return
  state.devices.forEach(renderDevice)
  const device = state.devices.find(item => item.id === active)
  const target = state.target
  el('chart-caption').textContent = `${device.room} · ${device.externalId} · 最近采样 ${displayTime(device.latest?.sampleAt)}`
  el('control-caption').textContent = device.name + ' · ' + scenarios[device.scenario]
  el('device-status').textContent = device.running ? '采样中' : '已停报'
  el('device-status').dataset.on = device.running
  el('toggle').textContent = device.running ? '停止此设备' : '启动此设备'
  if (shown !== active) {
    shown = active
    el('scenario').value = device.scenario
    el('fixed-temp').value = device.fixed?.temperature ?? 26.5
    el('fixed-hum').value = device.fixed?.humidity ?? 62
    el('interval').value = device.intervalMs / 1000
    toggleFixed()
  }
  el('mode').textContent = target.enabled ? '发送至 PetNest demo' : '本地模拟'
  el('mode').dataset.on = target.enabled
  el('target-status').textContent = target.enabled ? '已开启' : '关闭'
  el('target-status').dataset.on = target.enabled
  el('target-caption').textContent = target.origin ?? '未配置接收地址'
  el('target-note').textContent = target.note ?? (target.configured
    ? '仅向所选专用设备发送。启用前会核对 PetNest demo 与设备绑定。'
    : '设置 PETNEST_DEMO_URL 和测试员工会话后重启，即可联调。')
  for (const control of [el('target-test'), el('target-toggle'), el('target-devices')]) control.disabled = !target.configured
  el('target-toggle').textContent = target.enabled ? '关闭发送' : '启用发送'
  if (!el('target-devices').querySelector('input')) {
    for (const item of state.devices) {
      const label = element('label'), input = element('input')
      input.type = 'checkbox'
      input.value = item.id
      input.checked = item.id === active
      label.append(input, document.createTextNode(item.room))
      el('target-devices').append(label)
    }
  }
  const delivery = device.lastDelivery
  el('receipt').textContent = delivery ? `${device.room} · ${displayTime(delivery.sampleAt)} · ${statusText[delivery.status]} · ` +
    delivery.metrics.map(item => `${item.metric === 'temperature' ? '温度' : '湿度'} ${statusText[item.status]}${item.http >= 400 ? ' (HTTP ' + item.http + ')' : ''}`).join(' / ') : ''
}

const svgNode = (tag, attributes, text) => {
  const node = document.createElementNS('http://www.w3.org/2000/svg', tag)
  for (const [key, value] of Object.entries(attributes)) node.setAttribute(key, value)
  if (text !== undefined) node.textContent = text
  return node
}
function renderHistory(readings) {
  const chart = el('chart')
  chart.replaceChildren()
  if (!readings.length) chart.textContent = '暂无读数。启动设备或生成一组手动数据。'
  else {
    const data = readings.map(row => [Date.parse(row.sampleAt), row[metric]])
    const low = Math.min(...data.map(row => row[1])), high = Math.max(...data.map(row => row[1]))
    const pad = Math.max((high - low) * .12, .5)
    const min = low - pad, max = high + pad
    const span = Math.max(1, data.at(-1)[0] - data[0][0])
    const x = unix => 54 + (unix - data[0][0]) * 630 / span
    const y = value => 213 - (value - min) * 181 / (max - min)
    const svg = svgNode('svg', { viewBox: '0 0 700 250', role: 'img',
      'aria-label': `${metric === 'temperature' ? '温度' : '湿度'}趋势图，共 ${data.length} 组数据，最小 ${num(low)}，最大 ${num(high)}` })
    for (let i = 0; i < 5; i++) {
      const value = min + i * (max - min) / 4, pos = y(value)
      svg.append(svgNode('line', { x1: 54, x2: 684, y1: pos, y2: pos, class: 'grid-line' }),
        svgNode('text', { x: 48, y: pos + 4, class: 'scale-label', 'text-anchor': 'end' }, num(value)))
    }
    svg.append(svgNode('text', { x: 54, y: 235, class: 'scale-label' }, displayTime(readings[0].sampleAt)))
    if (data.length > 1) svg.append(svgNode('text', { x: 684, y: 235, class: 'scale-label', 'text-anchor': 'end' }, displayTime(readings.at(-1).sampleAt)))
    svg.append(svgNode('polyline', { class: 'trace ' + metric, points: data.map(([unix, value]) => `${x(unix)},${y(value)}`).join(' ') }),
      svgNode('circle', { class: 'trace-dot ' + metric, cx: x(data.at(-1)[0]), cy: y(data.at(-1)[1]), r: 4 }))
    chart.append(svg)
  }
  const rows = readings.slice(-6).reverse().map(row => {
    const tr = element('tr')
    for (const value of [displayTime(row.sampleAt), num(row.temperature) + ' °C', num(row.humidity) + ' %RH', statusText[row.delivery.status]]) tr.append(element('td', value))
    return tr
  })
  if (!rows.length) {
    const tr = element('tr'), td = element('td', '暂无采样记录')
    td.colSpan = 4
    tr.append(td)
    rows.push(tr)
  }
  el('samples').replaceChildren(...rows)
}

async function refresh() {
  if (refreshing || working) return
  refreshing = true
  const previous = revision
  try {
    const next = await api('/devices')
    if (previous !== revision || working) return
    state = next
    active ??= state.devices[0]?.id
    render()
    const result = await api(`/devices/${active}/readings?limit=${Math.min(state.historyLimit, 90)}`)
    if (previous === revision && !working) renderHistory(result.readings)
    if (el('notice').dataset.poll === 'true') announce('')
  } catch {
    if (!el('notice').textContent || el('notice').dataset.poll === 'true') {
      el('notice').dataset.poll = 'true'
      announce('暂时无法读取模拟器。服务恢复后会自动刷新。', true)
    }
  } finally {
    refreshing = false
    if (previous !== revision && !working) void refresh()
  }
}

const editing = [el('reset'), el('start-all'), el('stop-all'), el('toggle'), el('target-test'), el('target-toggle'),
  ...document.querySelectorAll('form button') ]
async function action(fn, message) {
  if (!active || working) return
  working = true
  revision++
  editing.forEach(button => { button.disabled = true })
  el('notice').dataset.poll = 'false'
  try { await fn(); announce(message) }
  catch (error) { announce(error.message || '操作未完成，请重试。', true) }
  finally {
    working = false
    editing.forEach(button => { button.disabled = false })
    render()
    void refresh()
  }
}
function toggleFixed() { el('fixed-values').hidden = el('scenario').value !== 'fixed' }
function values(prefix) {
  const number = id => el(id).value === '' ? null : el(id).valueAsNumber
  return { temperature: number(prefix + '-temp'), humidity: number(prefix + '-hum') }
}
el('scenario').addEventListener('change', toggleFixed)
el('scenario-form').addEventListener('submit', event => {
  event.preventDefault()
  const mode = el('scenario').value
  void action(() => api(`/devices/${active}/scenario`, { mode, ...(mode === 'fixed' ? values('fixed') : {}) }), '场景已设置，下次定时采样生效。')
})
el('sample-form').addEventListener('submit', event => {
  event.preventDefault()
  void action(() => api(`/devices/${active}/readings`, values('sample')), '已生成一组手动数据。')
})
el('interval-form').addEventListener('submit', event => {
  event.preventDefault()
  void action(() => api(`/devices/${active}/interval`, { intervalMs: Math.round(el('interval').valueAsNumber * 1000) }, 'PUT'), '采样间隔已更新。')
})
el('toggle').onclick = () => {
  const running = state?.devices.find(item => item.id === active)?.running
  void action(() => api(`/devices/${active}/${running ? 'stop' : 'start'}`, {}), running ? '设备已停报。' : '设备已启动。')
}
for (const verb of ['start', 'stop']) {
  el(verb + '-all').onclick = () => void action(
    () => api('/control', { action: verb, deviceIds: state.devices.map(device => device.id) }),
    verb === 'start' ? '已启动全部设备。' : '已停止全部设备。')
}
el('reset').onclick = () => {
  if (state && window.confirm('停止采样、关闭外发并清空本次模拟记录？')) {
    shown = ''
    void action(async () => { state = await api('/reset', {}) }, '模拟器已恢复初始设置。')
  }
}
el('target-test').onclick = () => void action(() => api('/targets/petnest/test', {}), '已确认 PetNest demo 与设备管理权限，未发送遥测。')
el('target-toggle').onclick = () => {
  if (!state) return
  const enabled = !state.target.enabled
  const deviceIds = [...el('target-devices').querySelectorAll(':checked')].map(input => input.value)
  void action(() => api('/targets/petnest', { enabled, deviceIds }, 'PUT'), enabled ? '已开启所选设备的 PetNest 发送。' : '已关闭发送。')
}
document.querySelectorAll('input[name=metric]').forEach(input => input.addEventListener('change', () => {
  metric = input.value
  void refresh()
}))
void refresh()
setInterval(() => void refresh(), 800)
