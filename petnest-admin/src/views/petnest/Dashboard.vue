<script setup>
import { petAvatar } from '@/utils/petAvatar'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { staffApi, idempotencyKey } from '@/utils/staffApi'
import { todayShanghai, addShanghaiDays, SHANGHAI_TZ } from '@/utils/shanghaiTime'
import useStaffNotificationStore from '@/store/modules/notification'

const props = defineProps({ token: String, canOrders: Boolean, canAlerts: Boolean, canCare: Boolean, canOwners: Boolean, active: Boolean })
const emit = defineEmits(['navigate'])
const notificationStore = useStaffNotificationStore()
const incidentLabels = { REFUSAL: '拒食', VOMITING: '呕吐', DIARRHEA: '腹泻', INJURY: '外伤', TASK_OVERDUE: '任务超时', ENVIRONMENT_ALERT: '环境异常', OTHER: '其他' }
const incidentStates = { OPEN: '待处理', FOLLOWING: '跟进中', CLOSED: '已关闭' }
const incidentPill = status => (status === 'OPEN' ? 'pill-hatch' : status === 'FOLLOWING' ? 'pill-info' : 'pill-mute')
const taskStates = { PENDING: '待执行', NEEDS_REVIEW: '待补核', DONE: '已完成', CLOSED: '已关闭', CANCELLED: '已取消' }
const taskPill = status => (status === 'NEEDS_REVIEW' ? 'pill-hatch' : status === 'PENDING' ? 'pill-info' : 'pill-mute')
const showCare = computed(() => props.canCare)
const showBoard = computed(() => props.canOrders)
const showReport = computed(() => props.canOrders || showCare.value || props.canAlerts)
const showOverview = computed(() => showReport.value || showBoard.value)
const canGo = (target, query) => {
  if (target === 'booking') return query?.tab === 'board' && !query.create ? showBoard.value : props.canOrders
  if (target === 'devices') return !!props.canAlerts
  if (target === 'care' || target === 'incidents') return !!props.canCare
  if (target === 'owners') return !!props.canOwners
  return target === 'notifications'
}
function open(target, query) {
  if (canGo(target, query)) emit('navigate', target, query)
}

const orders = ref(null)
const rooms = ref(null)
const workbench = ref(null)
const snapshot = ref(null)
const departures = ref(null)
const arrivals = ref(null)
const staffNotifications = ref(null)
const loading = ref(false)
const error = ref(false)
const money = cents => Number.isFinite(cents) ? '¥' + (cents / 100).toFixed(2) : '—'
const canExport = computed(() => props.canOrders && props.canCare && props.canAlerts)
const orderQuery = (status, orderNo) => ({ tab: 'orders', ...(status ? { status } : {}), ...(orderNo ? { orderNo } : {}) })
const boardQuery = { tab: 'board' }

async function markNotification(item) {
  if (item.read) return
  try {
    await staffApi.post('/staff/notifications/' + item.id + '/read', {}, { idempotencyKey: idempotencyKey() })
    item.read = true
    if (staffNotifications.value) {
      staffNotifications.value.unread = Math.max(0, (staffNotifications.value.unread || 0) - 1)
      notificationStore.setUnread(staffNotifications.value.unread)
    }
  } catch {
    // 已读标记失败不阻断页面
  }
}

// ---- 今日基准（上海时区，跨午夜 / 窗口重新聚焦时重算）----
const today = todayShanghai
const now = Date.now
const todayText = ref(today())
const tomorrowText = computed(() => addShanghaiDays(todayText.value, 1))
const dateLabel = computed(() =>
  new Intl.DateTimeFormat('zh-CN', { timeZone: SHANGHAI_TZ, month: 'long', day: 'numeric', weekday: 'long' }).format(new Date(`${todayText.value}T12:00:00+08:00`))
)
function refreshToday() {
  clock.value = now()
  const next = today()
  if (next === todayText.value) return
  const followToday = fromDate.value === todayText.value && toDate.value === todayText.value
  todayText.value = next
  arrivals.value = null
  departures.value = null
  snapshot.value = null
  if (followToday) { fromDate.value = next; toDate.value = next }
  if (!route.query.from && !route.query.to) appliedRange.value = { from: next, to: next }
  if (props.active) refresh()
}
function onVisibilityChange() { if (!document.hidden) refreshToday() }

const route = useRoute()
const router = useRouter()
const todoView = computed(() => route.query.tab === 'todo')
const routeDate = value => typeof value === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(value) &&
  Number.isFinite(Date.parse(value)) ? value : todayText.value
const fromDate = ref(routeDate(route.query.from))
const toDate = ref(routeDate(route.query.to))
const appliedRange = ref({ from: fromDate.value, to: toDate.value })
const exporting = ref(false)
const exportError = ref('')
const definitionOrder = [
  ['occupancyRate', '入住率'],
  ['todayCollectedCents', '实收'],
  ['todayRefundedCents', '退款'],
  ['openOutstandingCents', '待收合计'],
  ['pendingTasks', '待办照护'],
  ['openIncidents', '开放异常']
]
const rangeError = computed(() => {
  if (!fromDate.value || !toDate.value) return '请选择完整的起止日期'
  if (fromDate.value > toDate.value) return '开始日期不能晚于结束日期'
  if (Date.parse(toDate.value) - Date.parse(fromDate.value) > 366 * 86400000) return '起止日期间隔不能超过 366 天'
  return ''
})
const isTodayRange = computed(() => fromDate.value === todayText.value && toDate.value === todayText.value)
const rangeTitle = computed(() => `${appliedRange.value.from} 至 ${appliedRange.value.to}`)
const rangePrefix = computed(() => appliedRange.value.from === todayText.value && appliedRange.value.to === todayText.value ? '今日' : '区间')
const definitions = computed(() => {
  const source = workbench.value?.definitions || {}
  return definitionOrder.filter(([key]) => source[key] && (
    key === 'openIncidents' || key === 'pendingTasks' ? showCare.value : props.canOrders && (key === 'occupancyRate' || finance.value)
  )).map(([key, label]) => ({ key, label, text: source[key] }))
})
const states = { READY: '已就绪', OCCUPIED: '在住', CLEANING: '待清洁' }
const orderStates = { RESERVED: '待入住', CHECKED_IN: '寄养中', CHECKED_OUT: '已离店', CANCELLED: '已取消' }

// 旧响应没有 salesEnabled 时回退房位自身开关；空值合并，不用逻辑或覆盖 false。
const roomOn = room => room.salesEnabled ?? room.enabled

const activeOrders = ref(null)
const ordersById = computed(() => new Map((activeOrders.value || []).map(order => [String(order.id), order])))
const occupiedCount = computed(() => activeOrders.value?.length ?? null)
const cleaningRooms = computed(() => rooms.value?.filter(room => room.liveState === 'CLEANING') ?? null)
const alertsQuery = { tab: 'alerts' }
const countText = value => Number.isFinite(value) ? value : '—'
const itemsOf = (section, key) => [...new Map((Array.isArray(section?.items) ? section.items : [])
  .filter(row => row?.[key] != null).map(row => [String(row[key]), row])).values()]
const showTime = value => {
  const date = new Date(value)
  return value && Number.isFinite(date.getTime()) ? new Intl.DateTimeFormat('zh-CN', {
    timeZone: SHANGHAI_TZ, month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
  }).format(date) : '未提供'
}
const clock = ref(now())
const pendingTasks = computed(() => itemsOf(snapshot.value?.pendingTasks, 'task_id').filter(task => {
  const scheduled = Date.parse(task.scheduled_at)
  return task.status === 'NEEDS_REVIEW' || (task.status === 'PENDING' && Number.isFinite(scheduled) && scheduled <= clock.value)
}).slice(0, 5))
const openIncidents = computed(() => itemsOf(snapshot.value?.openIncidents, 'incident_id').slice(0, 5))
const attentionSection = ref(null)
const selectedSchedule = ref('')
const scheduleOrders = computed(() => selectedSchedule.value === 'arrival' ? arrivals.value : departures.value)
const stateText = (data, empty, unavailable) => data != null ? empty : loading.value ? '正在读取…' : unavailable
const alertMetrics = { TEMPERATURE: '温度', HUMIDITY: '湿度', OFFLINE: '离线' }
const openAlerts = computed(() => itemsOf(snapshot.value?.openAlerts, 'alert_id').slice(0, 5))
const occupancy = computed(() => workbench.value?.slots)
const finance = computed(() => workbench.value?.finance)
const attentionCounts = computed(() => [
  ...(showBoard.value ? [cleaningRooms.value?.length] : []),
  ...(showCare.value ? [snapshot.value?.openIncidents?.count] : []),
  ...(props.canAlerts ? [snapshot.value?.openAlerts?.count] : [])
])
const attentionCount = computed(() => attentionCounts.value.every(Number.isFinite)
  ? attentionCounts.value.reduce((sum, n) => sum + n, 0)
  : null)
const showSchedule = type => { selectedSchedule.value = selectedSchedule.value === type ? '' : type }

function orderPill(status) {
  if (status === 'RESERVED') return 'pill-indigo-line'
  if (status === 'CHECKED_IN') return 'pill-indigo'
  return 'pill-mute'
}

function roomPill(room) {
  if (!roomOn(room)) return 'pill-mute'
  if (room.liveState === 'OCCUPIED') return 'pill-indigo'
  if (room.liveState === 'CLEANING') return 'pill-hatch'
  return 'pill-mute'
}

function roomLabel(room) {
  return roomOn(room) ? states[room.liveState] || room.liveState : '已停用'
}

function roomCellTone(room) {
  if (!roomOn(room)) return 'mute'
  if (room.liveState === 'OCCUPIED') return 'occupied'
  if (room.liveState === 'CLEANING') return 'cleaning'
  if (room.liveState === 'RESERVED') return 'reserved'
  return 'mute'
}

// 订单接口仅支持状态与订单号过滤；取全状态分页，再按北京时间业务日期筛选。
async function listStatus(status) {
  const byId = new Map()
  const size = 50
  let total
  for (let page = 1; page <= 1000; page += 1) {
    const data = await staffApi.get(`/staff/orders?status=${status}&page=${page}&size=${size}`)
    if (!Array.isArray(data?.items) || !Number.isInteger(data.total) || (page > 1 && data.total !== total)) break
    total = data.total
    data.items.forEach(item => byId.set(String(item.id), item))
    if (page * size >= total) {
      if (byId.size === total) return [...byId.values()]
      break
    }
  }
  throw new Error('订单快照不完整，请重试')
}

const dashboardPath = (from, to) => `/staff/dashboard?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`
const dashboardShape = data => data && (
  (props.canOrders && (data.slots || data.finance || data.checkIns || data.checkOuts)) ||
  (showCare.value && (data.pendingTasks || data.openIncidents || data.completedCare)) ||
  (props.canAlerts && data.openAlerts)
)
let requestId = 0
async function refresh() {
  const id = ++requestId
  loading.value = true
  error.value = false
  const { from, to } = appliedRange.value
  const today = todayText.value
  async function read(load, target, valid, required = true) {
    try {
      const data = await load()
      if (!valid(data)) throw new Error('响应内容不可用')
      if (id === requestId) target.value = data
    } catch {
      if (id !== requestId) return
      target.value = null
      if (required) error.value = true
    }
  }
  const hasItems = data => Array.isArray(data?.items)
  const todayIsRange = from === today && to === today
  // 清除上个报表快照，避免加载期间把旧数值标成新的查询区间。
  workbench.value = null
  const reportRequest = showReport.value && from <= to && Date.parse(to) - Date.parse(from) <= 366 * 86400000
    ? staffApi.get(dashboardPath(from, to)) : null
  const tasks = [read(() => staffApi.get('/staff/notifications?page=1&size=5'), staffNotifications, hasItems, false)]
  if (reportRequest) tasks.push(read(() => reportRequest, workbench, dashboardShape))
  if (showCare.value || props.canAlerts) tasks.push(read(
    () => todayIsRange && reportRequest ? reportRequest : staffApi.get(dashboardPath(today, today)), snapshot, dashboardShape
  ))
  if (showBoard.value) tasks.push(read(() => staffApi.get(`/staff/calendar?from=${today}&to=${tomorrowText.value}`), rooms, Array.isArray))
  if (props.canOrders) tasks.push(
    read(() => staffApi.get('/staff/orders?page=1&size=6'), orders, hasItems),
    read(async () => (await listStatus('RESERVED')).filter(order => order.arrival === today), arrivals, Array.isArray),
    read(async () => {
      const current = await listStatus('CHECKED_IN')
      if (id === requestId) activeOrders.value = current
      return current.filter(order => order.departure === today)
    }, departures, Array.isArray).then(() => {
      if (id === requestId && !departures.value) activeOrders.value = null
    })
  )
  await Promise.all(tasks)
  if (id !== requestId) return
  if (staffNotifications.value) notificationStore.setUnread(staffNotifications.value.unread)
  loading.value = false
}

function applyRange() {
  if (loading.value || rangeError.value) return
  const { from, to } = (appliedRange.value = { from: fromDate.value, to: toDate.value })
  // 保存已查询条件，深链返回工作台时恢复；“今日”不固定为历史日期。
  const query = { ...route.query }
  delete query.from
  delete query.to
  if (!isTodayRange.value) Object.assign(query, { from, to })
  if (route.query.from !== query.from || route.query.to !== query.to) router.replace({ query })
  refresh()
}

function resetToday() {
  fromDate.value = todayText.value
  toDate.value = todayText.value
  applyRange()
}

async function exportCsv() {
  if (!canExport.value || exporting.value || loading.value || rangeError.value) return
  const { from, to } = appliedRange.value
  exporting.value = true
  exportError.value = ''
  try {
    const blob = await staffApi.request({
      method: 'GET',
      url: '/staff/dashboard/export',
      params: { from, to },
      responseType: 'blob'
    })
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = `petnest-workbench-${from}_${to}.csv`
    document.body.appendChild(link)
    link.click()
    link.remove()
    URL.revokeObjectURL(url)
  } catch (e) {
    exportError.value = e.message || '导出失败，请稍后重试'
  } finally {
    exporting.value = false
  }
}

let todayTimer
onMounted(() => {
  todayTimer = setInterval(refreshToday, 30000)
  document.addEventListener('visibilitychange', onVisibilityChange)
})
onBeforeUnmount(() => {
  clearInterval(todayTimer)
  document.removeEventListener('visibilitychange', onVisibilityChange)
})

watch(() => props.active, active => { if (active) refresh() }, { immediate: true })
</script>

<template>
  <div class="dashboard" :aria-busy="loading">
    <section class="dash-hero pn-sheet">
      <div class="dash-hero-text">
        <p class="pn-eyebrow">{{ dateLabel }} · 北京时间</p>
        <h2 class="dash-title">{{ todoView ? '我的待办' : '门店工作台' }}</h2>
        <p class="dash-summary">当日概览、当前待办和经营统计</p>
      </div>
      <div class="dash-hero-side" aria-label="快捷操作">
        <el-button v-if="canOrders" type="primary" @click="open('booking', { ...boardQuery, create: '1' })">代客预订</el-button>
        <el-button v-else-if="showBoard" @click="open('booking', boardQuery)">查看房态</el-button>
        <el-button v-if="canOwners" @click="open('owners')">查询客户</el-button>
        <el-button v-if="canCare" @click="open('care')">处理照护</el-button>
        <el-button v-if="canAlerts" @click="open('devices', alertsQuery)">查告警</el-button>
      </div>
    </section>

    <p v-if="error" class="dashboard-error pn-alert" data-tone="danger" role="alert">部分数据暂时无法加载 <el-button link :disabled="loading" @click="refresh">重试</el-button></p>

    <section v-if="showOverview && !todoView" class="dash-workbench" aria-label="当日概览">
      <header class="dash-col-head"><h3 class="pn-card-title">当日概览</h3><small class="pn-muted">{{ todayText }} · 不随报表日期变化</small></header>
      <div class="wb-grid">
        <button v-if="canOrders" type="button" class="pn-card wb-card wb-card--link" @click="open('booking', orderQuery('CHECKED_IN'))"><span>当前在住</span><strong>{{ countText(occupiedCount) }}</strong><small>查看寄养中订单 ›</small></button>
        <button v-if="canOrders" type="button" class="pn-card wb-card wb-card--link" :aria-expanded="selectedSchedule === 'arrival'" @click="showSchedule('arrival')"><span>今日待入住</span><strong>{{ countText(arrivals?.length) }}</strong><small>查看今日预抵明细 ›</small></button>
        <button v-if="canOrders" type="button" class="pn-card wb-card wb-card--link" :aria-expanded="selectedSchedule === 'departure'" @click="showSchedule('departure')"><span>今日待离店</span><strong>{{ countText(departures?.length) }}</strong><small>查看今日预离明细 ›</small></button>
        <a class="pn-card wb-card wb-card--link" href="#wb-attention" @click.prevent="attentionSection?.focus()"><span>需关注</span><strong>{{ countText(attentionCount) }}</strong><small>查看授权范围内的异常与提醒 ›</small></a>
      </div>
      <div v-if="canOrders && selectedSchedule" class="pn-card wb-list wb-schedule">
        <h4 class="wb-list-head"><span>{{ selectedSchedule === 'arrival' ? '今日预抵明细' : '今日预离明细' }}</span><el-button link @click="selectedSchedule = ''">收起</el-button></h4>
        <button v-for="order in scheduleOrders" :key="order.id" type="button" class="wb-row" @click="open('booking', orderQuery(order.status, order.orderNo))">
          <span class="wb-row-main"><strong>{{ order.petName }} · {{ order.slotCode }}</strong><small>{{ order.orderNo }}</small></span><span class="wb-row-arrow" aria-hidden="true">›</span>
        </button>
        <p v-if="!scheduleOrders?.length">{{ stateText(scheduleOrders, '暂无订单', '订单暂不可用') }}</p>
      </div>
    </section>

    <section v-if="showOverview" id="wb-attention" ref="attentionSection" class="dash-workbench" aria-label="当日待办与当前异常" tabindex="-1">
      <header class="dash-col-head"><h3 class="pn-card-title">当日待办与当前异常</h3><small class="pn-muted">按当前授权展示 · 不代表个人分派</small></header>
      <div class="wb-lists">
        <div v-if="showCare" class="pn-card wb-list">
          <h4 class="wb-list-head"><span>到点照护 / 待补核</span><el-button v-if="canCare" link size="small" @click="open('care')">查看照护</el-button></h4>
          <component :is="canCare ? 'button' : 'div'" v-for="t in pendingTasks" :key="t.task_id" :type="canCare ? 'button' : undefined" class="wb-row" @click="open('care', { orderId: t.order_id, date: t.business_date })">
            <img v-if="petAvatar(t)" class="pn-pet-thumb" :src="petAvatar(t)" alt="" />
            <span class="wb-row-main"><strong>{{ t.pet_name }} · {{ t.label }}</strong><small>{{ t.order_no }}<br>计划 {{ showTime(t.scheduled_at) }} · 负责人 {{ t.assignee_name || '未提供' }}</small></span>
            <span class="wb-row-side"><span class="pill" :class="taskPill(t.status)">{{ taskStates[t.status] || t.status }}</span><span v-if="canCare" class="wb-row-arrow" aria-hidden="true">›</span></span>
          </component>
          <p v-if="!pendingTasks.length">{{ stateText(snapshot?.pendingTasks, '暂无到点或待补核照护', '照护待办暂不可用') }}</p>
          <small v-else-if="snapshot.pendingTasks.count > pendingTasks.length">仅展示接口返回明细中的前 5 项；其余请到照护页查看。</small>
        </div>
        <div v-if="showBoard" class="pn-card wb-list">
          <h4 class="wb-list-head"><span>待清洁房位</span><el-button link size="small" @click="open('booking', boardQuery)">查看房态</el-button></h4>
          <button v-for="room in cleaningRooms?.slice(0, 5)" :key="room.slotId" type="button" class="wb-row" @click="open('booking', boardQuery)">
            <span class="wb-row-main"><strong>{{ room.slotCode }}</strong><small>时限和负责人未提供</small></span><span class="wb-row-arrow" aria-hidden="true">›</span>
          </button>
          <p v-if="!cleaningRooms?.length">{{ stateText(cleaningRooms, '暂无待清洁房位', '清洁状态暂不可用') }}</p>
          <small v-else-if="cleaningRooms.length > 5">共 {{ cleaningRooms.length }} 个，仅展示前 5 个。</small>
        </div>
        <div v-if="showCare" class="pn-card wb-list">
          <h4 class="wb-list-head"><span>开放异常</span><el-button v-if="canCare" link size="small" @click="open('incidents')">查看异常</el-button></h4>
          <component :is="canCare ? 'button' : 'div'" v-for="i in openIncidents" :key="i.incident_id" :type="canCare ? 'button' : undefined" class="wb-row" @click="open('incidents', { incidentId: i.incident_id, orderId: i.order_id })">
            <img v-if="petAvatar(i)" class="pn-pet-thumb" :src="petAvatar(i)" alt="" />
            <span class="wb-row-main"><strong>{{ i.pet_name }} · {{ incidentLabels[i.category] || i.category }}</strong><small>{{ i.order_no }}<br>{{ i.due_at ? `截止 ${showTime(i.due_at)}` : `上报 ${showTime(i.reported_at)}` }} · 负责人 {{ i.assignee_name || '未提供' }}</small></span>
            <span class="wb-row-side"><span class="pill" :class="incidentPill(i.status)">{{ incidentStates[i.status] || i.status }}</span><span v-if="canCare" class="wb-row-arrow" aria-hidden="true">›</span></span>
          </component>
          <p v-if="!openIncidents.length">{{ stateText(snapshot?.openIncidents, '暂无开放异常', '异常状态暂不可用') }}</p>
          <small v-else-if="snapshot.openIncidents.count > openIncidents.length">共 {{ snapshot.openIncidents.count }} 条，仅展示前 5 条。</small>
        </div>
        <div v-if="canAlerts" class="pn-card wb-list">
          <h4 class="wb-list-head"><span>开放告警</span><el-button link size="small" @click="open('devices', alertsQuery)">查看告警</el-button></h4>
          <button v-for="alert in openAlerts" :key="alert.alert_id" type="button" class="wb-row" @click="open('devices', { ...alertsQuery, alertId: String(alert.alert_id) })">
            <span class="wb-row-main"><strong>{{ alert.device_name }} · {{ alertMetrics[alert.metric] || alert.metric || '设备告警' }}</strong><small>触发 {{ showTime(alert.opened_at) }} · 负责人未提供</small></span><span class="wb-row-arrow" aria-hidden="true">›</span>
          </button>
          <p v-if="!openAlerts.length">{{ stateText(snapshot?.openAlerts, '暂无开放告警', '告警暂不可用') }}</p>
          <small v-else-if="snapshot.openAlerts.count > openAlerts.length">共 {{ snapshot.openAlerts.count }} 条，仅展示前 5 条。</small>
        </div>
      </div>
    </section>

    <section v-if="showReport && !todoView" class="dash-toolbar pn-card" aria-label="经营报表日期范围与导出">
      <div class="dash-toolbar-fields">
        <label class="pn-field">开始日期<el-date-picker v-model="fromDate" type="date" value-format="YYYY-MM-DD" :clearable="false" :disabled="loading" /></label>
        <label class="pn-field">结束日期<el-date-picker v-model="toDate" type="date" value-format="YYYY-MM-DD" :clearable="false" :disabled="loading" /></label>
        <el-button type="primary" :loading="loading" :disabled="!!rangeError" @click="applyRange">查询</el-button>
        <el-button :disabled="loading" @click="resetToday">今日</el-button>
        <el-button v-if="canExport" :loading="exporting" :disabled="loading || exporting || !!rangeError" @click="exportCsv">导出 CSV</el-button>
      </div>
      <p v-if="rangeError" class="dash-toolbar-hint" role="alert">{{ rangeError }}</p>
      <p v-else class="dash-toolbar-hint pn-muted">当前报表：{{ rangeTitle }}（北京时间）。<span v-if="canOrders">入住率与待收为当前快照。</span><span v-if="!canExport"> 综合 CSV 需同时拥有订单、照护及设备权限。</span></p>
    </section>
    <p v-if="exportError" class="dashboard-error pn-alert" data-tone="danger" role="alert">{{ exportError }}</p>
    <section v-if="workbench && !todoView" class="dash-workbench" aria-label="经营统计">
      <div class="wb-grid">
        <button v-if="canOrders" type="button" class="pn-card wb-card wb-card--link" @click="open('booking', orderQuery())"><span>{{ rangePrefix }}已办理入住 / 离店</span><strong>{{ countText(workbench.checkIns?.count) }} / {{ countText(workbench.checkOuts?.count) }}</strong><small>查看订单列表（全日期） ›</small></button>
        <component :is="canCare ? 'button' : 'div'" v-if="showCare" :type="canCare ? 'button' : undefined" class="pn-card wb-card" :class="{ 'wb-card--link': canCare }" @click="open('care')"><span>{{ rangePrefix }}完成照护</span><strong>{{ countText(workbench.completedCare?.count) }}</strong><small v-if="canCare">查看照护与日报 ›</small></component>
        <button v-if="canOrders" type="button" class="pn-card wb-card wb-card--link" @click="open('booking', boardQuery)"><span>入住率</span><strong>{{ occupancy?.sellable > 0 && Number.isFinite(occupancy.occupancyRate) ? `${(occupancy.occupancyRate * 100).toFixed(1)}%` : '—' }}</strong><small>{{ occupancy?.sellable === 0 ? '无可售房位' : `${countText(occupancy?.occupied)}/${countText(occupancy?.sellable)} 可售房位` }} · 当前快照 · 查看房态 ›</small></button>
        <button v-if="canOrders" type="button" class="pn-card wb-card wb-card--link wb-card--finance" @click="open('booking', { ...orderQuery(), payment: 'outstanding' })"><span>{{ rangePrefix }}实收 / 退款</span><strong>{{ money(finance?.todayCollectedCents) }} / {{ money(finance?.todayRefundedCents) }}</strong><small>当前待收 {{ money(finance?.openOutstandingCents) }} · 查看订单 ›</small></button>
      </div>
      <section v-if="canOrders" class="pn-card wb-list" aria-labelledby="dashboard-reviews">
        <h3 id="dashboard-reviews" class="wb-list-head">客户评价与口碑</h3>
        <template v-if="workbench.reviews">
          <p>共 {{ countText(workbench.reviews.count) }} 条评价 · 平均评分 {{ workbench.reviews.avgRating == null ? '—' : Number(workbench.reviews.avgRating).toFixed(1) + ' / 5' }}</p>
          <button v-for="review in workbench.reviews.recent || []" :key="review.orderId" type="button" class="wb-row"
            @click="open('booking', { tab: 'orders', orderId: review.orderId, orderNo: review.orderNo })">
            <span class="wb-row-main">
              <strong>{{ review.petName || '宠物' }} · {{ review.rating }} / 5</strong>
              <small>{{ review.orderNo || '#' + review.orderId }} · {{ showTime(review.createdAt) }}</small>
              <span>{{ review.comment || '无文字评价' }}</span>
            </span>
            <span class="wb-row-arrow" aria-hidden="true">›</span>
          </button>
          <p v-if="!workbench.reviews.recent?.length" class="pn-muted">所选日期暂无评价</p>
        </template>
        <p v-else class="pn-muted">评价暂不可用</p>
      </section>
      <details class="pn-card wb-definitions">
        <summary class="wb-definitions-title">指标口径说明</summary>
        <p class="pn-muted">当日待入住按预抵日期等于今日且仍待入住统计，待离店按预离日期等于今日且仍在住统计。需关注仅汇总获授权的待清洁房位、开放异常和告警，不与照护待办重复计数。</p>
        <dl v-if="definitions.length" class="wb-definitions-list">
          <div v-for="item in definitions" :key="item.key" class="wb-definition"><dt>{{ item.label }}</dt><dd>{{ item.text }}</dd></div>
        </dl>
      </details>
    </section>
    <p v-else-if="showReport && !todoView" class="pn-empty dashboard-empty">{{ loading ? '正在读取经营统计' : '经营统计暂不可用' }}</p>

    <section class="pn-card wb-list">
      <h4 class="wb-list-head"><span>站内通知<span v-if="staffNotifications?.unread">（{{ staffNotifications.unread }} 条未读）</span></span><el-button link size="small" @click="open('notifications')">查看全部</el-button></h4>
      <template v-if="staffNotifications?.items?.length">
        <p v-for="n in staffNotifications.items" :key="n.id" :class="{ unread: !n.read }">{{ n.title }}<small v-if="n.body && n.body !== n.title">{{ n.body }}</small> <el-button v-if="!n.read" link size="small" @click="markNotification(n)">标为已读</el-button></p>
      </template>
      <p v-else class="pn-muted">{{ stateText(staffNotifications, '暂无通知', '通知暂不可用') }}</p>
    </section>

    <section v-if="showBoard && !todoView" class="dash-main">
      <div class="dash-col">
        <header class="dash-col-head"><h3 class="pn-card-title">实时房态</h3></header>
        <div v-if="rooms?.length" class="pn-rack">
          <button
            v-for="room in rooms"
            :key="room.slotId"
            type="button"
            class="pn-rack__cell"
            :class="'pn-rack__cell--' + roomCellTone(room)"
            :data-slot-code="room.slotCode"
            @click="open('booking', boardQuery)"
          >
            <span class="pn-rack__code">{{ room.slotCode }}</span>
            <span v-if="canOrders" class="pn-code">{{ ordersById.get(String(room.currentOrderId))?.petName || '—' }}</span>
            <span class="pill" :class="roomPill(room)">{{ roomLabel(room) }}</span>
          </button>
        </div>
        <div v-else class="dashboard-empty pn-empty">{{ loading ? '正在读取房态' : rooms ? '暂无房位' : '房态暂不可用' }}</div>

        <template v-if="canOrders">
          <header class="dash-col-head"><h3 class="pn-card-title">近期订单</h3><el-button link @click="open('booking', orderQuery())">查看订单</el-button></header>
        <table v-if="orders?.items.length" class="overview-table pn-ledger">
          <thead>
            <tr><th scope="col">订单号</th><th scope="col">房位</th><th scope="col">入住日期</th><th scope="col">状态</th></tr>
          </thead>
          <tbody>
            <tr v-for="order in orders.items" :key="order.id" :data-order-id="order.id" :data-slot-code="order.slotCode">
              <td class="pn-code">{{ order.orderNo }}</td>
              <td class="pn-ledger__code">{{ order.slotCode }}</td>
              <td class="pn-ledger__time">{{ order.arrival }}</td>
              <td><span class="pill" :class="orderPill(order.status)">{{ orderStates[order.status] || order.status }}</span></td>
            </tr>
          </tbody>
        </table>
        <div v-else class="dashboard-empty pn-empty">{{ loading ? '正在读取订单' : orders ? '暂无寄养订单' : '订单暂不可用' }}</div>
        </template>
      </div>
    </section>
  </div>
</template>

<style scoped>
.dashboard { display: grid; grid-template-columns: minmax(0, 1fr); gap: 20px; min-width: 0; }

.dash-hero {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px 24px;
  flex-wrap: wrap;
  padding: 24px 28px;
}

@media (min-width: 1360px) {
  .dashboard .dash-hero { position: relative; background: #fffaf3; }
  .dashboard .dash-hero::after { content: ''; position: absolute; inset: 8px 35% 8px 30%; background: url('/nest/companions.jpg') center / contain no-repeat; mix-blend-mode: multiply; mask-image: radial-gradient(ellipse, black 48%, transparent 75%); pointer-events: none; }
}
.dash-hero-text { min-width: 0; }

.dash-title { margin: 8px 0 6px; color: var(--pn-ink-900); font-size: 28px; line-height: 36px; font-weight: 700; letter-spacing: -0.01em; }

.dash-summary { margin: 0; color: var(--pn-ink-600); font-size: 15px; line-height: 22px; }

.dash-hero-side { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; max-width: 100%; }
.dash-hero-side :deep(.el-button + .el-button) { margin-left: 0; }

.dash-toolbar { display: flex; flex-wrap: wrap; align-items: flex-end; justify-content: space-between; gap: 12px 20px; padding: 14px 20px; }
.dash-toolbar-fields { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 10px 12px; }
.dash-toolbar .pn-field { display: grid; gap: 4px; font-size: 13px; color: var(--pn-ink-600); }
.dash-toolbar .pn-field :deep(.el-date-editor.el-input) { width: 150px; }
.dash-toolbar :deep(.el-button) { min-height: 36px; }
.dash-toolbar-hint { margin: 0; font-size: 13px; color: var(--pn-danger); }
.dash-toolbar-hint.pn-muted { color: var(--pn-ink-500); }
.wb-definitions { display: grid; gap: 10px; padding: 14px 16px; background: var(--pn-brand-50); border: 1px solid var(--pn-brand-100); }
.wb-definitions-title { margin: 0; color: var(--pn-ink-900); font-size: 14px; font-weight: 700; cursor: pointer; }
.wb-definitions .pn-muted { font-size: 13px; }
.wb-definitions-list { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(280px, 100%), 1fr)); gap: 8px 18px; margin: 0; }
.wb-definition { display: grid; grid-template-columns: auto minmax(0, 1fr); align-items: baseline; gap: 8px; font-size: 13px; line-height: 1.55; }
.wb-definition dt { color: var(--pn-brand-700); font-weight: 700; white-space: nowrap; }
.wb-definition dd { margin: 0; color: var(--pn-ink-700); }

.dash-main .pn-rack__cell { justify-items: start; overflow-wrap: anywhere; }
.dash-workbench { display: grid; gap: 12px; }
.wb-grid, .wb-lists { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 14px; }
@media (max-width: 1160px) { .wb-grid, .wb-lists { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 600px) { .wb-lists { grid-template-columns: 1fr; } }
.wb-card { background: linear-gradient(115deg,#fff 60%,#fff4e5); }
.wb-card:nth-child(3), .wb-card:nth-child(7) { background: linear-gradient(115deg,#fff 60%,#e8f5e9); }
.wb-card:nth-child(5), .wb-card:nth-child(6) { background: linear-gradient(115deg,#fff 60%,#ffebe4); }
.wb-card:nth-child(3) strong, .wb-card:nth-child(7) strong { color: #397451; }
.wb-card:nth-child(5) strong, .wb-card:nth-child(6) strong { color: #b34c27; }
.wb-card { display: flex; flex-direction: column; gap: 4px; padding: 14px 16px; width: 100%; min-width: 0; appearance: none; font: inherit; text-align: left; text-decoration: none; }
.wb-card span { color: var(--pn-ink-600); font-size: 13px; }
.wb-card strong { color: var(--pn-ink-900); font-size: 26px; overflow-wrap: anywhere; }
.wb-card--finance strong { font-size: 20px; line-height: 32px; }
.wb-card small { color: var(--pn-ink-500); font-size: 12px; }
.wb-card--link { cursor: pointer; transition: border-color .15s ease, box-shadow .15s ease, transform .15s ease; }
.wb-card--link:hover { border-color: var(--pn-brand-600); box-shadow: var(--pn-shadow-card); transform: translateY(-1px); }
.wb-card--link:focus-visible { outline: none; border-color: var(--pn-brand-600); box-shadow: 0 0 0 3px var(--pn-brand-100); }
.wb-card--link:hover small { color: var(--pn-brand-700); }
.wb-list { padding: 14px 16px; }
.wb-list h4 { margin: 0 0 8px; font-size: 16px; }
.wb-list small { display: block; margin-top: 3px; font-size: 12px; color: var(--pn-ink-500); font-weight: 400; }
.wb-row + .wb-row, .wb-list p + p { border-top: 1px solid var(--pn-line-faint); padding-top: 9px; }
.wb-list-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.wb-list-head :deep(.el-button.is-link) { --el-button-text-color: var(--pn-brand-600); font-size: 12px; }
.wb-list p { margin: 4px 0; font-size: 13px; color: var(--pn-ink-600); }
.wb-list p.unread { color: var(--pn-brand-700); font-weight: 600; }
.wb-row { display: flex; justify-content: space-between; align-items: center; gap: 10px; width: calc(100% + 12px); margin: 2px -6px; padding: 5px 6px; border: 0; border-radius: 8px; background: transparent; color: var(--pn-ink-600); font: inherit; font-size: 13px; line-height: 1.5; text-align: left; cursor: pointer; }
button.wb-row:hover, button.wb-row:focus-visible { background: var(--pn-brand-50); color: var(--pn-brand-700); outline: none; }
div.wb-row { cursor: default; }
.wb-schedule { max-height: 24rem; overflow: auto; }
.wb-row-main { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.wb-row-side { flex: none; display: inline-flex; align-items: center; gap: 6px; }
.wb-row-arrow { flex: none; color: var(--pn-brand-600); font-weight: 700; }

.dash-main { display: grid; grid-template-columns: minmax(0, 1fr); gap: 20px; align-items: start; }

.dash-col { display: grid; grid-template-columns: minmax(0, 1fr); gap: 12px; min-width: 0; }

.dash-col-head { display: flex; justify-content: space-between; align-items: center; gap: 8px 16px; flex-wrap: wrap; margin-top: 4px; }

.dashboard-error { margin: 0; align-items: center; justify-content: space-between; }
.dashboard-error :deep(.el-button.is-link) { --el-button-text-color: var(--pn-danger); color: var(--pn-danger); flex: none; }

.dashboard-empty { margin-top: 4px; }

@media (max-width: 640px) {
  .dash-hero { flex-direction: column; align-items: flex-start; padding: 20px; }
  .dash-hero-side { max-width: 100%; }
  .overview-table { display: block; overflow-x: auto; white-space: nowrap; }
}
</style>
