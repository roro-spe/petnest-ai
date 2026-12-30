/**
 * shanghaiTime —— 管理端唯一的上海时区（Asia/Shanghai）换算工具。
 *
 * 收敛原先散落在各业务页的手写换算（`Date.now()+8*3600000`、Intl sv-SE、getUTC 手拼等）。
 * 所有"门店今天 / 日期区间 / 时间展示"一律走本工具，禁止在业务页自行加减时区偏移。
 *
 * 约定：
 * - 日期型字段（入住/离店日期、房态日）只使用 `YYYY-MM-DD` 字符串，以门店所在上海时区为准。
 * - 时间展示用 `formatShanghai`，输出 `YYYY-MM-DD HH:mm`（或带秒）。
 * - 入参 instant 可以是 Date、ISO 字符串或时间戳；日期字符串 `YYYY-MM-DD` 按上海本地日期处理。
 */

export const SHANGHAI_TZ = 'Asia/Shanghai'

const DAY_MS = 86400000

/** 日期格式：sv-SE 直接输出 YYYY-MM-DD */
const dateFormatter = new Intl.DateTimeFormat('sv-SE', { timeZone: SHANGHAI_TZ })
/** 时间格式：en-GB + 24 小时制，输出 HH:mm:ss */
const timeFormatter = new Intl.DateTimeFormat('en-GB', {
  timeZone: SHANGHAI_TZ,
  hour12: false,
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit'
})

function toDate(instant) {
  return instant instanceof Date ? instant : new Date(instant)
}

/**
 * 取上海时区的日期字符串。
 * @param {Date|string|number} [instant=Date.now()] 时刻
 * @param {number} [offsetDays=0] 相对基准日的天数偏移（正数往后，负数往前）
 * @returns {string} `YYYY-MM-DD`
 */
export function shanghaiDay(instant = Date.now(), offsetDays = 0) {
  const d = new Date(toDate(instant).getTime() + offsetDays * DAY_MS)
  return dateFormatter.format(d)
}

/** 门店今天（上海时区），`YYYY-MM-DD` */
export function todayShanghai() {
  return shanghaiDay(Date.now(), 0)
}

/**
 * 格式化为上海时区展示时间。
 * @param {Date|string|number} instant 时刻
 * @param {boolean} [withSeconds=false] 是否带秒
 * @returns {string} `YYYY-MM-DD HH:mm` 或 `YYYY-MM-DD HH:mm:ss`
 */
export function formatShanghai(instant, withSeconds = false) {
  const d = toDate(instant)
  const date = dateFormatter.format(d)
  const time = timeFormatter.format(d)
  return withSeconds ? `${date} ${time}` : `${date} ${time.slice(0, 5)}`
}

/**
 * 日期字符串加天数。
 * @param {string} dateStr `YYYY-MM-DD`（按上海本地日期解析，不涉及 UTC 偏移）
 * @param {number} days 天数（可负）
 * @returns {string} `YYYY-MM-DD`
 */
export function addShanghaiDays(dateStr, days) {
  const [y, m, d] = dateStr.split('-').map(Number)
  const base = new Date(y, m - 1, d)
  base.setDate(base.getDate() + days)
  const pad = n => String(n).padStart(2, '0')
  return `${base.getFullYear()}-${pad(base.getMonth() + 1)}-${pad(base.getDate())}`
}

/**
 * 比较两个 `YYYY-MM-DD` 日期字符串。
 * @returns {number} 负数 a<b，0 相等，正数 a>b
 */
export function compareShanghaiDay(a, b) {
  return a < b ? -1 : a > b ? 1 : 0
}

/** 判断日期字符串是否为门店今天（上海时区） */
export function isTodayShanghai(dateStr) {
  return compareShanghaiDay(dateStr, todayShanghai()) === 0
}

/**
 * 把任意时刻转成日期输入框（`<input type="date">`）需要的 `YYYY-MM-DD` 值。
 * @param {Date|string|number} instant 时刻
 * @returns {string}
 */
export function toDateInputValue(instant) {
  return shanghaiDay(instant, 0)
}

export default {
  SHANGHAI_TZ,
  shanghaiDay,
  todayShanghai,
  formatShanghai,
  addShanghaiDays,
  compareShanghaiDay,
  isTodayShanghai,
  toDateInputValue
}
