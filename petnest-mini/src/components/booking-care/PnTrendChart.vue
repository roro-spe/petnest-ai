<script setup>
/**
 * 环境趋势图（uni canvas 自绘，H5 / 微信小程序双端可用，不引入 echarts 等依赖）。
 * - 告警阈值线：优先使用后端下发的 thresholdHigh（环境接口响应 threshold）；仅当 prop 为 null 时回退默认值（温度 28°C / 湿度 70%）；
 * - 点按数据点显示 tooltip：时间 + 读数；
 * - 时间轴按上海时区展示首尾时间；超阈值点标红。
 */
import { computed, ref, watch, onMounted, getCurrentInstance } from 'vue'
import { formatClock } from '../../services/time.js'

const props = defineProps({
  /** 样本点：{ value, sampleAt, source? } */
  points: { type: Array, default: () => [] },
  unit: { type: String, default: '' },
  metric: { type: String, default: '' },
  /** 告警阈值上限：优先取后端下发值（环境接口 threshold）；为 null 时回退 defaultHigh（温度 28 / 湿度 70） */
  thresholdHigh: { type: Number, default: null },
  height: { type: Number, default: 160 }
})

const instance = getCurrentInstance()
// 每个图表实例生成唯一 canvas id，避免同页多实例冲突。
const canvasId = 'pn-trend-canvas-' + Math.random().toString(36).slice(2, 8)

function rangeOf(list) {
  const values = list.map(point => Number(point.value))
  let min = Math.min(...values)
  let max = Math.max(...values)
  const spread = max - min || Math.abs(min) || 1
  min -= spread * 0.15
  max += spread * 0.15
  const th = Number(props.thresholdHigh === null || props.thresholdHigh === undefined ? defaultHigh.value : props.thresholdHigh)
  if (th > max) max = th + spread * 0.1
  if (th < min) min = th - spread * 0.1
  return { min, max, th }
}

let W = 300
const padX = 14
const padTop = 18
const padBottom = 22

// 仅在 thresholdHigh 为 null（后端未下发阈值）时的回退默认值：温度 28°C / 湿度 70%。
const defaultHigh = computed(() => (props.metric === 'humidity' ? 70 : 28))

function hasValue(value) {
  return value !== null && value !== undefined && value !== '' && Number.isFinite(Number(value))
}

function formatReading(value) {
  if (!hasValue(value)) return '—'
  const number = Number(value)
  return Number.isInteger(number) ? number.toFixed(1) : String(number)
}

const samples = computed(() => props.points.filter(point => point && hasValue(point.value)))

const tooltip = ref({ visible: false, left: '50%', top: '30%', text: '' })

function xAt(index) {
  if (samples.value.length === 1) return W / 2
  return padX + ((W - padX * 2) * index) / (samples.value.length - 1)
}

function yAt(value, min, max) {
  return padTop + ((max - value) / (max - min)) * (props.height - padTop - padBottom)
}

function draw() {
  const ctx = uni.createCanvasContext(canvasId, instance.proxy)
  ctx.clearRect(0, 0, W, props.height)
  const list = samples.value
  if (!list.length) return

  const { min, max, th } = rangeOf(list)

  // 横向参考网格
  ctx.setStrokeStyle('rgba(229, 218, 207, 0.7)')
  ctx.setLineWidth(1)
  for (let i = 0; i < 3; i += 1) {
    const y = padTop + ((props.height - padTop - padBottom) * i) / 2
    ctx.beginPath()
    ctx.moveTo(padX, y)
    ctx.lineTo(W - padX, y)
    ctx.stroke()
  }

  // 告警阈值线（虚线）
  const yTh = Math.max(padTop, Math.min(props.height - padBottom, yAt(th, min, max)))
  ctx.setStrokeStyle('#c93b2a')
  ctx.setLineWidth(1)
  if (ctx.setLineDash) ctx.setLineDash([6, 4])
  ctx.beginPath()
  ctx.moveTo(padX, yTh)
  ctx.lineTo(W - padX, yTh)
  ctx.stroke()
  if (ctx.setLineDash) ctx.setLineDash([])
  ctx.setFillStyle('#c93b2a')
  ctx.setFontSize(10)
  ctx.fillText('阈值 ' + th + props.unit, padX + 4, Math.max(12, yTh - 6))

  // 趋势折线
  ctx.beginPath()
  list.forEach((point, index) => {
    const x = xAt(index)
    const y = yAt(Number(point.value), min, max)
    if (index === 0) ctx.moveTo(x, y)
    else ctx.lineTo(x, y)
  })
  ctx.setStrokeStyle('#94401e')
  ctx.setLineWidth(2)
  ctx.stroke()

  // 数据点（超阈值标红）
  list.forEach((point, index) => {
    const value = Number(point.value)
    const above = value > th
    ctx.beginPath()
    ctx.arc(xAt(index), yAt(value, min, max), above ? 3.5 : 2.5, 0, Math.PI * 2)
    ctx.setFillStyle(above ? '#c93b2a' : '#94401e')
    ctx.fill()
  })

  ctx.draw()
}

function onTap(event) {
  const list = samples.value
  if (!list.length) return
  const touch = (event.touches && event.touches[0]) || (event.changedTouches && event.changedTouches[0])
  if (!touch) return
  const plotW = W - padX * 2
  const ratio = list.length === 1 ? 0.5 : Math.max(0, Math.min(1, (touch.x - padX) / plotW))
  const index = Math.round(ratio * (list.length - 1))
  const point = list[index]
  const value = Number(point.value)
  const { min, max } = rangeOf(list)
  tooltip.value = {
    visible: true,
    left: (xAt(index) / W) * 100 + '%',
    top: (yAt(value, min, max) / props.height) * 100 + '%',
    text: formatClock(point.sampleAt) + ' · ' + formatReading(value) + props.unit
  }
}

const firstTime = computed(() => (samples.value.length ? formatClock(samples.value[0].sampleAt).slice(-5) : ''))
const lastTime = computed(() => (samples.value.length ? formatClock(samples.value[samples.value.length - 1].sampleAt).slice(-5) : ''))

watch(samples, () => { tooltip.value.visible = false; draw() })
watch(() => props.unit, draw)
watch(() => props.metric, draw)
watch(() => props.thresholdHigh, draw)

onMounted(() => {
  uni.createSelectorQuery().in(instance.proxy).select('.trend-canvas-wrap').boundingClientRect(rect => {
    if (rect?.width) W = rect.width
    draw()
  }).exec()
})
</script>

<template>
  <view class="trend-chart">
    <view class="trend-canvas-wrap">
      <canvas
        :id="canvasId"
        :canvas-id="canvasId"
        class="trend-canvas"
        :style="{ height: height + 'px' }"
        @touchstart="onTap"
      />
      <view v-if="tooltip.visible" class="trend-tooltip" :style="{ left: tooltip.left, top: tooltip.top }">
        {{ tooltip.text }}
      </view>
    </view>
    <view v-if="samples.length" class="trend-axis">
      <text>{{ firstTime }}</text>
      <text>{{ lastTime }}</text>
    </view>
  </view>
</template>

<style scoped>
.trend-chart { display: flex; flex-direction: column; gap: 6rpx; }
.trend-canvas-wrap { position: relative; width: 100%; }
.trend-canvas { display: block; width: 100%; }
.trend-tooltip {
  position: absolute;
  z-index: 5;
  transform: translate(-50%, -118%);
  max-width: 220rpx;
  padding: 6rpx 14rpx;
  border-radius: 10rpx;
  background: var(--pn-ink-900);
  color: var(--pn-ink-invert);
  font-size: 12px;
  line-height: 18px;
  white-space: nowrap;
  pointer-events: none;
}
.trend-axis {
  display: flex;
  justify-content: space-between;
  color: var(--pn-ink-600);
  font-size: 12px;
  line-height: 18px;
}
</style>
