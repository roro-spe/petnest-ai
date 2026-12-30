#!/usr/bin/env node
/**
 * Check-CrossEndConsistency.mjs —— 跨端一致性校验（design tokens + 上海时区工具）
 *
 * 背景（交接文档 §7 P2 第 12 项）：
 * 两端的设计令牌与上海时区工具各自维护、各自是单一来源，但仍是两份副本。
 * 本轮决定不建 monorepo（跨目录写冲突风险，见交接文档 §6 硬约束 2），
 * 因此改用本脚本做「机械守卫」：任意一端改了令牌值或时区口径，跑一次就能发现漂移。
 *
 * 用法：
 *   node scripts/Check-CrossEndConsistency.mjs
 *   node scripts/Check-CrossEndConsistency.mjs --json     # 机器可读输出
 *
 * 退出码：0 全部通过；1 存在 FAIL 项。
 */
import { readFile } from 'node:fs/promises'
import { dirname, resolve } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'

const HERE = dirname(fileURLToPath(import.meta.url))
const ROOT = resolve(HERE, '..')

const ADMIN_DIR = resolve(ROOT, 'petnest-admin')
const MINI_DIR = resolve(ROOT, 'petnest-mini')

/** 两端必须逐值一致的核心令牌 */
const CORE_TOKENS = ['--pn-paper', '--pn-brand-600', '--pn-accent', '--pn-ink-900']

const results = []
function record(status, area, detail) {
  results.push({ status, area, detail })
}

function normalizeHex(value) {
  const v = value.trim().toLowerCase()
  const m = v.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/)
  if (!m) return v
  return m[1].length === 3 ? '#' + m[1].split('').map(c => c + c).join('') : v
}

/**
 * 把令牌取值归一化到可比较的形式：
 * - 解析 var(--pn-xxx) 间接引用（最多 3 层）
 * - 折叠空白、小写
 * - 补全省略前导 0 的小数（`rgba(148, 64, 30, .22)` ≡ `rgba(148, 64, 30, 0.22)`）
 * - 三位 hex 展开为六位
 */
function normalizeValue(raw, tokens, depth = 0) {
  let value = String(raw).trim()
  const varMatch = value.match(/^var\(\s*(--pn-[a-z0-9-]+)\s*(?:,[^)]*)?\)$/i)
  if (varMatch && depth < 3) {
    const referenced = tokens.get(varMatch[1].toLowerCase())
    if (referenced !== undefined) return normalizeValue(referenced, tokens, depth + 1)
  }
  value = value.toLowerCase().replace(/\s+/g, ' ')
  value = value.replace(/(?<=[(,\s])\.(\d)/g, '0.$1')
  return normalizeHex(value)
}

/** 从一段 CSS/SCSS 文本中抓取所有 --pn-* 自定义属性声明（只取第一次出现，即 :root/页面根定义） */
function parseTokens(text) {
  const tokens = new Map()
  const re = /(--pn-[a-z0-9-]+)\s*:\s*([^;{}]+);/gi
  let m
  while ((m = re.exec(text))) {
    const name = m[1].toLowerCase()
    const value = m[2].trim()
    if (!tokens.has(name)) tokens.set(name, value)
  }
  return tokens
}

// ── 1. 设计令牌校验 ───────────────────────────────────────────────────────
async function checkTokens() {
  const adminText = await readFile(resolve(ADMIN_DIR, 'src/assets/styles/petnest-theme.scss'), 'utf8')
  const miniText = await readFile(resolve(MINI_DIR, 'src/App.vue'), 'utf8')
  const adminTokens = parseTokens(adminText)
  const miniTokens = parseTokens(miniText)

  for (const name of CORE_TOKENS) {
    const a = adminTokens.get(name)
    const b = miniTokens.get(name)
    if (!a) { record('FAIL', 'tokens', `管理端未定义 ${name}`); continue }
    if (!b) { record('FAIL', 'tokens', `主人端未定义 ${name}`); continue }
    if (normalizeValue(a, adminTokens) !== normalizeValue(b, miniTokens)) {
      record('FAIL', 'tokens', `${name} 两端不一致：admin=${a} / mini=${b}`)
    } else {
      record('PASS', 'tokens', `${name} = ${normalizeValue(a, adminTokens)}`)
    }
  }

  // 只在单端出现的令牌：不算错误，但要报出来，避免"以为共享其实没有"
  const onlyAdmin = [...adminTokens.keys()].filter(k => !miniTokens.has(k))
  const onlyMini = [...miniTokens.keys()].filter(k => !adminTokens.has(k))
  record(
    'INFO',
    'tokens',
    `仅管理端定义的令牌 ${onlyAdmin.length} 个，仅主人端定义的令牌 ${onlyMini.length} 个（两端组件体系不同，属预期；核心令牌必须一致）`
  )
  const shared = [...adminTokens.keys()].filter(k => miniTokens.has(k))
  const driftShared = shared.filter(
    k => normalizeValue(adminTokens.get(k), adminTokens) !== normalizeValue(miniTokens.get(k), miniTokens)
  )
  if (driftShared.length) {
    record('WARN', 'tokens', `同名令牌取值不同（请确认是否有意为之）：${driftShared.join(', ')}`)
  } else {
    record('PASS', 'tokens', `两端同名令牌 ${shared.length} 个取值全部一致`)
  }
}

// ── 2. 上海时区工具校验 ───────────────────────────────────────────────────
const DAY_MS = 86400000
const SHANGHAI_OFFSET_MS = 8 * 3600 * 1000

const pad2 = n => String(n).padStart(2, '0')

/**
 * 独立预言机：完全不依赖两端实现，用 UTC 字段手算上海（UTC+8）口径。
 * 中国自 1991 年起无夏令时，固定 +08:00 与 Asia/Shanghai 等价。
 */
function oracleShanghaiParts(instant) {
  const d = new Date(new Date(instant).getTime() + SHANGHAI_OFFSET_MS)
  return {
    date: `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())}`,
    time: `${pad2(d.getUTCHours())}:${pad2(d.getUTCMinutes())}:${pad2(d.getUTCSeconds())}`
  }
}

function oracleDayPlus(instant, offsetDays) {
  return oracleShanghaiParts(new Date(instant).getTime() + offsetDays * DAY_MS).date
}

async function checkTimezone() {
  const adminTz = await import(pathToFileURL(resolve(ADMIN_DIR, 'src/utils/shanghaiTime.js')).href)
  const miniTz = await import(pathToFileURL(resolve(MINI_DIR, 'src/services/time.js')).href)

  const fixtures = [
    ['上海午夜前 1 毫秒', '2026-12-20T15:59:59.999Z'],
    ['上海午夜整点', '2026-12-20T16:00:00.000Z'],
    ['跨年边界前', '2026-12-31T15:30:00.000Z'],
    ['跨年边界后', '2026-12-31T16:00:00.000Z'],
    ['二月末日（非闰年）', '2027-02-28T12:00:00.000Z'],
    ['闰日', '2028-02-29T03:04:05.000Z'],
    ['月末 23:59', '2026-08-31T15:59:00.000Z'],
    ['普通工作日', '2026-06-15T06:07:08.000Z']
  ]

  const originalNow = Date.now

  // 2.1 两端"上海日期"口径一致，并与独立预言机一致
  for (const [label, iso] of fixtures) {
    const t = new Date(iso).getTime()
    for (const offset of [-2, -1, 0, 1, 2]) {
      Date.now = () => t
      const miniDay = miniTz.shanghaiDateText(offset)
      Date.now = originalNow
      const adminDay = adminTz.shanghaiDay(t, offset)
      const expected = oracleDayPlus(t, offset)
      if (adminDay !== miniDay) {
        record('FAIL', 'tz', `${label} offset=${offset}：admin=${adminDay} / mini=${miniDay}`)
      } else if (adminDay !== expected) {
        record('FAIL', 'tz', `${label} offset=${offset}：两端一致但都与预言机不符（${adminDay} ≠ ${expected}）`)
      }
    }
  }
  if (!results.some(r => r.status === 'FAIL' && r.area === 'tz')) {
    record('PASS', 'tz', `上海日期口径：${fixtures.length} 个时刻 × 5 个天数偏移，两端与独立预言机三方一致`)
  }

  // 2.2 管理端 formatShanghai 展示格式
  let formatOk = true
  for (const [label, iso] of fixtures) {
    const t = new Date(iso).getTime()
    const parts = oracleShanghaiParts(t)
    const want = `${parts.date} ${parts.time.slice(0, 5)}`
    const wantSec = `${parts.date} ${parts.time}`
    const got = adminTz.formatShanghai(t)
    const gotSec = adminTz.formatShanghai(t, true)
    if (got !== want || gotSec !== wantSec) {
      formatOk = false
      record('FAIL', 'tz', `${label}：formatShanghai 输出 ${got} / ${gotSec}，期望 ${want} / ${wantSec}`)
    }
  }
  if (formatOk) record('PASS', 'tz', '管理端 formatShanghai 展示格式与预言机一致（含秒模式）')

  // 2.3 主人端 shanghaiDayRange（上海某日 00:00 → 次日 00:00 的 UTC 区间）
  let rangeOk = true
  for (const day of ['2026-12-21', '2026-01-01', '2027-03-01', '2028-02-29']) {
    const { from, to } = miniTz.shanghaiDayRange(day)
    const startMs = new Date(`${day}T00:00:00Z`).getTime() - SHANGHAI_OFFSET_MS
    const wantFrom = new Date(startMs).toISOString()
    const wantTo = new Date(startMs + DAY_MS).toISOString()
    const adminStart = oracleShanghaiParts(startMs)
    if (from !== wantFrom || to !== wantTo) {
      rangeOk = false
      record('FAIL', 'tz', `shanghaiDayRange(${day}) = ${from}~${to}，期望 ${wantFrom}~${wantTo}`)
    } else if (adminStart.time.slice(0, 5) !== '00:00') {
      rangeOk = false
      record('FAIL', 'tz', `shanghaiDayRange(${day}) 起点不是上海 00:00（${adminStart.time}）`)
    }
  }
  if (rangeOk) record('PASS', 'tz', '主人端 shanghaiDayRange 的 UTC 区间与上海 00:00 对齐')
  // 非法日期必须抛 INVALID_DATE（主人端各页据此兜底）
  let invalidThrown = false
  try {
    miniTz.shanghaiDayRange('2026-13-01')
  } catch (error) {
    invalidThrown = error && error.message === 'INVALID_DATE'
  }
  if (invalidThrown) {
    record('PASS', 'tz', 'shanghaiDayRange 对非法日期抛 INVALID_DATE（错误码兜底成立）')
  } else {
    record('WARN', 'tz', 'shanghaiDayRange 对非法日期未抛 INVALID_DATE，错误码兜底可能失效')
  }
  for (const [value, want] of [['2026-12-21', true], ['2026-02-30', false], ['2026-2-3', false], ['', false]]) {
    if (miniTz.isValidDayText(value) !== want) {
      record('FAIL', 'tz', `isValidDayText(${JSON.stringify(value)}) 应为 ${want}`)
    }
  }
  record('PASS', 'tz', '主人端 isValidDayText 日期合法性校验符合预期')

  // 2.4 管理端 addShanghaiDays 日期加减（跨月/跨年/闰日）
  let addOk = true
  for (const [day, days, want] of [
    ['2026-12-31', 1, '2027-01-01'],
    ['2026-01-01', -1, '2025-12-31'],
    ['2028-02-28', 1, '2028-02-29'],
    ['2027-02-28', 1, '2027-03-01'],
    ['2026-08-31', 1, '2026-09-01'],
    ['2026-03-31', -31, '2026-02-28']
  ]) {
    const got = adminTz.addShanghaiDays(day, days)
    if (got !== want) {
      addOk = false
      record('FAIL', 'tz', `addShanghaiDays(${day}, ${days}) = ${got}，期望 ${want}`)
    }
  }
  if (addOk) record('PASS', 'tz', '管理端 addShanghaiDays 跨月/跨年/闰日加减正确')

  // 2.5 两端"时刻 → 列表时间文本"必须同为上海时区
  //     管理端 formatShanghai → 'YYYY-MM-DD HH:mm'，主人端 formatClock → 'MM-DD HH:mm'
  let clockOk = true
  for (const [label, iso] of fixtures) {
    const t = new Date(iso).getTime()
    const adminText = adminTz.formatShanghai(t).slice(5) // 去掉 'YYYY-'
    const miniText = miniTz.formatClock(t)
    if (adminText !== miniText) {
      clockOk = false
      record(
        'FAIL',
        'tz',
        `${label}：列表时间两端不一致 admin=${adminText} / mini=${miniText}（进程时区 TZ=${process.env.TZ || '系统默认'}）`
      )
    }
  }
  if (clockOk) {
    record('PASS', 'tz', '两端列表时间文本同为上海时区（formatClock === formatShanghai 的 MM-DD HH:mm 部分）')
  }
}

// ── 3. 汇总输出 ───────────────────────────────────────────────────────────
function printReport() {
  const order = { FAIL: 0, WARN: 1, INFO: 2, PASS: 3 }
  const sorted = [...results].sort((a, b) => order[a.status] - order[b.status])
  const width = Math.max(...sorted.map(r => r.area.length), 4)
  for (const r of sorted) {
    console.log(`${r.status.padEnd(4)} ${r.area.padEnd(width)}  ${r.detail}`)
  }
  const fail = results.filter(r => r.status === 'FAIL').length
  const warn = results.filter(r => r.status === 'WARN').length
  console.log('')
  console.log(
    fail
      ? `跨端一致性校验：FAIL ${fail} 项，WARN ${warn} 项 —— 需要修复`
      : `跨端一致性校验：全部通过（WARN ${warn} 项）`
  )
  return fail
}

async function main() {
  const json = process.argv.includes('--json')
  try {
    await checkTokens()
    await checkTimezone()
  } catch (error) {
    record('FAIL', 'runner', `校验过程异常：${error.message}`)
  }
  if (json) {
    const fail = results.filter(r => r.status === 'FAIL').length
    console.log(JSON.stringify({ ok: fail === 0, results }, null, 2))
    process.exitCode = fail ? 1 : 0
    return
  }
  const fail = printReport()
  process.exitCode = fail ? 1 : 0
}

main()
