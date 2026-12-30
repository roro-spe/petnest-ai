<script setup>
import { petAvatar } from '@/utils/petAvatar'
import { computed } from 'vue'
import { liveStatusLabel, speciesText } from './common'
import SlotEnvironment from './SlotEnvironment.vue'

const props = defineProps({
  /** 房态日历：[{ slotId, slotCode, liveState, salesEnabled, enabled, disabledReason, version, dates: [{date,status}] }] */
  calendar: { type: Array, default: () => [] },
  /** 当前订单列表（用于今日到店 / 离店待办） */
  orders: { type: Array, default: () => [] },
  /** 门店今天（上海时区，YYYY-MM-DD），由父级在挂载 / 定时刷新时传入 */
  todayStr: { type: String, default: '' },
  loading: { type: Boolean, default: false },
  busy: { type: Boolean, default: false },
  showTodos: { type: Boolean, default: true },
  writable: { type: Boolean, default: true },
})

const emit = defineEmits([
  'book-cell',
  'clean-slot',
  'stay'
])

const days = computed(() => props.calendar[0]?.dates.map(day => day.date) ?? [])

const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']
function weekLabel(dateStr) {
  const day = new Date(dateStr + 'T00:00:00Z').getUTCDay()
  return WEEKDAYS[day] ?? ''
}

function salesEnabled(slot) {
  // 旧响应没有 salesEnabled 时回退到房位自身开关；用空值合并，不能用逻辑或覆盖 false。
  return slot.salesEnabled ?? slot.enabled
}

function cellClass(slot, day) {
  if (!salesEnabled(slot)) return 'board-day-cell--mute'
  switch (day.status) {
    case 'OCCUPIED': return 'board-day-cell--occupied'
    case 'CLEANING': return 'board-day-cell--cleaning'
    case 'RESERVED': return 'board-day-cell--reserved'
    default: return 'board-day-cell--available'
  }
}

function cellLabel(slot, day) {
  if (!salesEnabled(slot)) return '已停用'
  switch (day.status) {
    case 'OCCUPIED': return '在住'
    case 'CLEANING': return '待清洁'
    case 'RESERVED': return '已订'
    default: return '可订'
  }
}

function liveTone(slot) {
  if (!salesEnabled(slot)) return ''
  if (slot.liveState === 'OCCUPIED') return 'info'
  if (slot.liveState === 'CLEANING') return 'warning'
  return ''
}

function onCell(slot, day) {
  if (!props.writable || !salesEnabled(slot) || day.status !== 'AVAILABLE') return
  emit('book-cell', { slot, date: day.date })
}

const stays = computed(() => {
  const cells = new Map()
  for (const order of props.orders) {
    if (order.status !== 'CHECKED_IN' || !order.slotCode) continue
    for (const date of days.value) {
      if (date >= order.arrival && date < order.departure) cells.set(order.slotCode + '/' + date, order)
    }
  }
  return cells
})
const todayArrivals = computed(() =>
  props.orders.filter(o => o.status === 'RESERVED' && o.arrival === props.todayStr)
)
const todayDepartures = computed(() =>
  props.orders.filter(o => o.status === 'CHECKED_IN' && o.departure === props.todayStr)
)
const cleaningSlots = computed(() =>
  props.calendar.filter(s => s.liveState === 'CLEANING' && salesEnabled(s))
)

/**
 * 今日待办副文案：房位 · 物种（可选）· 日期 + 动作。
 * 物种缺失或为未登记枚举时整段省略，不留多余分隔符。
 */
function todoMeta(order, actionText) {
  return [order.slotCode, order.ownerName || speciesText(order.species), actionText].filter(Boolean).join(' · ')
}
</script>

<template>
  <div class="booking-board">
    <div class="pn-card board-card">
      <div class="board-toolbar">
        <div class="board-legend" aria-label="房态图例">
          <span class="legend-item"><i class="legend-dot legend--available"></i>可订</span>
          <span class="legend-item"><i class="legend-dot legend--reserved"></i>已订</span>
          <span class="legend-item"><i class="legend-dot legend--occupied"></i>在住</span>
          <span class="legend-item"><i class="legend-dot legend--cleaning"></i>待清洁</span>
        </div>
      </div>

      <div class="board-scroll" :aria-busy="loading">
        <div
          v-if="calendar.length"
          class="board-grid"
          :style="{ gridTemplateColumns: `148px repeat(${days.length}, minmax(112px, 1fr))` }"
        >
          <div class="board-head board-cell">房位</div>
          <div v-for="day in days" :key="day" class="board-head board-cell">
            <span class="board-day">{{ day.slice(5) }}</span>
            <span class="board-week">{{ weekLabel(day) }}</span>
          </div>

          <template v-for="slot in calendar" :key="slot.slotId">
            <div class="board-slot board-cell">
              <span class="board-slot-code">{{ slot.slotCode }}</span>
              <small :data-tone="liveTone(slot)">⌂ {{ liveStatusLabel(slot.liveState) }}<template v-if="slot.roomTypeName"> · {{ slot.roomTypeName }}</template></small>
              <SlotEnvironment :environment="slot.environment" compact />
            </div>
            <div
              v-for="day in slot.dates"
              :key="day.date"
              class="board-day-cell board-cell"
              :class="cellClass(slot, day)"
              :role="writable && day.status === 'AVAILABLE' && salesEnabled(slot) ? 'button' : undefined"
              :tabindex="writable && day.status === 'AVAILABLE' && salesEnabled(slot) ? 0 : undefined"
              :title="writable && day.status === 'AVAILABLE' && salesEnabled(slot) ? '点击代订' : undefined"
              @click="onCell(slot, day)"
              @keydown.enter="onCell(slot, day)"
              @keydown.space.prevent="onCell(slot, day)"
            >
              <template v-if="day.status === 'OCCUPIED' && salesEnabled(slot) && stays.has(slot.slotCode + '/' + day.date)">
                <div class="guest" v-for="pet in [stays.get(slot.slotCode + '/' + day.date)]" :key="pet.id">
                  <img v-if="petAvatar(pet)" :src="petAvatar(pet)" alt="">
                  <div><b>{{ pet.petName || '在住' }}</b><small>{{ pet.arrival.slice(5) }} 至 {{ pet.departure.slice(5) }}</small></div>
                </div>
              </template>
              <span v-else class="board-day-label">{{ cellLabel(slot, day) }}</span>
            </div>
          </template>
        </div>
        <div v-else class="pn-empty">{{ loading ? '正在读取房态' : '暂无房态记录' }}</div>
      </div>
    </div>

    <div class="board-todos">
      <div v-if="showTodos" class="pn-card todo-card">
        <div class="pn-card-head">
          <h3 class="pn-card-title">今日到店 / 离店</h3>
        </div>
        <div v-if="!todayArrivals.length && !todayDepartures.length" class="pn-empty">今天暂无待办</div>
        <div v-for="order in todayArrivals" :key="'in-' + order.id" class="todo-row">
          <img v-if="petAvatar(order)" :src="petAvatar(order)" alt="">
          <div class="todo-main">
            <strong>{{ order.petName }}</strong>
            <small>{{ todoMeta(order, order.arrival + ' 入住') }}</small>
          </div>
          <el-button v-if="writable" size="small" type="primary" :disabled="busy" @click="emit('stay', order, 'check-in')">办理入住</el-button>
        </div>
        <div v-for="order in todayDepartures" :key="'out-' + order.id" class="todo-row">
          <img v-if="petAvatar(order)" :src="petAvatar(order)" alt="">
          <div class="todo-main">
            <strong>{{ order.petName }}</strong>
            <small>{{ todoMeta(order, order.departure + ' 离店') }}</small>
          </div>
          <el-button v-if="writable" size="small" type="primary" :disabled="busy" @click="emit('stay', order, 'check-out')">办理离店</el-button>
        </div>
      </div>

      <div class="pn-card todo-card">
        <div class="pn-card-head">
          <h3 class="pn-card-title">待确认清洁</h3>
        </div>
        <div v-if="!cleaningSlots.length" class="pn-empty">没有待清洁房位</div>
        <div v-for="slot in cleaningSlots" :key="slot.slotId" class="todo-row">
          <div class="todo-main">
            <strong>{{ slot.slotCode }}</strong>
            <small>{{ slot.lastPetName ? slot.lastPetName + ' · ' : '' }}上一单清洁交接待确认</small>
          </div>
          <el-button v-if="writable" size="small" :disabled="busy" @click="emit('clean-slot', slot)">确认清洁</el-button>
        </div>
      </div>
    </div>
    <footer class="board-foot"><span>用专业的照护，让毛孩子的每一次入住都充满安心与快乐</span><img src="/nest/companions.jpg" alt=""><span>♥　安心呵护　　 ♧　专业环境　　 ✿　温暖陪伴</span></footer>
  </div>
</template>

<style scoped>
.booking-board { display: grid; gap: 16px; min-width: 0; }

.board-toolbar {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px 16px;
  margin-bottom: 14px;
}

.board-legend { display: flex; align-items: center; flex-wrap: wrap; gap: 12px 16px; }
.legend-item { display: inline-flex; align-items: center; gap: 6px; color: var(--pn-ink-600); font-size: 13px; }
.legend-dot { display: inline-block; width: 14px; height: 14px; border-radius: 4px; border: 1px solid var(--pn-line-soft); }
.legend--available { background: var(--pn-success-bg); border-color: var(--pn-success); }
.legend--reserved { background: var(--pn-accent-soft); border-color: var(--pn-accent); }
.legend--occupied { background: var(--pn-brand-600); border-color: var(--pn-brand-600); }
.legend--cleaning {
  background: var(--pn-warning-bg);
  background-image: repeating-linear-gradient(-45deg, transparent 0 6px, rgba(138, 75, 11, 0.1) 6px 7px);
}

.board-scroll {
  max-width: 100%;
  overflow-x: auto;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface);
}
.board-grid { display: grid; min-width: max-content; }
.board-cell { padding: 10px 12px; border-right: 1px solid var(--pn-line-faint); border-bottom: 1px solid var(--pn-line-faint); }
.board-head { background: var(--pn-surface-soft); color: var(--pn-ink-600); font-size: 13px; font-weight: 600; }
.board-day { display: block; font-variant-numeric: tabular-nums; }
.board-week { display: block; margin-top: 2px; color: var(--pn-ink-500); font-size: 12px; font-weight: 400; }

.board-slot { display: grid; gap: 4px; align-content: center; }
.board-slot-code { font-family: var(--pn-font-mono); font-size: 15px; font-weight: 700; color: var(--pn-ink-900); }

.board-day-cell { display: flex; align-items: center; justify-content: center; min-height: 44px; margin: 3px; border: 0; border-radius: 9px; gap: 6px; }
.board-day-cell::before { content: ''; width: 6px; height: 6px; border-radius: 50%; background: currentColor; }
.board-slot, .board-head:first-child { position: sticky; left: 0; z-index: 1; background: var(--pn-surface-soft); }
.board-head { text-align: center; }
.board-day-label { font-size: 13px; font-weight: 600; white-space: nowrap; }

.board-day-cell--available { background: #e7f2e5; color: var(--pn-success-deep); cursor: pointer; }
.board-day-cell--available:hover { box-shadow: inset 0 0 0 2px var(--pn-success); }
.board-day-cell--reserved { background: var(--pn-accent-soft); color: var(--pn-warning); }
.board-day-cell--occupied { background: var(--pn-brand-600); color: var(--pn-ink-invert); }
.board-day-cell--cleaning {
  background: var(--pn-warning-bg);
  background-image: repeating-linear-gradient(-45deg, transparent 0 6px, rgba(138, 75, 11, 0.1) 6px 7px);
  color: var(--pn-warning);
}
.board-day-cell--mute { background: var(--pn-surface-muted); color: var(--pn-ink-500); }

.board-todos { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
.todo-card { padding: 18px 20px; }
.todo-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px solid var(--pn-line-faint);
}
.todo-row:last-child { border-bottom: 0; }
.todo-main { display: grid; gap: 2px; min-width: 0; }
.todo-main strong { color: var(--pn-ink-900); font-size: 14px; }
.todo-main small { color: var(--pn-ink-500); font-size: 13px; font-variant-numeric: tabular-nums; }

@media (max-width: 960px) {
  .board-todos { grid-template-columns: minmax(0, 1fr); }
}

.board-card { padding:12px 16px; background:#fffcf8; }
.board-toolbar { justify-content:flex-end; margin-bottom:9px; }
.board-head .board-day,.board-head .board-week { display:inline; margin:0 3px; }
.board-head,.board-slot { padding:7px 12px; }
.board-slot small { color:#906441; font-size:12px; }
.board-day-cell { margin:4px 5px; padding:4px; min-height:42px; }
.board-day-cell--occupied { background:linear-gradient(120deg,#ad5126,#873516); }
.board-day-cell--occupied::before { display:none; }
.board-day-cell--available::before,.board-day-cell--reserved::before { content:'✓'; width:15px; height:15px; color:white; background:#59935b; font-size:11px; line-height:15px; text-align:center; }
.board-day-cell--reserved::before { content:'⌂'; background:#c18a26; }
.guest { display:flex; gap:6px; align-items:center; font-size:13px; max-width:100%; }
.guest div { min-width:0; }
.guest b,.guest small { display:block; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.guest small { font-size:10px; }
.guest img,.todo-row img { width:34px; height:34px; object-fit:cover; border-radius:50%; border:1px solid #f2d3b7; flex:none; }
.todo-card { padding:13px 18px; }
.todo-card .pn-card-head { margin-bottom:8px; }
.todo-row { padding:6px 12px; border:0; background:#fbf5ed; border-radius:10px; margin:4px 0; }
.todo-main { flex:1; display:flex; gap:10px; align-items:center; flex-wrap:wrap; }
.todo-row .el-button { border-radius:22px; min-height:30px; }
.todo-card:last-child .el-button { background:#ffe3a1; border-color:#e9c074; color:#714310; }
.board-foot { display:flex; align-items:center; gap:8px; justify-content:space-around; padding:0 52px; border-radius:16px; background:url('/nest/leaves.jpg') left bottom/42px auto no-repeat,url('/nest/plants.jpg') right bottom/53px auto no-repeat,#fbefdf; color:#704329; font:600 15px/1.5 KaiTi,serif; }
.board-foot img { width:22%; mix-blend-mode:multiply; }
@media(max-width:1050px){.board-foot span:last-child {display:none}.board-foot img { width:35%; }}
</style>

