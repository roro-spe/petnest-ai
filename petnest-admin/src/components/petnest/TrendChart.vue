<script setup>
/**
 * TrendChart —— 设备读数趋势图（echarts 封装，设备监控页独占）
 *
 * 替代原先手绘 SVG 示意：
 * - 时间轴 / tooltip 一律走上海时区（shanghaiTime），不手写时区偏移
 * - 告警规则阈值线（markLine）：超阈值点用危险色强调
 * - 缺测区间用浅色 markArea 标出（超过 gapThresholdMs 无样本）
 * - 容器尺寸变化自适应；卸载时销毁图表与观察器
 * - 跟随 prefers-reduced-motion 关闭动画
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import {
  GridComponent,
  TooltipComponent,
  MarkLineComponent,
  MarkAreaComponent
} from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { formatShanghai } from '@/utils/shanghaiTime'

echarts.use([LineChart, GridComponent, TooltipComponent, MarkLineComponent, MarkAreaComponent, CanvasRenderer])

const props = defineProps({
  /** 样本点：{ sampleAt, value, source, unit } */
  points: { type: Array, default: () => [] },
  /** 缺测区间：{ from, to, minutes } */
  gaps: { type: Array, default: () => [] },
  /** 指标：temperature / humidity */
  metric: { type: String, default: '' },
  /** 查询起始时刻（ISO，用于 X 轴边界） */
  from: { type: String, default: '' },
  /** 查询结束时刻（ISO，用于 X 轴边界） */
  to: { type: String, default: '' },
  /** 判定缺测的间隔阈值（毫秒） */
  gapThresholdMs: { type: Number, default: 120000 },
  /** 上限告警阈值（高于此值视为超阈值），无则不传 */
  upperThreshold: { type: Number, default: null },
  /** 下限告警阈值（低于此值视为超阈值），无则不传 */
  lowerThreshold: { type: Number, default: null }
})

const METRIC_NAMES = { temperature: '温度', humidity: '湿度' }
const SOURCE_LABELS = { SIMULATED: '模拟设备', HUAWEI_IOT: '华为云真实设备' }
const FALLBACK_UNITS = { temperature: '°C', humidity: '%' }

const chartEl = ref(null)
let chart = null
let resizeObserver = null

function readToken(name, fallback) {
  if (typeof getComputedStyle === 'undefined') return fallback
  const value = getComputedStyle(document.documentElement).getPropertyValue(name).trim()
  return value || fallback
}

const tokens = {
  brand: readToken('--pn-brand-600', '#94401e'),
  danger: readToken('--pn-danger', '#b8341f'),
  warningBg: readToken('--pn-warning-bg', '#fce7bf'),
  line: readToken('--pn-line-soft', '#e5dacf'),
  ink: readToken('--pn-ink-600', '#605449')
}

const metricName = computed(() => METRIC_NAMES[props.metric] || '读数')

const unit = computed(() => {
  const found = props.points.find(p => p && p.unit)
  if (!found) return FALLBACK_UNITS[props.metric] || ''
  if (found.unit === 'C' || found.unit === '°C' || found.unit === '℃') return '°C'
  return String(found.unit)
})

const gapLimit = computed(() => props.gapThresholdMs > 0 ? props.gapThresholdMs : 120000)
const gapMinutes = computed(() => Math.round(gapLimit.value / 60000 * 100) / 100)

const parsed = computed(() => {
  const list = []
  for (const point of props.points || []) {
    if (!point?.sampleAt || !(typeof point.value === 'number' || (typeof point.value === 'string' && point.value.trim() !== ''))) continue
    const ts = new Date(point.sampleAt).getTime()
    const value = Number(point.value)
    if (!Number.isFinite(ts) || !Number.isFinite(value)) continue
    list.push({ ts, value, sampleAt: point.sampleAt, source: point.source || '', unit: unit.value })
  }
  return list.sort((a, b) => a.ts - b.ts)
})

function isOverThreshold(value) {
  if (Number.isFinite(props.upperThreshold) && value > props.upperThreshold) return true
  if (Number.isFinite(props.lowerThreshold) && value < props.lowerThreshold) return true
  return false
}

const reportedGaps = computed(() => props.gaps.flatMap(gap => {
  const start = Date.parse(gap?.from)
  const end = Date.parse(gap?.to)
  return end > start ? [[start, end]] : []
}))

// 服务端的区间明细有条数上限；对已返回的相邻样本沿用同一缺测阈值，不推断首尾未返回区间。
const breaks = computed(() => {
  const list = parsed.value
  const ranges = new Map()
  for (let i = 1; i < list.length; i++) {
    const start = list[i - 1].ts
    const end = list[i].ts
    const reported = reportedGaps.value.find(([from, to]) => from < end && to > start)
    if (end > start && (end - start > gapLimit.value || reported)) {
      ranges.set(i, reported ? [Math.max(start, reported[0]), Math.min(end, reported[1])] : [start, end])
    }
  }
  return ranges
})

const seriesData = computed(() => parsed.value.flatMap((point, index) => {
  const gap = breaks.value.get(index)
  const sample = {
    value: [point.ts, point.value, point.source, point.unit],
    itemStyle: isOverThreshold(point.value)
      ? { color: tokens.danger, borderColor: tokens.danger }
      : { color: tokens.brand, borderColor: tokens.brand },
    symbolSize: isOverThreshold(point.value) ? 7 : 4
  }
  return gap ? [{ value: [gap[0] + (gap[1] - gap[0]) / 2, null], symbol: 'none' }, sample] : [sample]
}))

const gapAreas = computed(() => Array.from(breaks.value.values(), ([start, end]) => [
  { xAxis: start, itemStyle: { color: tokens.warningBg, opacity: 0.55 } },
  { xAxis: end }
]))

const thresholdLines = computed(() => {
  const lines = []
  if (Number.isFinite(props.upperThreshold)) {
    lines.push({
      yAxis: props.upperThreshold,
      lineStyle: { color: tokens.danger, type: 'dashed', width: 1.5 },
      label: {
        formatter: '上限阈值 ' + props.upperThreshold + (unit.value ? ' ' + unit.value : ''),
        color: tokens.danger,
        fontSize: 12,
        position: 'insideEndTop'
      }
    })
  }
  if (Number.isFinite(props.lowerThreshold)) {
    lines.push({
      yAxis: props.lowerThreshold,
      lineStyle: { color: tokens.brand, type: 'dashed', width: 1.5 },
      label: {
        formatter: '下限阈值 ' + props.lowerThreshold + (unit.value ? ' ' + unit.value : ''),
        color: tokens.brand,
        fontSize: 12,
        position: 'insideEndBottom'
      }
    })
  }
  return lines
})

function tooltipFormatter(params) {
  const list = Array.isArray(params) ? params : [params]
  const item = list.find(entry => Array.isArray(entry?.value) && Number.isFinite(entry.value[1]))
  if (!item) return ''
  const [ts, value, source, itemUnit] = item.value
  const time = formatShanghai(ts, true)
  const sourceText = SOURCE_LABELS[source] || source || '—'
  const over = isOverThreshold(Number(value))
  const valueText = Number.isFinite(Number(value)) ? Number(value).toFixed(1) : '—'
  return [
    '<div style="font-weight:600;margin-bottom:2px">' + time + '</div>',
    '<div>读数 <strong style="color:' + (over ? tokens.danger : tokens.brand) + '">' + valueText + (itemUnit ? ' ' + itemUnit : '') + '</strong></div>',
    '<div style="opacity:.75;font-size:12px">来源：' + sourceText + '</div>'
  ].join('')
}

function buildOption() {
  const fromTs = props.from ? new Date(props.from).getTime() : NaN
  const toTs = props.to ? new Date(props.to).getTime() : NaN
  const hasBounds = Number.isFinite(fromTs) && Number.isFinite(toTs) && toTs > fromTs
  const reducedMotion = typeof matchMedia !== 'undefined' && matchMedia('(prefers-reduced-motion: reduce)').matches

  return {
    animation: !reducedMotion,
    textStyle: { fontFamily: 'var(--pn-font-text)' },
    grid: { left: 56, right: 24, top: 28, bottom: 36 },
    tooltip: {
      trigger: 'axis',
      backgroundColor: 'rgba(48, 39, 31, 0.94)',
      borderWidth: 0,
      padding: [8, 10],
      textStyle: { color: '#fffaf4', fontSize: 12 },
      formatter: tooltipFormatter
    },
    xAxis: {
      type: 'time',
      min: hasBounds ? fromTs : undefined,
      max: hasBounds ? toTs : undefined,
      axisLine: { lineStyle: { color: tokens.line } },
      axisTick: { show: false },
      axisLabel: {
        color: tokens.ink,
        fontSize: 12,
        hideOverlap: true,
        formatter: value => formatShanghai(value, false).slice(5)
      },
      splitLine: { show: false }
    },
    yAxis: {
      type: 'value',
      name: unit.value,
      nameTextStyle: { color: tokens.ink, fontSize: 12 },
      axisLabel: { color: tokens.ink, fontSize: 12 },
      splitLine: { lineStyle: { color: tokens.line, type: 'dashed' } }
    },
    series: [
      {
        type: 'line',
        name: metricName.value,
        data: seriesData.value,
        smooth: false,
        showSymbol: true,
        connectNulls: false,
        lineStyle: { color: '#d69b29', width: 2.2 },
        areaStyle: { color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
          { offset: 0, color: '#ed967a99' }, { offset: 1, color: '#fdeec311' }
        ]) },
        emphasis: { scale: 1.4 },
        markLine: thresholdLines.value.length ? { silent: true, data: thresholdLines.value } : undefined,
        markArea: gapAreas.value.length ? { silent: true, data: gapAreas.value, itemStyle: { borderWidth: 0 } } : undefined
      }
    ]
  }
}

function render() {
  if (!chart) return
  chart.setOption(buildOption(), { notMerge: true })
}

onMounted(() => {
  if (!chartEl.value) return
  chart = echarts.init(chartEl.value)
  render()
  if (typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => chart?.resize())
    resizeObserver.observe(chartEl.value)
  }
})

// 缺测区间由 gapAreas 从 props.gaps 派生；from/to 为查询边界，一并纳入重绘依赖
watch([parsed, unit, thresholdLines, gapAreas, () => props.from, () => props.to], render, { deep: true })

onBeforeUnmount(() => {
  resizeObserver?.disconnect()
  resizeObserver = null
  chart?.dispose()
  chart = null
})
</script>

<template>
  <div class="trend-chart" data-testid="trend-chart">
    <div class="trend-chart-head">
      <strong>{{ metricName }}趋势折线图</strong>
      <span class="hint">单位 {{ unit || '—' }} · 样本 {{ parsed.length }} 个 · 断线与浅色区间表示超过 {{ gapMinutes }} 分钟缺测</span>
    </div>
    <div v-if="!parsed.length" class="trend-chart-empty" data-testid="trend-chart-empty" role="status">
      当前时间范围内暂无{{ metricName }}样本
    </div>
    <div v-else ref="chartEl" class="trend-chart-canvas" role="img" :aria-label="`${metricName}趋势折线图，共 ${parsed.length} 个样本`"></div>
  </div>
</template>

<style scoped lang="scss">
.trend-chart {
  display: grid;
  gap: 8px;
  padding: 14px 16px;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface-soft);
}
.trend-chart-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px 12px;
  strong { font-size: 15px; color: var(--pn-ink-900); }
  .hint { font-size: 13px; color: var(--pn-ink-600); }
}
.trend-chart-empty {
  padding: 36px 12px;
  text-align: center;
  color: var(--pn-ink-500);
  font-size: 14px;
}
.trend-chart-canvas {
  width: 100%;
  height: 320px;
}
</style>
