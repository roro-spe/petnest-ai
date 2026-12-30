<script setup>
/**
 * Bookings.vue —— 预订与房态容器
 *
 * 职责：订单列表 / 房态看板编排、现场办理（入住 / 离店 / 清洁）、页签切换、
 * 生命周期。抽屉代订、账单、续住、退款编排下沉到 ./bookings/ 组合式函数，
 * 请求仍走 staffApi，路径、时机与次数与原实现一致。
 */
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { staffApi, DEFAULT_PAGE_SIZE, idempotencyKey } from '@/utils/staffApi'
import { todayShanghai, addShanghaiDays, compareShanghaiDay } from '@/utils/shanghaiTime'
import PnConfirmDialog from '@/components/petnest/PnConfirmDialog.vue'
import BookingBoard from './bookings/BookingBoard.vue'
import OrderTable from './bookings/OrderTable.vue'
import BookingDrawer from './bookings/BookingDrawer.vue'
import OrderBillDialog from './bookings/OrderBillDialog.vue'
import ExtendDialog from './bookings/ExtendDialog.vue'
import SlotEnvironment from './bookings/SlotEnvironment.vue'
import { liveStatusLabel } from './bookings/common'
import { useDrawer } from './bookings/useDrawer'
import { useBill } from './bookings/useBill'
import { useExtend } from './bookings/useExtend'
import { useRefund } from './bookings/useRefund'

// 保留 module.vue 透传的 token 入参；登录态由 staffApi 从 Cookie 自动携带，页面不再手写 Bearer。
const props = defineProps({ token: String, canReadOrders: { type: Boolean, default: true } })
const route = useRoute()
const router = useRouter()
const today = todayShanghai
const writable = computed(() => props.canReadOrders)
const statusList = ['RESERVED', 'CHECKED_IN', 'CHECKED_OUT', 'CANCELLED']
const queryText = key => typeof route.query[key] === 'string' ? route.query[key] : ''

// ---------- 订单列表 ----------
const orders = ref([])
const page = ref(1)
const pageSize = ref(DEFAULT_PAGE_SIZE)
const total = ref(0)
const error = ref('')
const loading = ref(false)
const busy = ref(false)
const queryNo = ref('')
const queryStatus = ref('')
let filters = {}
let listSequence = 0

// ---------- 房态看板 ----------
const todayStr = ref(today())
const range = ref([todayStr.value, addShanghaiDays(todayStr.value, 6)]) // 可见日期边界；请求时将末日转为排他结束日
const calendar = ref([])
const calendarError = ref('')
let calendarSequence = 0

const operationMessage = ref('')

// ---------- 清洁确认 ----------
const cleanDialogVisible = ref(false)
const cleaning = ref(false)
const cleanSlot = ref(null)
const checkInOrder = ref(null)
const checkInLoading = ref(false)
const checkInError = ref('')
const checkInSlot = computed(() => calendar.value.find(slot => slot.slotCode === checkInOrder.value?.slotCode))
const healthLabel = { VALID: '档案有效', EXPIRED: '有已过期项目', MISSING: '有缺失项目' }
const checkInVisible = computed({
  get: () => !!checkInOrder.value,
  set: show => { if (!show && !busy.value) checkInOrder.value = null }
})
let checkInSequence = 0

const activeTab = computed(() => props.canReadOrders && queryText('tab') === 'orders' ? 'orders' : 'board')
let boardSequence = 0
const boardOrders = ref([])
const boardScope = ref('')
const unsupportedPayment = computed(() => activeTab.value === 'orders' && queryText('payment') === 'outstanding')

// ---------- 订单列表 ----------
async function loadOrders() {
  const sequence = ++listSequence
  loading.value = true
  error.value = ''
  try {
    const result = await staffApi.get('/staff/orders', {
      params: { page: page.value, size: pageSize.value, ...filters }
    })
    if (sequence !== listSequence) return
    if (page.value > 1 && !result.items.length) {
      page.value = Math.max(1, Math.ceil(result.total / pageSize.value))
      await loadOrders()
      return
    }
    orders.value = result.items
    total.value = result.total
  } catch (e) {
    if (e.name === 'CanceledError') return
    if (sequence === listSequence) error.value = e.message
  } finally {
    if (sequence === listSequence) loading.value = false
  }
}

function applyFilters(reset = false) {
  if (reset) { queryNo.value = ''; queryStatus.value = '' }
  const orderNo = queryNo.value.trim()
  const status = queryStatus.value
  if (orderNo === queryText('orderNo') && status === queryText('status') && !queryText('payment')) {
    page.value = 1
    loadOrders()
    return
  }
  router.replace({ path: route.path, query: { tab: 'orders', orderNo: orderNo || undefined, status: status || undefined } })
}

async function loadBoardOrders() {
  if (!props.canReadOrders) return
  const sequence = ++boardSequence
  try {
    const chunks = await Promise.all(['RESERVED', 'CHECKED_IN'].map(async status => {
      const first = await staffApi.get('/staff/orders', { params: { page: 1, size: DEFAULT_PAGE_SIZE, status } })
      return { items: first.items || [], complete: first.total <= DEFAULT_PAGE_SIZE }
    }))
    if (sequence !== boardSequence) return
    boardOrders.value = chunks.flatMap(chunk => chunk.items)
    boardScope.value = chunks.every(chunk => chunk.complete) ? '' : '到离店待办仅显示已读取的订单；房态以日历为准。'
  } catch {
    if (sequence === boardSequence) boardScope.value = '到离店待办读取失败；房态仍以日历为准。'
  }
}

function onPageChange({ page: nextPage, pageSize: nextSize }) {
  page.value = nextPage
  pageSize.value = nextSize
  loadOrders()
}

// ---------- 房态看板 ----------
async function loadCalendar() {
  const sequence = ++calendarSequence
  const [from, to] = range.value
  calendarError.value = ''
  if (!from || !to || compareShanghaiDay(from, to) > 0) {
    calendarError.value = '请选择有效的房态起止日期'
    return
  }
  try {
    // 界面结束日为可见末日；日历接口采用排他结束日。单日范围也要包含当天。
    const exclusiveTo = addShanghaiDays(to, 1)
    const result = await staffApi.get('/staff/calendar', { params: { from, to: exclusiveTo } })
    if (sequence === calendarSequence && from === range.value[0] && to === range.value[1]) {
      calendar.value = result
    }
  } catch (e) {
    if (e.name === 'CanceledError') return
    if (sequence === calendarSequence) {
      calendar.value = []
      calendarError.value = e.message
    }
  }
}

/** 各快捷区间的起止（上海时区） */
function quickRanges() {
  const day = todayStr.value
  return {
    today: [day, day],
    week: [day, addShanghaiDays(day, 6)],
    nextWeek: [addShanghaiDays(day, 7), addShanghaiDays(day, 13)]
  }
}

const activeQuick = computed(() => {
  const [from, to] = range.value || []
  if (!from || !to) return ''
  const ranges = quickRanges()
  for (const key of ['today', 'week', 'nextWeek']) {
    if (ranges[key][0] === from && ranges[key][1] === to) return key
  }
  return ''
})

function applyQuick(key) {
  onRangeChange(quickRanges()[key])
}

function onRangeChange(next) {
  if (!next || next.length !== 2) return
  range.value = next
  loadCalendar()
}

// ---------- 现场办理（入住 / 离店 / 清洁） ----------
const actionKeys = new Map()
async function onsite(path, body) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  const signature = path + JSON.stringify(body)
  const requestKey = actionKeys.get(signature) || idempotencyKey()
  actionKeys.set(signature, requestKey)
  try {
    await staffApi.post(path, body, { idempotencyKey: requestKey })
    actionKeys.delete(signature)
    return true
  } catch (e) {
    if (e.name === 'CanceledError') return
    error.value = e.message
    if (e.status === 409) await loadOrders()
  } finally {
    await reload()
    busy.value = false
  }
}

function submitStay(order, action) {
  return onsite('/staff/orders/' + order.id + '/' + action, { version: order.version, note: '店员现场办理' })
}

async function stay(order, action) {
  if (!writable.value || busy.value) return
  if (action !== 'check-in') {
    await submitStay(order, action)
    return
  }
  const sequence = ++checkInSequence
  checkInOrder.value = order
  checkInError.value = ''
  checkInLoading.value = true
  await Promise.all([
    loadCalendar(),
    staffApi.get('/staff/orders/' + encodeURIComponent(order.id))
      .then(detail => {
        if (sequence === checkInSequence && checkInOrder.value) checkInOrder.value = detail
      })
      .catch(error => {
        if (sequence === checkInSequence) checkInError.value = error.message || '订单信息刷新失败，请人工核对'
      })
  ])
  if (sequence === checkInSequence) checkInLoading.value = false
}

async function confirmCheckIn() {
  const order = checkInOrder.value
  if (!order || !writable.value || checkInLoading.value || busy.value) return
  if (await submitStay(order, 'check-in')) checkInOrder.value = null
  else checkInError.value = error.value || '入住办理失败，请重试'
}

function openClean(slot) {
  cleanSlot.value = slot
  cleanDialogVisible.value = true
}

async function onConfirmClean() {
  const slot = cleanSlot.value
  if (!slot) return
  cleaning.value = true
  try {
    await onsite('/staff/slots/' + slot.slotId + '/confirm-cleaning', {
      version: slot.version,
      previousOrderId: slot.cleaningOrderId,
      note: '清洁消毒完成'
    })
    cleanDialogVisible.value = false
  } finally {
    cleaning.value = false
  }
}

// ---------- 组合式编排 ----------
const reload = async () => { await Promise.all([loadOrders(), loadCalendar(), loadBoardOrders()]) }
const reloadOrders = async () => { await loadOrders() }
const notify = msg => { operationMessage.value = msg }

function resetListFilters() {
  page.value = 1
  queryNo.value = ''
  queryStatus.value = ''
  filters = {}
}

const {
  drawer,
  drawerError,
  availabilityLoaded,
  keyword,
  owners,
  ownerTotal,
  pets,
  petTotal,
  ownerId,
  petId,
  arrival,
  departure,
  slotId,
  slots,
  drawerQuote,
  drawerQuoteError,
  findOwners,
  chooseOwner,
  pageOwners,
  pagePets,
  availability,
  loadDrawerQuote,
  book
} = useDrawer({ busy, resetListFilters, reload })

const {
  billDialog,
  bill,
  billError,
  billExporting,
  openBill,
  printBill,
  exportBill
} = useBill()

watch(() => queryText('orderId'), id => {
  if (route.path === '/petnest/bookings' && writable.value && /^\d+$/.test(id)) openBill({ id })
}, { immediate: true })
watch(billDialog, visible => {
  if (!visible && route.path === '/petnest/bookings' && queryText('orderId')) {
    const { orderId, ...query } = route.query
    router.replace({ path: route.path, query })
  }
})

const {
  extendDialog,
  extendOrder,
  extendError,
  extendForm,
  extendQuote,
  extendQuoteError,
  extendBusy,
  canSubmitExtend,
  loadExtendQuote,
  openExtend,
  submitExtend
} = useExtend({ reload, reloadOrders, notify })

const {
  refundVisible,
  refundReason,
  refunding,
  refundOrder,
  refundError,
  refundDetail,
  openRefund,
  confirmRefund
} = useRefund({ reload, reloadOrders, notify })

// ---------- 生命周期：今天不固化，定时刷新跨午夜日期 ----------
let todayTimer = null
watch(() => [route.path, activeTab.value, queryText('orderNo'), queryText('status'), queryText('create'), queryText('payment')], ([path, tab, orderNo, status, create], previous) => {
  if (path !== '/petnest/bookings') return
  if (tab === 'orders') {
    queryNo.value = orderNo
    queryStatus.value = statusList.includes(status) ? status : ''
    filters = { orderNo: queryNo.value, status: queryStatus.value }
    page.value = 1
    loadOrders()
  }
  if (create === '1' && previous?.[4] !== '1' && writable.value) drawer.value = true
}, { immediate: true })
watch(drawer, visible => {
  if (!visible && route.path === '/petnest/bookings' && queryText('create') === '1') {
    const { create, ...query } = route.query
    router.replace({ path: route.path, query })
  }
})
onMounted(() => {
  loadCalendar()
  loadBoardOrders()
  todayTimer = setInterval(() => { todayStr.value = today() }, 60000)
})
onUnmounted(() => {
  if (todayTimer) clearInterval(todayTimer)
})
</script>

<template>
  <section class="booking">
    <header class="booking-top">
      <div>
        <h1 class="pn-page-title">{{ activeTab === 'board' ? '房态总览' : '预订管理' }}</h1>
        <p class="pn-page-desc">查看和管理房间预订与入住情况</p>
      </div>
      <div class="booking-tools">
        <button v-if="canReadOrders" type="button" class="switch-view" @click="router.push({ path: route.path, query: { tab: activeTab === 'board' ? 'orders' : 'board' } })">{{ activeTab === 'board' ? '订单列表' : '房态看板' }}</button>
        <div v-if="activeTab === 'board'" class="board-quick">
          <el-button :type="activeQuick === 'today' ? 'primary' : 'default'" @click="applyQuick('today')">今天</el-button>
          <el-button :type="activeQuick === 'week' ? 'primary' : 'default'" @click="applyQuick('week')">本周</el-button>
          <el-button :type="activeQuick === 'nextWeek' ? 'primary' : 'default'" @click="applyQuick('nextWeek')">下周</el-button>
          <el-date-picker
            :model-value="range"
            type="daterange"
            range-separator="至"
            start-placeholder="起始日期"
            end-placeholder="截止日期"
            value-format="YYYY-MM-DD"
            :clearable="false"
            @update:model-value="onRangeChange"
          />
        </div>
        <el-button v-if="writable" type="primary" round @click="drawer = true">＋ 代客预订</el-button>
      </div>
    </header>

    <p v-if="error" role="alert" class="pn-alert" data-tone="danger">{{ error }}</p>
    <p v-if="calendarError && activeTab === 'board'" class="pn-alert" data-tone="danger" role="alert">{{ calendarError }}</p>
    <p v-if="operationMessage" role="status" class="pn-alert" data-tone="success">{{ operationMessage }}</p>
    <p v-if="unsupportedPayment" class="pn-alert" role="status">此列表未按待收过滤，请查看订单余额。</p>
    <p v-else-if="activeTab === 'orders' && queryText('payment') === 'outstanding'" class="pn-alert" role="status">当前仅显示有待收余额的订单。<button type="button" class="switch-view" @click="applyFilters(true)">清除筛选</button></p>
    <p v-if="activeTab === 'board' && boardScope" class="pn-alert" role="status">{{ boardScope }}</p>

    <BookingBoard
      v-if="activeTab === 'board'"
      :calendar="calendar"
      :orders="boardOrders"
      :show-todos="canReadOrders"
      :writable="writable"
      :today-str="todayStr"
      :loading="loading"
      :busy="busy"
      @book-cell="({ slot, date }) => { drawer = true; arrival = date; departure = addShanghaiDays(date, 1); slotId = slot.slotId }"
      @clean-slot="openClean"
      @stay="stay"
    />

    <OrderTable
      v-else
      :orders="orders"
      :loading="loading"
      :error="error"
      :busy="busy"
      :total="total"
      :page="page"
      :page-size="pageSize"
      :query-no="queryNo"
      :query-status="queryStatus"
      :writable="writable"
      @update:query-no="queryNo = $event"
      @update:query-status="queryStatus = $event"
      @apply-filters="applyFilters"
      @refresh="loadOrders"
      @change-page="onPageChange"
      @stay="stay"
      @extend="openExtend"
      @bill="openBill"
      @cancel="openRefund"
    />

    <BookingDrawer
      v-model="drawer"
      v-model:keyword="keyword"
      v-model:owner-id="ownerId"
      v-model:pet-id="petId"
      v-model:arrival="arrival"
      v-model:departure="departure"
      v-model:slot-id="slotId"
      :busy="busy"
      :drawer-error="drawerError"
      :availability-loaded="availabilityLoaded"
      :owners="owners"
      :owner-total="ownerTotal"
      :pets="pets"
      :pet-total="petTotal"
      :slots="slots"
      :drawer-quote="drawerQuote"
      :drawer-quote-error="drawerQuoteError"
      @search-owners="findOwners"
      @choose-owner="chooseOwner"
      @page-owners="pageOwners"
      @page-pets="pagePets"
      @availability="availability"
      @select-slot="loadDrawerQuote"
      @book="book"
    />

    <OrderBillDialog
      v-model="billDialog"
      :bill="bill"
      :bill-error="billError"
      :bill-exporting="billExporting"
      @print="printBill"
      @export="exportBill"
    />

    <ExtendDialog
      v-model="extendDialog"
      v-model:form="extendForm"
      :order="extendOrder"
      :error="extendError"
      :quote="extendQuote"
      :quote-error="extendQuoteError"
      :busy="extendBusy"
      :can-submit="canSubmitExtend"
      @refresh-quote="loadExtendQuote"
      @submit="submitExtend"
    />

    <PnConfirmDialog
      v-model="checkInVisible"
      title="核对并办理入住"
      :description="checkInOrder ? [checkInOrder.orderNo, checkInOrder.petName, checkInOrder.slotCode].filter(Boolean).join(' · ') : ''"
      confirm-text="确认入住"
      :loading="busy"
      :disable-confirm="checkInLoading || checkInOrder?.status !== 'RESERVED'"
      @confirm="confirmCheckIn"
    >
      <p v-if="checkInLoading" role="status">正在刷新订单和房位信息…</p>
      <p v-if="checkInError || calendarError" class="pn-alert" data-tone="warning" role="alert">{{ [checkInError, calendarError].filter(Boolean).join(' · ') }}</p>
      <div class="check-in-facts">
        <section class="pn-card">
          <strong>房位清洁</strong>
          <p>{{ checkInSlot ? liveStatusLabel(checkInSlot.liveState) : '房位状态暂不可用' }}</p>
        </section>
        <section class="pn-card">
          <strong>房位环境</strong>
          <SlotEnvironment :environment="checkInSlot?.environment" />
        </section>
        <section class="pn-card">
          <strong>宠物健康与禁忌</strong>
          <p>{{ healthLabel[checkInOrder?.petHealthSummary?.status] || '健康信息暂不可用，请人工核对' }}</p>
          <p v-if="checkInOrder?.petHealthSummary?.expiredCount">过期 {{ checkInOrder.petHealthSummary.expiredCount }} 项</p>
          <p v-if="checkInOrder?.petHealthSummary?.missingCount">缺失 {{ checkInOrder.petHealthSummary.missingCount }} 项</p>
          <p v-if="checkInOrder?.petHealthSummary?.allergyNote">过敏：{{ checkInOrder.petHealthSummary.allergyNote }}</p>
          <p v-if="checkInOrder?.petHealthSummary?.tabooNote">禁忌：{{ checkInOrder.petHealthSummary.tabooNote }}</p>
        </section>
      </div>
    </PnConfirmDialog>

    <PnConfirmDialog
      v-model="cleanDialogVisible"
      title="确认清洁消毒"
      description="确认已完成该房位的清洁消毒？"
      confirm-text="确认完成"
      danger
      :loading="cleaning"
      @confirm="onConfirmClean"
    />

    <PnConfirmDialog
      v-model="refundVisible"
      v-model:reason="refundReason"
      title="取消预订并退款"
      danger
      :loading="refunding"
      :refund="refundDetail"
      :description="refundOrder ? ['订单 ' + refundOrder.orderNo, refundOrder.petName, refundOrder.slotCode, refundOrder.arrival + ' 至 ' + refundOrder.departure].filter(Boolean).join('  ·  ') : ''"
      :disable-confirm="!refundDetail"
      :confirm-text="refundDetail ? '确认取消并退款 ¥' + (refundDetail.refundableCents / 100).toFixed(2) : '确认取消并退款'"
      cancel-text="再想想"
      @confirm="confirmRefund"
    >
      <p v-if="refundError" role="alert" class="pn-alert" data-tone="danger">{{ refundError }}</p>
      <p v-else-if="!refundDetail" role="status">正在获取退款明细…</p>
    </PnConfirmDialog>
  </section>
</template>

<style scoped>
.check-in-facts { display: grid; gap: 8px; }
.check-in-facts .pn-card { display: grid; gap: 4px; padding: 10px; overflow-wrap: anywhere; }
.booking { display: grid; grid-template-columns: minmax(0, 1fr); gap: 16px; min-width: 0; }
.booking .pn-page-head { margin-bottom: 2px; }
.booking .pn-page-desc { margin-top: 6px; }
.booking-tabs { margin-bottom: 16px; }
.booking > .pn-alert { margin: 0; }
.booking-top,.booking-tools { display:flex; align-items:center; justify-content:space-between; flex-wrap:wrap; gap:12px; }
.booking-tools .switch-view { border:0; background:transparent; color:var(--pn-brand-700); cursor:pointer; font-weight:600; }
.booking-tools .el-button { border-radius:24px; box-shadow:0 4px 8px #8d442028; }
.booking-top .pn-page-title { font-size:26px; }
.booking-top .pn-page-desc { margin:3px 0 0; font-size:14px; }
.board-quick { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.board-quick .el-button { min-height: 40px; }
.board-quick { gap:0; background:#fff9f3; border-radius:32px; box-shadow:0 2px 8px #814a2412; }
.board-quick .el-button { min-height:34px; margin:0; border:0; border-radius:24px; padding:6px 16px; }
.board-quick :deep(.el-date-editor) { width:250px; max-width:100%; margin-left:14px; }
</style>
