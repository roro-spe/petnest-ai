<script setup>
/**
 * 内嵌月历区间选择器（自绘，双端可用，无第三方依赖）。
 * 选择入住 / 离店区间：点选起点，再点选终点；再次点选重置起点。
 * v-model:start / v-model:end 绑定 'YYYY-MM-DD'；min/max 约束可选范围。
 */
import { computed, ref, watch } from 'vue'
import { shanghaiDateText, isValidDayText } from '../../services/time.js'

const props = defineProps({
  start: { type: String, default: '' },
  end: { type: String, default: '' },
  min: { type: String, default: '' },
  max: { type: String, default: '' },
  disabled: { type: Boolean, default: false }
})
const emit = defineEmits(['update:start', 'update:end', 'change'])

const WEEKDAYS = ['日', '一', '二', '三', '四', '五', '六']

function parseDay(dayText) {
  if (!isValidDayText(dayText)) return null
  const [y, m, d] = dayText.split('-').map(Number)
  return { y, m, d }
}

const today = parseDay(shanghaiDateText(0))
const initial = parseDay(props.start) || today

const viewYear = ref(initial.y)
const viewMonth = ref(initial.m)

watch(() => props.start, val => {
  const parsed = parseDay(val)
  if (parsed) { viewYear.value = parsed.y; viewMonth.value = parsed.m }
})

const monthKey = computed(() => viewYear.value + '-' + viewMonth.value)

function shiftMonth(delta) {
  let y = viewYear.value
  let m = viewMonth.value + delta
  if (m < 1) { m = 12; y -= 1 }
  if (m > 12) { m = 1; y += 1 }
  viewYear.value = y
  viewMonth.value = m
}

function monthOf(dayText) {
  const parsed = parseDay(dayText)
  return parsed ? parsed.y + '-' + parsed.m : ''
}

const prevDisabled = computed(() => {
  if (!props.min) return false
  return monthOf(props.min) >= monthKey.value
})
const nextDisabled = computed(() => {
  if (!props.max) return false
  return monthOf(props.max) <= monthKey.value
})

const cells = computed(() => {
  const firstWeekday = new Date(viewYear.value, viewMonth.value - 1, 1).getDay()
  const daysInMonth = new Date(viewYear.value, viewMonth.value, 0).getDate()
  const list = []
  for (let i = 0; i < firstWeekday; i += 1) list.push({ blank: true })
  for (let d = 1; d <= daysInMonth; d += 1) {
    const dateText = `${viewYear.value}-${String(viewMonth.value).padStart(2, '0')}-${String(d).padStart(2, '0')}`
    const disabled = (props.min && dateText < props.min) || (props.max && dateText > props.max)
    const inRange = props.start && props.end && dateText > props.start && dateText < props.end
    list.push({
      blank: false,
      dateText,
      day: d,
      disabled,
      isStart: dateText === props.start,
      isEnd: dateText === props.end,
      inRange,
      isToday: today && dateText === `${today.y}-${String(today.m).padStart(2, '0')}-${String(today.d).padStart(2, '0')}`
    })
  }
  return list
})

function onTap(cell) {
  if (cell.blank || cell.disabled || props.disabled) return
  let nextStart = props.start
  let nextEnd = props.end
  if (!props.start || (props.start && props.end)) {
    nextStart = cell.dateText
    nextEnd = ''
  } else if (cell.dateText > props.start) {
    nextEnd = cell.dateText
  } else {
    nextStart = cell.dateText
    nextEnd = ''
  }
  emit('update:start', nextStart)
  emit('update:end', nextEnd)
  emit('change', { start: nextStart, end: nextEnd })
}

const monthLabel = computed(() => `${viewYear.value} 年 ${viewMonth.value} 月`)
</script>

<template>
  <view class="pn-calendar">
    <view class="calendar-head">
      <button
        class="calendar-arrow"
        :disabled="disabled || prevDisabled"
        aria-label="上一月"
        @click="shiftMonth(-1)"
      >‹</button>
      <text class="calendar-title">{{ monthLabel }}</text>
      <button
        class="calendar-arrow"
        :disabled="disabled || nextDisabled"
        aria-label="下一月"
        @click="shiftMonth(1)"
      >›</button>
    </view>
    <view class="calendar-weekdays">
      <text v-for="w in WEEKDAYS" :key="w" class="weekday">{{ w }}</text>
    </view>
    <view class="calendar-grid">
      <view
        v-for="(cell, index) in cells"
        :key="index"
        class="calendar-cell"
        :class="{
          'is-blank': cell.blank,
          'is-disabled': cell.disabled,
          'is-start': cell.isStart,
          'is-end': cell.isEnd,
          'in-range': cell.inRange,
          'is-today': cell.isToday
        }"
        @tap="onTap(cell)"
      >
        <text v-if="!cell.blank" class="cell-day">{{ cell.day }}</text>
        <text v-if="cell.isStart || cell.isEnd" class="stay-edge">{{ cell.isStart ? '入住' : '离店' }}</text>
      </view>
    </view>
  </view>
</template>

<style scoped>
.pn-calendar {
  display: flex;
  flex-direction: column;
  gap: 3rpx;
  min-width: 0;
}
.calendar-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12rpx;
}
.calendar-title {
  flex: 1;
  text-align: center;
  color: var(--pn-ink-900);
  font-size: 15px;
  font-weight: 700;
  line-height: 22px;
}
.calendar-arrow {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 56rpx;
  height: 56rpx;
  margin: 0;
  padding: 0;
  border:0;
  border-radius: 12rpx;
  background:transparent;
  color: var(--pn-brand-600);
  font-size: 22px;
  line-height: 1;
}
.calendar-arrow::after { border: 0; }
.calendar-weekdays {
  display: grid;
  grid-template-columns: repeat(7, 1fr);
  gap: 8rpx;
}
.weekday {
  text-align: center;
  color: var(--pn-ink-500);
  font-size: 12px;
  line-height: 18px;
}
.calendar-grid {
  display: grid;
  grid-template-columns: repeat(7, 1fr);
  gap: 2px 0;
}
.calendar-cell {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 50rpx; min-height:26px; flex-direction:column;
  border-radius: 12rpx;
  color: var(--pn-ink-900);
  font-size: 14px;
  line-height: 1;
}
.calendar-cell.is-blank { background: transparent; }
.calendar-cell.is-disabled { color: var(--pn-ink-400); opacity: 0.4; }
.calendar-cell.in-range { background:#a64c22; color:white; border-radius:0; }
.calendar-cell.is-start { border-radius:18px 0 0 18px; }
.calendar-cell.is-end { border-radius:0 18px 18px 0; }
.stay-edge { font-size:10px; line-height:11px; }
.calendar-cell.is-today:not(.is-start):not(.is-end) {
  box-shadow: inset 0 0 0 1.5px var(--pn-brand-600);
}
.calendar-cell.is-start,
.calendar-cell.is-end {
  background: var(--pn-brand-600);
  color: var(--pn-ink-invert);
  font-weight: 700;
}
.calendar-cell.is-start.is-end { border-radius: 12rpx; }
.cell-day { pointer-events: none; }
</style>
