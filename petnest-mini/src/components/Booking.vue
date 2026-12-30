<script setup>
import { petAvatar } from '../services/pet-avatar.js'
import { computed, ref, onMounted, watch } from 'vue'
import { petLabel } from '../services/pet-label.js'
import { store } from '../services/store.js'
import { ORDER_STATUS_MAP, PAYMENT_STATUS_MAP, messageForCode, FEEDBACK_TONE, speciesLabel } from '../services/constants.js'
import { shanghaiDateText, isValidDayText } from '../services/time.js'
import PnFeedback from './shared/PnFeedback.vue'
import PnDatePicker from './shared/PnDatePicker.vue'
import PnReasonSheet from './shared/PnReasonSheet.vue'
import PnRangeCalendar from './booking-care/PnRangeCalendar.vue'

const props = defineProps({ api: Function, mode: String, focusOrderId: String })
const emit = defineEmits(['profile', 'orders-changed', 'update:mode'])

const pets = ref([])
const petId = ref('')
const arrival = ref('')
const departure = ref('')
const slots = ref([])
const selected = ref('')
const orders = ref([])
const busy = ref(false)

const feedback = ref({ tone: FEEDBACK_TONE.INFO, text: '' })
function setFeedback(tone, text) { feedback.value = { tone, text } }
function clearFeedback() { feedback.value.text = '' }

const petPage = ref(1)
const petTotal = ref(0)
const orderPage = ref(1)
const orderTotal = ref(0)
const PAGE_SIZE = 20

const searching = ref(false)
const loadingPets = ref(false)
const loadingOrders = ref(false)
const petError = ref(false)
const orderError = ref(false)
const expanded = ref(null)

const quote = ref(null)
const quoteError = ref('')
const quoteLoading = ref(false)
const bill = ref(null)
const billError = ref('')
const paying = ref(false)
const extending = ref(false)
const reviewing = ref(false)
const reviewForm = ref({ rating: 5, comment: '' })

let quoteSeq = 0
let petSeq = 0
let latestOrderRequest = 0

const money = cents => '¥' + (Number(cents || 0) / 100).toFixed(2)

const unpaid = computed(() => orders.value.find(o => o.status === 'RESERVED' && o.outstandingCents > 0))
function showUnpaid() {
  focusId.value = String(unpaid.value.id)
  orderFilter.value = ''
  orderPage.value = 1
  emit('update:mode', 'orders')
}
const chosen = computed(() => slots.value.find(slot => slot.slotId === selected.value))
const nights = computed(() => (Date.parse(departure.value) - Date.parse(arrival.value)) / 86400000)
const petOptions = computed(() => pets.value.map(petLabel))
const selectedPetIndex = computed(() => pets.value.findIndex(pet => pet.id === petId.value))

const petPages = computed(() => Math.max(1, Math.ceil(petTotal.value / PAGE_SIZE)))
const orderPages = computed(() => Math.max(1, Math.ceil(orderTotal.value / PAGE_SIZE)))
const hasMorePets = computed(() => petPage.value * PAGE_SIZE < petTotal.value)
const hasMoreOrders = computed(() => orderPage.value * PAGE_SIZE < orderTotal.value)

const ratingOptions = ['1 星', '2 星', '3 星', '4 星', '5 星']
const orderFilter = ref('')
// 从首页首次进入时，订单 ID 已由页面传入，watch 不会触发首次赋值。
const focusId = ref(props.focusOrderId || '')
const pendingCancel = new Map()
let key = ''
const newKey = () => `order-${Date.now()}-${Math.random().toString(36).slice(2)}`

/* ---------------- 日期工具（上海时区，服务端最终裁决） ---------------- */

function shiftDayText(dayText, delta) {
  if (!isValidDayText(dayText)) return ''
  const d = new Date(dayText + 'T00:00:00Z')
  d.setUTCDate(d.getUTCDate() + delta)
  const y = d.getUTCFullYear()
  const m = String(d.getUTCMonth() + 1).padStart(2, '0')
  const day = String(d.getUTCDate()).padStart(2, '0')
  return `${y}-${m}-${day}`
}

const EXPIRED_DATE_MESSAGE = '离店日期必须晚于门店今天'
function isExpiredRange(a, b) {
  if (!a || !b) return false
  return b <= shanghaiDateText(0)
}

/* ---------------- 数据加载 ---------------- */

async function loadPets(append = false, silent = false) {
  const seq = ++petSeq
  // 静默刷新（下拉刷新）不翻整页加载占位，保留已有列表避免闪烁
  if (!silent) loadingPets.value = true
  petError.value = false
  try {
    const r = await props.api('/owner/pets?page=' + petPage.value + '&size=' + PAGE_SIZE)
    if (seq !== petSeq) return
    if (r.statusCode !== 200) throw Error('宠物加载失败，请重试')
    const items = r.data.items || []
    pets.value = append ? [...pets.value, ...items] : items
    petTotal.value = r.data.total || 0
    if (selectedPetIndex.value < 0) petId.value = ''
  } catch { if (seq === petSeq) { if (append) petPage.value -= 1; petError.value = true } }
  finally { if (seq === petSeq && !silent) loadingPets.value = false }
}

function loadMorePets() {
  if (loadingPets.value || petError.value || !hasMorePets.value) return
  petPage.value += 1
  loadPets(true)
}

async function loadOrders(append = false, silent = false) {
  const request = ++latestOrderRequest
  // 静默刷新（下拉刷新）不翻整页加载占位，保留已有列表避免闪烁
  if (!silent) loadingOrders.value = true
  orderError.value = false
  expanded.value = null
  try {
    const r = await props.api('/owner/orders?page=' + orderPage.value + '&size=' + PAGE_SIZE + '&status=' + orderFilter.value)
    if (request !== latestOrderRequest) return
    if (r.statusCode !== 200) throw Error()
    const items = r.data.items || []
    orders.value = append ? [...orders.value, ...items] : items
    orderTotal.value = r.data.total || 0
  } catch { if (request === latestOrderRequest) { if (append) orderPage.value -= 1; orderError.value = true } }
  finally { if (request === latestOrderRequest && !silent) loadingOrders.value = false }
  if (request === latestOrderRequest && !orderError.value) await focusOrder()
}

function loadMoreOrders() {
  if (loadingOrders.value || orderError.value || !hasMoreOrders.value) return
  orderPage.value += 1
  loadOrders(true)
}

async function focusOrder() {
  const id = focusId.value
  focusId.value = ''
  if (!id) return
  let target = orders.value.find(order => String(order.id) === String(id))
  if (!target) {
    try {
      const r = await props.api('/owner/orders/' + id)
      if (r.statusCode !== 200 || !r.data) { setFeedback(FEEDBACK_TONE.WARNING, '未找到对应订单'); return }
      target = r.data
      orders.value = [target, ...orders.value]
    } catch { setFeedback(FEEDBACK_TONE.ERROR, '订单加载失败，请重试'); return }
  }
  if (expanded.value !== target.id) await toggleDetail(target)
}

function filterOrders(status) {
  orderFilter.value = status
  orderPage.value = 1
  clearFeedback()
  loadOrders(false)
}

/* ---------------- 报价 / 房位 ---------------- */

watch([petId, arrival, departure], () => {
  clearFeedback()
  slots.value = []
  selected.value = ''
  key = ''
}, { flush: 'sync' })

watch(selected, async id => {
  const seq = ++quoteSeq
  quote.value = null
  quoteError.value = ''
  quoteLoading.value = false
  if (!id) return
  quoteLoading.value = true
  try {
    const r = await props.api(`/owner/quote?slotId=${encodeURIComponent(id)}&arrival=${arrival.value}&departure=${departure.value}`)
    if (seq !== quoteSeq) return
    if (r.statusCode === 200) quote.value = r.data
    else quoteError.value = messageForCode(r.data && r.data.code, '费用计算失败，请稍后重试')
  } catch { if (seq === quoteSeq) quoteError.value = '费用计算失败，请稍后重试' }
  finally { if (seq === quoteSeq) quoteLoading.value = false }
})

async function search() {
  if (!petId.value || !isValidDayText(arrival.value) || !isValidDayText(departure.value) || arrival.value >= departure.value) {
    setFeedback(FEEDBACK_TONE.WARNING, '请选择宠物和有效的入住、离店日期')
    return
  }
  if (isExpiredRange(arrival.value, departure.value)) {
    slots.value = []
    selected.value = ''
    setFeedback(FEEDBACK_TONE.WARNING, EXPIRED_DATE_MESSAGE)
    return
  }
  selected.value = ''
  slots.value = []
  clearFeedback()
  searching.value = true
  const requested = [petId.value, arrival.value, departure.value].join('|')
  try {
    const q = `petId=${encodeURIComponent(petId.value)}&arrival=${arrival.value}&departure=${departure.value}`
    const r = await props.api('/owner/availability?' + q)
    if (requested !== [petId.value, arrival.value, departure.value].join('|')) return
    if (r.statusCode === 422) {
      slots.value = []
      selected.value = ''
      setFeedback(FEEDBACK_TONE.WARNING, r.data && r.data.code === 'INVALID_DATE_RANGE' ? EXPIRED_DATE_MESSAGE : '日期无效，请重新选择')
      return
    }
    if (r.statusCode !== 200) throw Error('查询房位失败')
    slots.value = r.data.items || r.data
    if (!slots.value.length) setFeedback(FEEDBACK_TONE.INFO, '所选日期暂无可用房位')
  } catch (e) {
    if (requested === [petId.value, arrival.value, departure.value].join('|')) setFeedback(FEEDBACK_TONE.ERROR, e.message)
  } finally { searching.value = false }
}

/* ---------------- 下单 / 支付 / 续住 / 取消 / 评价 ---------------- */

async function book() {
  if (!selected.value || busy.value || loadingPets.value || petError.value) return
  if (quoteError.value) { setFeedback(FEEDBACK_TONE.ERROR, quoteError.value); return }
  if (!quote.value) { setFeedback(FEEDBACK_TONE.WARNING, '请等待费用计算完成'); return }
  busy.value = true
  clearFeedback()
  if (!key) key = newKey()
  try {
    const r = await props.api('/owner/orders', {
      method: 'POST',
      headers: { 'Idempotency-Key': key },
      data: { petId: petId.value, slotId: selected.value, arrival: arrival.value, departure: departure.value }
    })
    if (r.statusCode === 422) {
      slots.value = []; selected.value = ''; key = ''
      setFeedback(FEEDBACK_TONE.WARNING, r.data && r.data.code === 'INVALID_DATE_RANGE' ? EXPIRED_DATE_MESSAGE : messageForCode(r.data && r.data.code, '日期无效，请重新选择'))
      return
    }
    if (r.statusCode === 409) {
      setFeedback(FEEDBACK_TONE.WARNING, '预订冲突，请重新查询可用房位')
      key = ''; selected.value = ''; slots.value = []
      return
    }
    if (r.statusCode !== 201 && r.statusCode !== 200) {
      setFeedback(FEEDBACK_TONE.ERROR, messageForCode(r.data && r.data.code, '预订失败，请检查信息后重试'))
      return
    }
    key = ''; selected.value = ''; slots.value = []; quote.value = null
    const total = r.data && r.data.totalCents ? money(r.data.totalCents) : ''
    setFeedback(FEEDBACK_TONE.SUCCESS, total ? ('预订成功，待支付 ' + total) : '预订成功')
    orderFilter.value = ''
    orderPage.value = 1
    emit('orders-changed')
    emit('update:mode', 'orders')
  } catch (e) {
    setFeedback(FEEDBACK_TONE.ERROR, e.message + '，可重试本次提交')
  } finally { busy.value = false }
}

async function loadBill(order) {
  bill.value = null
  billError.value = ''
  try {
    const r = await props.api('/owner/orders/' + order.id + '/bill')
    if (r.statusCode === 200) bill.value = r.data
    else billError.value = '账单加载失败，请重试'
  } catch { billError.value = '账单加载失败，请重试' }
}

async function toggleDetail(order) {
  if (expanded.value === order.id) { expanded.value = null; bill.value = null; billError.value = ''; return }
  expanded.value = order.id
  reviewForm.value = { rating: 5, comment: '' }
  await loadBill(order)
}

async function refreshOrdersAndBill(order) {
  emit('orders-changed')
  await loadOrders(false)
  if (expanded.value === order.id && order) await loadBill(order)
}

async function pay(order) {
  if (!order || paying.value || !order.outstandingCents) return
  paying.value = true
  clearFeedback()
  try {
    const r = await props.api('/owner/orders/' + order.id + '/pay', {
      method: 'POST',
      headers: { 'Idempotency-Key': newKey() },
      data: { amountCents: order.outstandingCents, note: '模拟支付' }
    })
    if (r.statusCode !== 200) { setFeedback(FEEDBACK_TONE.ERROR, messageForCode(r.data && r.data.code, '支付失败，请重试')); return }
    setFeedback(FEEDBACK_TONE.SUCCESS, '支付成功 ' + money(order.outstandingCents))
    await refreshOrdersAndBill(order)
  } catch { setFeedback(FEEDBACK_TONE.ERROR, '支付失败，请检查网络后重试') }
  finally { paying.value = false }
}

/* 续住：页面内日期选择器，min = 当前离店日 + 1 */
const extendSheet = ref({ visible: false, order: null, newDeparture: '' })
const extendMin = computed(() => extendSheet.value.order ? shiftDayText(extendSheet.value.order.departure, 1) : '')

function openExtend(order) {
  extendSheet.value = { visible: true, order, newDeparture: '' }
}

async function confirmExtend() {
  const order = extendSheet.value.order
  const newDeparture = extendSheet.value.newDeparture
  if (!order || extending.value) return
  if (!isValidDayText(newDeparture) || newDeparture <= order.departure) {
    setFeedback(FEEDBACK_TONE.WARNING, '新离店日期必须晚于当前离店日期')
    return
  }
  extending.value = true
  clearFeedback()
  try {
    const r = await props.api('/owner/orders/' + order.id + '/extend', {
      method: 'POST',
      headers: { 'Idempotency-Key': newKey() },
      data: { version: order.version, newDeparture, note: '主人申请续住' }
    })
    if (r.statusCode !== 200) { setFeedback(FEEDBACK_TONE.ERROR, messageForCode(r.data && r.data.code, '续住失败，请刷新后重试')); return }
    const due = r.data && r.data.outstandingCents
    setFeedback(FEEDBACK_TONE.SUCCESS, due > 0 ? ('续住成功，待补款 ' + money(due)) : '续住成功')
    await refreshOrdersAndBill(order)
  } catch { setFeedback(FEEDBACK_TONE.ERROR, '续住失败，请检查网络后重试') }
  finally { extending.value = false }
}

async function submitReview(order) {
  if (!order || reviewing.value) return
  reviewing.value = true
  clearFeedback()
  try {
    const r = await props.api('/owner/orders/' + order.id + '/review', {
      method: 'POST',
      data: { rating: Number(reviewForm.value.rating), comment: reviewForm.value.comment }
    })
    if (r.statusCode !== 201 && r.statusCode !== 200) { setFeedback(FEEDBACK_TONE.ERROR, messageForCode(r.data && r.data.code, '评价提交失败')); return }
    setFeedback(FEEDBACK_TONE.SUCCESS, '评价已提交')
    reviewForm.value = { rating: 5, comment: '' }
    await refreshOrdersAndBill(order)
  } catch { setFeedback(FEEDBACK_TONE.ERROR, '评价提交失败，请稍后重试') }
  finally { reviewing.value = false }
}

/* 取消：多行原因弹层 + 退款预览；保留乐观锁版本与幂等键 */
const reasonSheet = ref({ visible: false, order: null, preview: '' })

async function openCancel(order) {
  if (busy.value) return
  let pending = pendingCancel.get(order.id)
  if (!pending || pending.version !== order.version) {
    let previewText = ''
    try {
      const p = await props.api('/owner/orders/' + order.id + '/refund-preview')
      if (p.statusCode === 200 && p.data) {
        previewText = `已付 ${money(p.data.paidCents)}，预计退款 ${money(p.data.refundCents)}（${p.data.description}），保留 ${money(p.data.retainedCents)}`
      }
    } catch { /* 预览失败不阻断取消流程 */ }
    pending = null
    reasonSheet.value = { visible: true, order, preview: previewText }
  }
}

async function submitCancel(reason) {
  const order = reasonSheet.value.order
  if (!order) return
  const trimmed = (reason || '').trim()
  if (!trimmed) { setFeedback(FEEDBACK_TONE.WARNING, '请填写取消原因'); return }
  let pending = pendingCancel.get(order.id)
  if (!pending || pending.version !== order.version) {
    pending = { key: newKey(), reason: trimmed, version: order.version }
    pendingCancel.set(order.id, pending)
  }
  busy.value = true
  try {
    const r = await props.api('/owner/orders/' + order.id + '/cancel', {
      method: 'POST',
      headers: { 'Idempotency-Key': pending.key },
      data: { version: pending.version, reason: pending.reason }
    })
    if (r.statusCode !== 200 && r.statusCode !== 204) {
      if (r.statusCode === 409) pendingCancel.delete(order.id)
      throw Error(messageForCode(r.data && r.data.code, '取消失败，请刷新订单后重试'))
    }
    pendingCancel.delete(order.id)
    const refunded = r.data && r.data.refundedCents
    setFeedback(FEEDBACK_TONE.SUCCESS, refunded > 0 ? ('已取消，已退款 ' + money(refunded)) : '已取消')
    emit('orders-changed')
    await loadOrders(false)
  } catch (e) {
    setFeedback(FEEDBACK_TONE.ERROR, e.message + '；网络中断可再次点击重试')
  } finally { busy.value = false }
}

/* ---------------- 快捷日期 ---------------- */

function backHome() { uni.switchTab({ url: '/pages/home/home' }) }
const detailsOpen = ref(false)
function quickRange(kind) {
  if (kind === 'nextWeek') {
    const weekday = new Date(shanghaiDateText(0) + 'T00:00:00Z').getUTCDay()
    const offset = 8 - (weekday || 7)
    return [shanghaiDateText(offset), shanghaiDateText(offset + 1)]
  }
  if (kind === 'tomorrow') return [shanghaiDateText(1), shanghaiDateText(2)]
  if (kind === 'weekend') {
    const todayText = shanghaiDateText(0)
    const weekday = new Date(todayText + 'T00:00:00Z').getUTCDay()
    const offset = (6 - weekday + 7) % 7
    return [shanghaiDateText(offset), shanghaiDateText(offset + 1)]
  }
  return [shanghaiDateText(0), shanghaiDateText(1)]
}

const dateOptions = [{id:'weekend',label:'本周末'}, {id:'nextWeek',label:'下周'}, {id:'today',label:'今天'}]
const quickChoice = ref('')
watch([arrival, departure], () => { quickChoice.value = '' }, { flush: 'sync' })

function setQuickDates(kind) {
  const [start, end] = quickRange(kind)
  arrival.value = start
  departure.value = end
  quickChoice.value = kind
  slots.value = []
  selected.value = ''
  key = ''
  clearFeedback()
}

function isQuick(kind) {
  const [start, end] = quickRange(kind)
  return quickChoice.value === kind && arrival.value === start && departure.value === end
}

/* ---------------- 生命周期与监听 ---------------- */

onMounted(async () => {
  try { await loadPets(false); await loadOrders(false) } catch { setFeedback(FEEDBACK_TONE.ERROR, '服务暂不可用，请重试') }
})

watch(() => store.petsVersion, () => loadPets(false))

watch(() => props.mode, mode => {
  clearFeedback()
  if (mode === 'orders' && !props.focusOrderId) loadOrders(false)
  uni.pageScrollTo({ scrollTop: 0, duration: 0 })
})

watch(() => props.focusOrderId, id => {
  if (!id) return
  focusId.value = id
  orderFilter.value = ''
  orderPage.value = 1
  clearFeedback()
  loadOrders(false)
})

// 触底加载：按当前模式加载更多宠物 / 订单；供包装页 onReachBottom 调用。
function loadMore() {
  if (props.mode === 'orders') loadMoreOrders()
  else loadMorePets()
}

// 下拉刷新：按当前模式静默重拉首屏（预订页重拉宠物档案，订单页重拉订单），保留已有列表
async function refresh() {
  if (props.mode === 'orders') await loadOrders(false, true)
  else await loadPets(false, true)
}
defineExpose({ loadMore, loadMorePets, loadMoreOrders, refresh })
</script>

<template>
  <view class="booking">
    <view class="booking-tabs">
      <button class="go-back" aria-label="返回首页" @click="backHome">←</button>
      <view class="nest-heading"><text>{{ mode === 'reserve' ? '预订寄养' : '我的订单' }}</text></view>
      <button class="mode-switch" :disabled="busy" @click="emit('update:mode', mode === 'reserve' ? 'orders' : 'reserve')">{{ mode === 'reserve' ? '订单' : '预订' }} ›</button>
    </view>

    <view v-if="mode === 'reserve'" data-booking-view="reserve" class="booking-view">
      <button v-if="unpaid" class="due" @click="showUnpaid"><text>✓　已预订，待支付 {{ money(unpaid.outstandingCents) }}</text><text>查看订单 ›</text></button>
      <view class="booking-card">
        <view class="step">选择宠物</view>
        <view v-if="loadingPets" class="app-empty">正在读取宠物档案…</view>
        <button v-else-if="petError" class="app-action" @click="loadPets(false)">宠物加载失败，重试</button>
        <button v-else-if="!pets.length" class="app-action" @click="emit('profile')">暂无宠物，去建档 ›</button>
        <view v-else class="pet-grid">
          <button
            v-for="pet in pets"
            :key="pet.id"
            class="pet-card"
            :class="{ 'pet-card-selected': petId === pet.id }"
            :aria-pressed="petId === pet.id"
            :disabled="busy"
            @click="petId = pet.id"
          >
            <view class="pet-avatar">
              <image v-if="petAvatar(pet)" mode="aspectFill" :src="petAvatar(pet)" />
              <text v-else>{{ pet.name?.slice(0,1) }}</text>
            </view>
            <view class="pet-label">{{ pet.name }} · {{ pet.breed || speciesLabel(pet.species) }}{{ pet.weightKg ? ' · ' + pet.weightKg + 'kg' : '' }}</view>
          </button>
        </view>
        <view v-if="petPages > 1" class="pager">
          <text class="pager-text">第 {{ petPage }} / {{ petPages }} 页 · 共 {{ petTotal }} 只</text>
          <button v-if="hasMorePets" class="app-action pager-more" :disabled="loadingPets" @click="loadMorePets">加载更多</button>
        </view>
      </view>

      <view class="booking-card">
        <view class="step">入住日期 <text v-if="isValidDayText(arrival) && isValidDayText(departure) && nights > 0">· {{ nights }} 晚</text></view>
        <view class="quick-dates">
          <button v-for="option in dateOptions" :key="option.id" class="quick-chip" :disabled="busy" :class="{active:isQuick(option.id)}" @click="setQuickDates(option.id)">{{ option.label }}</button>
          <button class="quick-chip" :class="{active:!quickChoice}" :disabled="busy" @click="arrival = ''; departure = ''">自定义</button>
        </view>
        <PnRangeCalendar v-model:start="arrival" v-model:end="departure" :min="shanghaiDateText(0)" :disabled="busy" />
        <button v-if="!slots.length" class="app-action search-action" :class="{ 'primary-action': !slots.length }" :loading="searching" :disabled="busy || searching || loadingPets || petError" @click="search">
          {{ searching ? '查询中' : '查询可用房位' }}
        </button>
      </view>

      <view v-if="slots.length" class="booking-card slots-card">
        <view class="step">选择房型</view>
        <view class="available-slots">
          <view class="room-strip">
          <button
            v-for="slot in slots"
            :key="slot.slotId"
            :disabled="busy"
            class="app-action slot-choice"
            :class="{ 'slot-selected': selected === slot.slotId }"
            :aria-pressed="selected === slot.slotId"
            @click="selected = slot.slotId; key = ''"
          >
            <image class="room-img" :src="slot.photoUrl || (slot.roomTypeName?.includes('套') ? '/static/nest/suite.jpg' : '/static/nest/room.jpg')" mode="aspectFill" :aria-label="slot.roomName" />
            <view class="slot-copy">
              <view class="room-name">{{ slot.roomName }}</view>
              <view class="room-type">{{ slot.priceCents != null ? money(slot.priceCents) + '/晚' : slot.roomTypeName }}</view>
              <view class="room-code">{{ slot.slotCode }}</view>
            </view>
            <text v-if="selected === slot.slotId" class="picked">已选</text>
          </button>

          </view>
          <view v-if="chosen" class="ticket">
            <button class="bill-toggle" @click="detailsOpen = !detailsOpen">费用明细 <text>{{ detailsOpen ? '收起' : '查看详情' }} ›</text></button>
            <template v-if="detailsOpen">
            <view class="ticket-row">
              <text class="ticket-label">已选房位</text>
              <text class="ticket-value">{{ chosen.roomName }} · {{ chosen.slotCode }}</text>
            </view>
            <view class="ticket-row">
              <text class="ticket-label">宠物</text>
              <text class="ticket-value">{{ petOptions[selectedPetIndex] }}</text>
            </view>
            <view class="ticket-row">
              <text class="ticket-label">入住区间</text>
              <text class="ticket-value">{{ arrival }} 至 {{ departure }} · {{ nights }} 晚</text>
            </view>
            </template>
            <view v-if="quoteLoading" class="quote-line">正在计算费用…</view>
            <view v-else-if="quoteError" class="quote-line quote-error" role="alert">{{ quoteError }}</view>
            <template v-else-if="quote">
              <view class="ticket-row"><text>房费 · {{ nights }} 晚</text><text>{{ money(quote.roomFeeCents ?? (quote.totalCents - (quote.serviceFeeCents || 0))) }}</text></view>
              <view class="ticket-row"><text>服务费</text><text>{{ money(quote.serviceFeeCents) }}</text></view>
              <view class="ticket-row ticket-total">
                <text class="ticket-label">合计</text>
                <text class="quote-total">{{ money(quote.totalCents) }}</text>
              </view>
              <view v-if="detailsOpen"><view v-for="n in quote.nightly" :key="n.night" class="quote-night">{{ n.night }} · {{ money(n.priceCents) }}<text v-if="n.ruleNote">（{{ n.ruleNote }}）</text></view>
              <view v-for="fee in quote.serviceItems || []" :key="fee.code" class="quote-night">服务费项目：{{ fee.name }} {{ money(fee.priceCents) }}</view></view>
            </template>
          </view>

          <button class="app-action primary-action confirm-action" :disabled="!selected || busy || loadingPets || petError || quoteLoading || !!quoteError || !quote" :loading="busy" @click="book">提交预订　➜</button>
        </view>
      </view>
    </view>

    <PnFeedback :tone="feedback.tone" :text="feedback.text" />

    <view v-if="mode === 'orders'" data-booking-view="orders" class="booking-view">
      <view class="orders-heading">
        <view class="app-subheading">订单状态</view>
        <button :disabled="loadingOrders || busy" class="app-action refresh-action" @click="loadOrders(false)">刷新订单</button>
      </view>
      <view class="order-filters">
        <button :disabled="busy" :aria-pressed="orderFilter === ''" :class="{ current: orderFilter === '' }" @click="filterOrders('')">全部</button>
        <button v-for="(label, code) in ORDER_STATUS_MAP" :key="code" :aria-pressed="orderFilter === code" :class="{ current: orderFilter === code }" @click="filterOrders(code)">{{ label }}</button>
      </view>

      <view v-if="loadingOrders" class="app-empty">正在读取订单…</view>
      <button v-else-if="orderError" class="app-action" @click="loadOrders(false)">订单加载失败，重试</button>
      <template v-else>
        <view v-for="order in orders" :key="order.id" class="order">
          <view class="order-heading">
            <image v-if="petAvatar(order)" mode="aspectFill" class="order-photo" :src="petAvatar(order)" />
            <text class="order-pet">{{ order.petName || '宠物编号 ' + order.petId }}<text v-if="speciesLabel(order.species)" class="order-species"> · {{ speciesLabel(order.species) }}</text></text>
            <text class="order-status" :class="`status-${order.status.toLowerCase()}`">{{ ORDER_STATUS_MAP[order.status] || order.status }}</text>
          </view>
          <view class="order-date">{{ order.arrival }} 至 {{ order.departure }}</view>
          <view class="order-number">订单号 {{ order.orderNo }}</view>
          <view class="order-billing">
            费用 {{ order.priced ? money(order.totalCents) : '未计价' }} · {{ PAYMENT_STATUS_MAP[order.paymentStatus] || order.paymentStatus || '未支付' }}<text v-if="order.paidCents"> · 已付 {{ money(order.paidCents) }}</text><text v-if="order.refundedCents"> · 退款 {{ money(order.refundedCents) }}</text><text v-if="order.outstandingCents"> · 待付 {{ money(order.outstandingCents) }}</text>
          </view>
          <button class="app-action" :aria-expanded="expanded === order.id" @click="toggleDetail(order)">{{ expanded === order.id ? '收起详情' : '订单详情' }}</button>

          <view v-if="expanded === order.id" class="ticket">
            <view class="quote-night">宠物编号 {{ order.petId }}</view>
            <view class="quote-night">房位 {{ order.slotCode }}</view>
            <view v-if="billError" role="alert" class="quote-line quote-error">{{ billError }}</view>
            <view v-else-if="!bill" class="quote-line">正在加载账单…</view>
            <template v-else>
              <view class="ticket-perf" aria-hidden="true"></view>
              <view class="quote-night">寄养费 {{ money(bill.roomFeeCents) }} + 服务费 {{ money(bill.serviceFeeCents) }} = 合计 {{ money(bill.totalCents) }}</view>
              <view v-for="n in bill.nightly" :key="n.night" class="quote-night">{{ n.night }} · {{ money(n.priceCents) }}<text v-if="n.ruleNote">（{{ n.ruleNote }}）</text></view>
              <view v-for="fee in bill.serviceItems || []" :key="fee.code" class="quote-night">服务费项目：{{ fee.name }} {{ money(fee.priceCents) }}</view>
              <view v-for="t in bill.transactions" :key="t.id" class="quote-night">{{ t.type === 'PAYMENT' ? '支付' : '退款' }} {{ money(t.amountCents) }} · {{ t.reason || '' }}</view>
              <view v-for="c in bill.changes" :key="c.newDeparture" class="quote-night">续住 {{ c.oldDeparture }} → {{ c.newDeparture }}，补款 {{ money(c.amountDeltaCents) }}</view>
              <view v-if="bill.review" class="quote-night">我的评价：{{ bill.review.rating }} 星 {{ bill.review.comment || '' }}</view>
              <view v-if="bill.refundPreview" class="quote-night">取消退款预估：{{ money(bill.refundPreview.refundCents) }}（{{ bill.refundPreview.description }}）</view>

              <button v-if="order.outstandingCents > 0 && order.status !== 'CANCELLED'" class="app-action primary-action" :disabled="paying" :loading="paying" @click="pay(order)">模拟支付 {{ money(order.outstandingCents) }}</button>
              <button v-if="order.status === 'RESERVED' || order.status === 'CHECKED_IN'" class="app-action" :disabled="extending" :loading="extending" @click="openExtend(order)">申请续住</button>

              <template v-if="order.status === 'CHECKED_OUT' && !bill.review">
                <view class="field-label">订单评价</view>
                <picker aria-label="订单评分" class="app-field" mode="selector" :range="ratingOptions" :value="Number(reviewForm.rating) - 1" @change="reviewForm.rating = String(Number($event.detail.value) + 1)">
                  <view>{{ reviewForm.rating }} 星</view>
                </picker>
                <input v-model="reviewForm.comment" class="app-field" maxlength="1000" placeholder="可填写照护评价" aria-label="订单评价内容" />
                <button class="app-action" :disabled="reviewing" :loading="reviewing" @click="submitReview(order)">提交评价</button>
              </template>
            </template>
          </view>

          <button v-if="order.status === 'RESERVED'" class="app-action order-cancel" :disabled="busy" @click="openCancel(order)">取消预订</button>
        </view>

        <view v-if="!orders.length" class="app-empty">暂无订单</view>
        <view v-if="!orders.length" class="empty-hint">切换上方状态筛选，或开始一份新的寄养预约</view>
        <button v-if="!orders.length" class="app-action primary-action empty-cta" @click="emit('update:mode', 'reserve')">开始新的预约</button>

        <view v-if="orders.length" class="pager">
          <text class="pager-text">第 {{ orderPage }} / {{ orderPages }} 页 · 共 {{ orderTotal }} 条</text>
          <button v-if="hasMoreOrders" class="app-action pager-more" :disabled="loadingOrders" @click="loadMoreOrders">加载更多</button>
        </view>
      </template>
    </view>

    <!-- 续住日期选择弹层 -->
    <view v-if="extendSheet.visible" class="sheet-mask" @tap="extendSheet.visible = false">
      <view class="sheet-body" @tap.stop>
        <view class="sheet-title">申请续住</view>
        <view class="sheet-row">当前离店：{{ extendSheet.order?.departure }}</view>
        <PnDatePicker :value="extendSheet.newDeparture" :min="extendMin" label="新离店日期" placeholder="请选择晚于当前离店的日期" :disabled="extending" @update:value="extendSheet.newDeparture = $event" />
        <view class="sheet-actions">
          <button class="app-action" :disabled="extending" @click="extendSheet.visible = false">取消</button>
          <button class="app-action primary-action" :disabled="extending" :loading="extending" @click="confirmExtend">确认续住</button>
        </view>
      </view>
    </view>

    <!-- 取消原因弹层 -->
    <PnReasonSheet
      v-model:visible="reasonSheet.visible"
      title="取消预订原因"
      placeholder="请说明取消原因"
      @confirm="submitCancel"
    />
  </view>
</template>

<style scoped>
.booking {
  display: flex;
  flex-direction: column;
  gap: 12rpx;
  color: var(--pn-ink-900);
  font-size: 15px;
  line-height: 1.5;
}
.booking button::after { border: 0; }

.booking-tabs { display:flex; justify-content:space-between; align-items:center; }
.booking-tabs button,.bill-toggle { background:none; padding:0; margin:0; min-width:48px; font-size:14px; color:var(--pn-brand-700); line-height:40px; }
.booking-tabs .go-back { font-size:23px; text-align:left; }
.booking-view,.booking-card { display:flex; flex-direction:column; gap:8rpx; min-width:0; }
.booking-card { padding:12rpx 18rpx; border-radius:16px; border:1px solid #fff; }
.step,.bill-toggle { color:#512c1c; font-size:16px; font-weight:700; line-height:21px; }
.pet-grid,.room-strip,.quick-dates { display:flex; gap:12rpx; overflow-x:auto; padding:2px; }
.pet-card { margin:0; flex:0 0 auto; min-width:27%; max-width:60%; line-height:1.45; font-size:12px; padding:6px 10px; background:#fffbf6; border-radius:12px; border:1px solid #e8d9cd; }
.pet-label { margin-top:3px; overflow-wrap:anywhere; }
.pet-avatar { display:block; margin:auto; }
.pet-avatar image { width:100%; height:100%; border-radius:50%; }
.quick-chip { background:transparent; padding:0 12px; line-height:28px; font-size:12px; margin:0; border-radius:25px; border:1px solid #e3d2c3; color:#614336; }
.quick-chip.active { color:white; background:#9b4420; border-color:#9b4420; }
.search-action,.confirm-action { width:100%; margin:0; font-size:15px; }

.slots-card { background: var(--pn-surface); }
.available-slots { display: flex; flex-direction: column; gap: 10rpx; }
.room-strip .slot-choice { position:relative; display:flex; align-items:center; margin:0; flex:0 0 54%; padding:6px; gap:8px; border:1px solid #dfcebd; background:#fffaf6; color:#4d3122; border-radius:12px; text-align:left; }
.room-strip .slot-selected { box-shadow:0 0 0 1px #edac30; }
.picked { position:absolute; right:0; top:0; padding:1px 5px; border-bottom-left-radius:9px; background:#ffd172; color:#763713; font-size:10px; }
.room-img { width:34%; height:122rpx; border-radius:9px; }
.bill-toggle { display:flex; justify-content:space-between; width:100%; }
.bill-toggle text { font-size:12px; color:#926145; font-weight:400; }
.slot-copy { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.room-name { color: var(--pn-ink-900); font-size: 15px; font-weight: 600; line-height: 22px; }
.room-type { color: var(--pn-ink-600); font-weight: 400; font-size: 13px; line-height: 19px; }
.room-code {
  display: inline-block;
  margin-top: 6rpx;
  padding: 6rpx 14rpx;
  background: var(--pn-brand-50);
  color: var(--pn-brand-700);
  border-radius: 10px;
  font-size: 14px;
  font-family: var(--pn-font-mono);
}
.ticket {
  display: flex;
  flex-direction: column;
  gap: 10rpx;
  padding: 20rpx;
  border: 1px solid var(--pn-line-soft);
  border-radius: 16px;
  background: var(--pn-surface-soft);
}
.ticket-row { display: flex; align-items: baseline; justify-content: space-between; gap: 16rpx; }
.ticket-label { flex: none; color: var(--pn-ink-600); font-size: 14px; }
.ticket-value { min-width: 0; color: var(--pn-ink-900); font-size: 14px; overflow-wrap: anywhere; }
.ticket-total .ticket-label { color: var(--pn-ink-900); font-weight: 700; }
.ticket-perf { border-top: 1px dashed var(--pn-line-soft); margin: 6rpx 0; }
.quote-box { display: flex; flex-direction: column; gap: 6rpx; }
.quote-total { color: var(--pn-brand-700); font-weight: 700; }
.quote-line, .order-billing { color: var(--pn-ink-600); font-size: 14px; }
.quote-night { color: var(--pn-ink-500); font-size: 13px; line-height: 20px; }
.quote-error { color: var(--pn-danger, #b42318); font-weight: 600; }
.order-billing { margin: 6rpx 0; }

/* 订单视图 */
.orders-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12rpx;
  margin: 0;
}
.orders-heading .app-subheading {
  margin: 0;
  color: var(--pn-ink-900);
  font-size: 16px;
  font-weight: 650;
  line-height: 23px;
}
.refresh-action { flex: none; width: auto; min-height: 48px; margin: 0; padding: 0 28rpx; font-size: 14px; }
.order-filters { display: flex; flex-wrap: wrap; gap: 10rpx; }
.order-filters button {
  flex: 1 1 auto;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 48px;
  margin: 0;
  padding: 0 22rpx;
  border: 1px solid var(--pn-line-soft);
  border-radius: 999rpx;
  background: var(--pn-surface);
  color: var(--pn-ink-600);
  font-size: 14px;
  font-weight: 600;
  line-height: 1.3;
}
.order-filters button.current {
  border-color: var(--pn-brand-600);
  background: var(--pn-brand-50);
  color: var(--pn-brand-700);
  font-weight: 700;
  box-shadow: inset 0 -3px var(--pn-brand-600);
}

.order {
  display: flex;
  flex-direction: column;
  gap: 10rpx;
  margin: 0;
  padding: 22rpx;
  border: 1px solid var(--pn-line-soft);
  border-radius: 16px;
  background: var(--pn-surface);
  box-shadow: 0 4rpx 18rpx rgba(21, 26, 45, 0.05);
  color: var(--pn-ink-900);
  font-size: 15px;
  line-height: 1.45;
}
.order-photo { width:34px; height:34px; flex:none; border-radius:50%; }
.order-heading { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12rpx; }
.order-pet {
  flex: 1 1 auto;
  min-width: 0;
  color: var(--pn-ink-900);
  font-size: 16px;
  font-weight: 650;
  line-height: 23px;
  overflow-wrap: anywhere;
}
/* 物种附加片段：缺省/未知码不渲染，保持原主文案不变 */
.order-species {
  color: var(--pn-ink-600);
  font-size: 13px;
  font-weight: 500;
  line-height: 19px;
}
.order-status {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 8rpx;
  padding: 4rpx 18rpx;
  border: 1px solid transparent;
  border-radius: 999rpx;
  background: var(--pn-surface-soft);
  color: var(--pn-ink-600);
  font-size: 14px;
  font-weight: 650;
  line-height: 21px;
  white-space: nowrap;
}
.order-status::before { content: ''; width: 10rpx; height: 10rpx; border-radius: 50%; background: currentColor; }
/* 待入住：虚线边框 */
.status-reserved { background: var(--pn-brand-50); color: var(--pn-brand-600); border-color: var(--pn-brand-500); border-style: dashed; }
/* 寄养中：深底反白 */
.status-checked_in { background: var(--pn-brand-600); color: var(--pn-ink-invert); border-color: var(--pn-brand-600); }
/* 已离店：灰底 */
.status-checked_out { background: var(--pn-surface-muted); color: var(--pn-ink-600); border-color: var(--pn-line-soft); }
/* 已取消：灰底 */
.status-cancelled { background: var(--pn-surface-muted); color: var(--pn-ink-500); border-color: var(--pn-line-soft); }
.order-date { color: var(--pn-ink-600); font-size: 15px; line-height: 22px; overflow-wrap: anywhere; }
.order-number {
  color: var(--pn-ink-500);
  font-size: 14px;
  line-height: 21px;
  letter-spacing: 0.01em;
  overflow-wrap: anywhere;
}
.order-cancel {
  align-self: flex-end;
  width: auto;
  min-width: 200rpx;
  min-height: 48px;
  margin: 6rpx 0 0;
  padding: 0 32rpx;
  border: 1px solid var(--pn-danger);
  border-radius: 11px;
  background: var(--pn-surface);
  color: var(--pn-danger);
  font-size: 14px;
  font-weight: 650;
}
.order-cancel:active { background: var(--pn-danger-bg); }
.order-cancel[disabled] {
  border-color: var(--pn-line-control);
  background: var(--pn-surface-muted);
  color: var(--pn-ink-600);
  box-shadow: none;
}

.empty-hint { color: var(--pn-ink-500); font-size: 14px; line-height: 21px; text-align: center; }
.empty-cta { width: 100%; margin: 0; font-size: 15px; }

/* 分页：页码 / 总数 + 加载更多 */
.pager { display: flex; align-items: center; justify-content: space-between; gap: 16rpx; flex-wrap: wrap; }
.pager-text { color: var(--pn-ink-600); font-size: 13px; line-height: 20px; }
.pager-more { flex: none; width: auto; min-height: 44px; padding: 0 28rpx; font-size: 14px; }

/* 弹层 */
.sheet-mask {
  position: fixed;
  inset: 0;
  z-index: 40;
  display: flex;
  align-items: flex-end;
  background: rgba(21, 26, 45, 0.42);
}
.sheet-body {
  width: 100%;
  padding: 28rpx 28rpx calc(28rpx + env(safe-area-inset-bottom));
  border-radius: 24rpx 24rpx 0 0;
  background: var(--pn-surface);
  box-shadow: var(--pn-shadow-pop);
}
.sheet-title { color: var(--pn-ink-900); font-size: 17px; font-weight: 700; line-height: 24px; margin-bottom: 18rpx; }
.sheet-row { margin-bottom: 14rpx; color: var(--pn-ink-600); font-size: 14px; line-height: 21px; }
.sheet-actions { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16rpx; margin-top: 20rpx; }
.sheet-actions .app-action { width: 100%; }

@media (max-width: 315px) { .quick-label { display: none; } .order-filters button { min-width: 29%; } }
.booking .booking-card { background: #fffcf8; box-shadow: var(--pn-shadow-card); }
.booking .pet-card { text-align:center; }
.booking .pet-avatar { width: 80rpx; height: 80rpx; border-radius: 50%; }
.booking .pet-card-selected { position: relative; background: #f9dfca; border-color: var(--pn-brand-600); }
.pet-card-selected .pet-avatar { position: relative; }
.pet-card-selected .pet-avatar::after {
  content: '✓'; position: absolute; bottom: -3px; right: -4px; width: 18px; line-height: 18px;
  border-radius: 50%; background: var(--pn-success); color: white; font-size: 12px; text-align: center;
}
.booking .slot-selected { border-color: var(--pn-accent); background: #fff5df; }
.booking .ticket { background: #fff9f2; border: 1px dashed var(--pn-line-soft); }
.booking .confirm-action { border-radius: 48rpx; font-weight: 700; }
.room-strip .room-code { font-size:11px; margin:0; padding:1px 5px; }
.room-strip .room-name { font-size:13px; line-height:18px; }
.booking .ticket { padding:7px 12px; gap:2px; }
.booking .due { display:flex; justify-content:space-between; align-items:center; padding:5px 14px; margin:0; background:#e4eedf; color:#265335; font-size:13px; line-height:24px; border-radius:14px; font-weight:600; }
.due text:last-child { padding:0 10px; border-radius:20px; background:#ffffffe0; font-size:12px; }
.pet-card-selected .pet-avatar::after { z-index:1; }
.booking .ticket-row { font-size:13px; line-height:18px; }
.booking .confirm-action:not([disabled]) { background:linear-gradient(100deg,#b2572c,#873619); }
</style>
