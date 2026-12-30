/**
 * 上海时区（Asia/Shanghai, UTC+08:00）日期工具。
 * 收敛此前手写的 `Date.now()+8*3600000`、`getUTC*` 拼接、`Intl sv-SE` 等多份实现。
 * 所有日期口径以门店时区为准，服务端最终裁决；客户端仅用于展示与表单校验。
 */

const SHANGHAI_OFFSET_MS = 8 * 3600 * 1000
const DAY_MS = 86400 * 1000

function pad2(value) {
  return String(value).padStart(2, '0')
}

/**
 * 取上海时区今天（或相对今天偏移 offsetDays 天）的日期文本。
 * @param {number} offsetDays 相对今天的天数，0 表示今天
 * @returns {string} 'YYYY-MM-DD'
 */
export function shanghaiDateText(offsetDays = 0) {
  const utc = Date.now() + SHANGHAI_OFFSET_MS + offsetDays * DAY_MS
  const d = new Date(utc)
  return `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())}`
}

/**
 * 校验是否为合法的 'YYYY-MM-DD' 日期文本（排除 2024-02-30 这类非法日期）。
 * @param {string} value
 * @returns {boolean}
 */
export function isValidDayText(value) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value || '')) return false
  const d = new Date(value + 'T00:00:00Z')
  return Number.isFinite(d.getTime()) && d.toISOString().slice(0, 10) === value
}

/**
 * 计算上海某日 00:00(+08:00) 到次日 00:00 的 UTC ISO 区间。
 * @param {string} dayText 'YYYY-MM-DD'
 * @returns {{ from: string, to: string }} ISO 字符串
 * @throws {Error} INVALID_DATE 日期文本非法
 */
export function shanghaiDayRange(dayText) {
  const start = new Date(dayText + 'T00:00:00+08:00')
  if (Number.isNaN(start.getTime())) throw new Error('INVALID_DATE')
  const end = new Date(start.getTime() + DAY_MS)
  return { from: start.toISOString(), to: end.toISOString() }
}

/**
 * 格式化时间戳为 'MM-DD HH:mm'（**上海时区**，用于列表与聊天、照片时间角标）。
 *
 * 这里刻意不用 `getMonth()/getHours()` 这类设备本地时间取值：管理端 `formatShanghai`
 * 一律锚定 Asia/Shanghai，如果主人端跟随设备时区，同一笔记录在异地设备上会比门店时间
 * 差几个小时（曾实测 UTC 设备差 8 小时、UTC+9 设备差 1 小时）。
 * 中国自 1991 年起无夏令时，固定 +08:00 与 Asia/Shanghai 等价。
 * @param {string|number|Date} value
 * @returns {string} `MM-DD HH:mm`；空值返回空串，非法值原样回显
 */
export function formatClock(value) {
  if (!value) return ''
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return String(value)
  const shanghai = new Date(d.getTime() + SHANGHAI_OFFSET_MS)
  return `${pad2(shanghai.getUTCMonth() + 1)}-${pad2(shanghai.getUTCDate())} ${pad2(shanghai.getUTCHours())}:${pad2(shanghai.getUTCMinutes())}`
}
