/**
 * 设备监控页共享常量与读数/绑定文案工具。
 * 供 device/ 下各子组件复用，避免多份手抄。
 */

export const STATUS_LABELS = { ONLINE: '在线', OFFLINE: '离线', NO_DATA: '暂无数据', DISABLED: '已停用' }
export const SOURCE_LABELS = { SIMULATED: '模拟设备', HUAWEI_IOT: '华为云真实设备' }
export const LISTENER_LABELS = { CONNECTED: '已连接', CONNECTING: '连接中', RETRYING: '重试中', DISABLED: '未启用', STOPPED: '已停止' }
export const SCENARIO_LABELS = { normal: '正常', highTemperature: '高温', recover: '恢复', stopReporting: '停止上报' }
export const METRIC_LABELS = { temperature: '温度', humidity: '湿度', offline: '离线时长' }

export const SCENARIOS = [
  { value: 'normal', label: '正常' },
  { value: 'highTemperature', label: '高温' },
  { value: 'recover', label: '恢复' },
  { value: 'stopReporting', label: '停止上报' }
]

export function isBlank(value) {
  return value === null || value === undefined || String(value).trim() === ''
}

export function hasValue(value) {
  return value !== null && value !== undefined && value !== '' && Number.isFinite(Number(value))
}

export function formatReading(value) {
  if (!hasValue(value)) return '暂无数据'
  const number = Number(value)
  return Number.isInteger(number) ? number.toFixed(1) : String(number)
}

export function formatThreshold(value) {
  return hasValue(value) ? formatReading(value) : '—'
}

export function unitText(unit, metric) {
  if (unit === 'C' || unit === '°C' || unit === '℃') return '°C'
  if (unit === '%') return '%'
  if (unit) return String(unit)
  return metric === 'temperature' ? '°C' : metric === 'humidity' ? '%' : metric === 'offline' ? '分钟' : ''
}

export function metricValueText(value, metric) {
  return hasValue(value) ? formatReading(value) + ' ' + unitText(null, metric) : '暂无数据'
}

export function statusLabel(status) {
  return STATUS_LABELS[status] || (status ? String(status) : '暂无数据')
}

export function sourceLabel(source) {
  return SOURCE_LABELS[source] || (source ? String(source) : '未知来源')
}

export function metricLabel(metric) {
  return METRIC_LABELS[metric] || (metric ? String(metric) : '—')
}

export function scenarioLabel(scenario) {
  return SCENARIO_LABELS[scenario] || (scenario ? String(scenario) : '未设置')
}

export function closeReasonLabel(reason) {
  if (!reason) return ''
  return reason === 'RECOVERED' ? '已恢复' : String(reason)
}

export function readingOf(device, metric) {
  const latest = device && device.latest
  if (!latest || typeof latest !== 'object') return null
  const item = latest[metric]
  if (item === null || item === undefined) return null
  if (typeof item === 'object') return hasValue(item.value) ? item : null
  return hasValue(item) ? { value: item } : null
}

export function readingText(device, metric) {
  const item = readingOf(device, metric)
  if (!item) return '暂无数据'
  return formatReading(item.value) + ' ' + unitText(item.unit, metric)
}

export function bindingText(binding) {
  if (!binding) return '未绑定'
  const primary = binding.targetType === 'ROOM'
    ? (binding.targetName || binding.targetCode || '')
    : (binding.targetCode || binding.targetName || '')
  const roomName = binding.roomName || (binding.targetType === 'ROOM' ? binding.targetName : '')
  if (primary && roomName && primary !== roomName) return primary + ' / ' + roomName
  return primary || roomName || (binding.targetType === 'ROOM' ? '房间' : '房位')
}

/** 取某指标当前启用的告警规则（用于读数卡超阈值判色） */
export function ruleForMetric(rules, metric) {
  return (rules || []).find(rule => rule && rule.metric === metric && rule.enabled !== false) || null
}

export function alertStateText(state) {
  if (state === 'OPEN') return '待处理'
  if (state === 'CLOSED') return '已关闭'
  return state ? String(state) : '未知状态'
}

export function alertStateClass(state) {
  if (state === 'OPEN') return 'state-open'
  if (state === 'CLOSED') return 'state-closed'
  return 'state-unknown'
}
