<script setup>
import { petAvatar } from '../../services/pet-avatar.js'
import { computed, ref, watch } from 'vue'
import { onShow, onHide, onPullDownRefresh, onUnload } from '@dcloudio/uni-app'
import { session } from '../../services/session.js'
import { store, setRecentOrder, setUnread } from '../../services/store.js'
import { ensureOwner } from '../../services/guard.js'
import { goTabBooking, goTabCare, goPage } from '../../services/nav.js'
import { NOTIFICATION_KIND_MAP, ORDER_STATUS_MAP, speciesLabel } from '../../services/constants.js'
import { formatClock } from '../../services/time.js'

const pets = ref([])
const orders = ref([])
const messages = ref([])
const petState = ref('loading')
const orderState = ref('loading')
const messageState = ref('loading')
const selection = ref('')
const visible = ref(false)
let requestId = 0

const badge = computed(() => store.unread > 99 ? '99+' : String(store.unread))
const activeOrders = computed(() => orders.value.filter(o => o.status === 'CHECKED_IN')
  .concat(orders.value.filter(o => o.status === 'RESERVED')))
// 订单可能属于档案列表下一页的宠物，不能因未加载档案而漏掉在住订单。
const profiles = computed(() => {
  const byId = new Map(pets.value.map(pet => [String(pet.id), pet]))
  for (const order of activeOrders.value) {
    const id = String(order.petId)
    if (!byId.has(id)) byId.set(id, { id, name: order.petName, species: order.species, avatarUrl: order.avatarUrl })
  }
  return Array.from(byId, ([id, pet]) => ({
    id, name: pet.name || '宠物 ' + id,
    avatar: petAvatar(pet),
    initial: Array.from(pet.name || '宠')[0],
    info: [pet.breed || speciesLabel(pet.species), pet.weightKg ? pet.weightKg + ' kg' : ''].filter(Boolean).join(' · ')
  }))
})
const currentPet = computed(() => profiles.value.find(pet => pet.id === selection.value)
  || profiles.value.find(pet => pet.id === String(activeOrders.value[0]?.petId)) || profiles.value[0])
const stay = computed(() => activeOrders.value.find(order => String(order.petId) === currentPet.value?.id))
const inHouse = computed(() => stay.value?.status === 'CHECKED_IN')
const shortcuts = [
  { id: 'reserve', title: '预约寄养' }, { id: 'care', title: '每日照护' },
  { id: 'orders', title: '我的订单' }, { id: 'chat', title: '寄养客服' }
]
function openService(id) {
  if (id === 'care') goTabCare(inHouse.value ? String(stay.value.id) : '')
  else if (id === 'chat') goPage('/pages/chat/chat')
  else goTabBooking(id)
}
function showMessages() { goPage('/pages/notifications/notifications') }
function showPets() { goPage('/pages/pets/pets') }
function openStay() {
  if (!stay.value) return
  if (inHouse.value) goTabCare(String(stay.value.id))
  else goTabBooking('orders', String(stay.value.id))
}
function syncBadge() {
  if (store.unread > 0) uni.setTabBarBadge({ index: 0, text: badge.value })
  else uni.removeTabBarBadge({ index: 0 })
}
watch(() => store.unread, () => { if (visible.value) syncBadge() })

async function refreshHome() {
  if (!visible.value || !ensureOwner()) return
  const seq = ++requestId
  const owner = store.owner
  const valid = () => visible.value && seq === requestId && owner === store.owner
  async function load(path, state, list, afterLoad) {
    if (state.value === 'error') state.value = 'loading'
    try {
      const { statusCode, data } = await session.authenticatedRequest(path)
      if (!valid()) return
      if (statusCode !== 200 || !Array.isArray(data?.items)) throw Error()
      list.value = data.items
      state.value = 'ready'
      afterLoad?.(data)
    } catch {
      if (!valid()) return
      state.value = 'error'
      list.value = []
    }
  }
  await Promise.all([
    load('/owner/pets?page=1&size=20', petState, pets),
    load('/owner/orders?size=20&page=1', orderState, orders, () => setRecentOrder(activeOrders.value[0])),
    load('/owner/notifications?page=1&size=2', messageState, messages, data => setUnread(Number(data.unread)))
  ])
  if (valid() && orderState.value === 'error') setRecentOrder(null)
}

// 冷启动时 onShow 可能先于身份恢复结束，等守卫就绪再发起一次请求。
watch(() => store.authReady, ready => { if (ready && visible.value) refreshHome() })
watch(() => store.owner, () => {
  requestId++
  selection.value = ''
  pets.value = []
  orders.value = []
  messages.value = []
  petState.value = orderState.value = messageState.value = 'loading'
}, { flush: 'sync' })
onShow(() => {
  visible.value = true
  syncBadge()
  if (store.authReady) refreshHome()
})
function deactivate() { visible.value = false; requestId++ }
onHide(deactivate)
onUnload(deactivate)
onPullDownRefresh(async () => {
  try { await refreshHome() } finally { uni.stopPullDownRefresh() }
})
</script>

<template>
  <view class="home-page">
    <view class="line greeting">
      <view class="greeting-copy">
        <view class="brand">PETNEST · 宠栖智联</view>
        <view class="owner-name ellipsis">你好，{{ store.owner?.displayName || '宠物主人' }}</view>
      </view>
      <button class="inbox" aria-label="消息通知" @click="showMessages">
        <view class="bell"></view><text v-if="store.unread" class="badge">{{ badge }}</text>
      </button>
    </view>

    <view class="hero">
      <image class="hero-photo" src="/static/boarding-dog.jpg" mode="aspectFill" aria-hidden="true" />
      <view class="hero-copy">
        <view class="hero-title">给毛孩子<view>安排一次小住</view></view>
        <button class="primary" @click="goTabBooking('reserve')">预约寄养 <text class="arrow">›</text></button>
      </view>
    </view>

    <view class="line heading">
      <text>我的宠物</text>
      <button class="link" @click="showPets">宠物档案 <text class="arrow">›</text></button>
    </view>
    <view class="panel pet-panel">
      <button v-if="petState === 'error'" class="retry" @click="refreshHome">档案加载失败，点击重试</button>
      <scroll-view v-if="profiles.length" class="pet-list" scroll-x :show-scrollbar="false">
        <view class="pet-strip">
          <button v-for="pet in profiles" :key="pet.id" class="pet-choice" :class="{ selected: currentPet.id === pet.id }"
            :aria-label="'查看' + pet.name + '的寄养安排'" @click="selection = pet.id">
            <image v-if="pet.avatar" class="portrait" :src="pet.avatar" mode="aspectFill" />
            <view v-else class="portrait">{{ pet.initial }}</view>
            <view class="pet-copy">
              <view class="pet-name ellipsis">{{ pet.name }}</view>
              <view v-if="pet.info" class="pet-meta ellipsis">{{ pet.info }}</view>
            </view>
          </button>
          <button class="add-pet" aria-label="添加宠物" @click="showPets">＋</button>
        </view>
      </scroll-view>
      <view v-if="orderState === 'loading' || (!profiles.length && petState === 'loading')" class="empty">正在读取寄养安排…</view>
      <button v-else-if="orderState === 'error'" class="retry" @click="refreshHome">订单加载失败，点击重试</button>
      <view v-else-if="stay" class="stay">
        <view class="line stay-head">
          <text class="stay-title ellipsis">{{ currentPet.name }} · {{ stay.slotCode || '房位待确认' }}</text>
          <text class="status" :class="{ live: inHouse }">{{ ORDER_STATUS_MAP[stay.status] }}</text>
        </view>
        <view class="progress">
          <view class="step reached"><view class="dot"></view>已预约</view>
          <view class="rail" :class="{ filled: inHouse }"></view>
          <view class="step" :class="{ reached: inHouse }"><view class="dot"></view>{{ inHouse ? '已入住' : '待入住' }}</view>
          <view class="rail"></view>
          <view class="step"><view class="dot"></view>待接回</view>
        </view>
        <view class="dates">{{ stay.arrival }} 入住　·　{{ stay.departure }} 接回</view>
        <view class="line stay-footer">
          <text class="order-no ellipsis">{{ stay.orderNo }}</text>
          <button class="link strong" @click="openStay">{{ inHouse ? '查看照护日报' : '查看订单' }} <text class="arrow">›</text></button>
        </view>
      </view>
      <view v-else-if="currentPet" class="empty">最近 20 笔订单中没有它的在住或待入住安排。<button class="link" @click="goTabBooking('orders')">查看全部订单 ›</button></view>
      <view v-else-if="petState === 'ready'" class="empty">还没有宠物档案，先记录它的习惯和饮食禁忌吧。<button class="link" @click="showPets">添加宠物 ›</button></view>
    </view>

    <view class="heading">常用服务</view>
    <view class="panel services">
      <button v-for="item in shortcuts" :key="item.id" class="service" @click="openService(item.id)">
        <view class="tile" :class="item.id"><view class="glyph"></view></view>
        <text>{{ item.title }}</text>
      </button>
    </view>

    <view class="line heading">
      <text>最新消息</text>
      <button class="link" @click="showMessages">全部消息 <text class="arrow">›</text></button>
    </view>
    <view class="panel notices">
      <button v-if="messageState === 'error'" class="retry" @click="refreshHome">消息加载失败，点击重试</button>
      <view v-else-if="!messages.length" class="empty">{{ messageState === 'loading' ? '正在读取消息…' : '暂无新消息' }}</view>
      <button v-for="item in messages" :key="item.id" class="notice" @click="showMessages">
        <view class="line">
          <text class="kind" :class="{ unread: !item.read }">{{ NOTIFICATION_KIND_MAP[item.kind] || '门店通知' }}</text>
          <text class="time">{{ formatClock(item.createdAt) }}</text>
        </view>
        <view class="ellipsis">{{ item.title || item.body }}</view>
      </button>
    </view>
  </view>
</template>

<style scoped>
.home-page {
  --clay: #b8653a;
  --chestnut: #984825;
  --cocoa: #4a3023;
  --latte: #f5ebe3;
  --muted: #786150;
  --rule: #efe2d7;
  max-width: 620px;
  margin: 0 auto;
  padding: 15px 4% calc(36px + env(safe-area-inset-bottom));
  color: var(--cocoa);
}
.home-page button { margin: 0; padding: 0; background: transparent; border: 0; border-radius: 0; font-size: inherit; line-height: 1.5; color: inherit; overflow: visible; }
.home-page button::after { border: 0; }
.home-page button:active { opacity: .72; }
.line { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.ellipsis { overflow: hidden; white-space: nowrap; text-overflow: ellipsis; min-width: 0; }
.greeting { margin-bottom: 15px; }
.greeting-copy { min-width: 0; }
.brand { color: var(--chestnut); font-weight: 700; font-size: 11px; letter-spacing: 1.6px; }
.owner-name { font-weight: 750; font-size: 23px; line-height: 1.4; margin-top: 2px; }
.home-page .inbox { position: relative; width: 44px; height: 44px; flex: none; border-radius: 50%; background: white; color: var(--chestnut); box-shadow: var(--pn-shadow-card); display: flex; align-items: center; justify-content: center; }
.bell { position: relative; width: 17px; height: 17px; border: 2px solid; border-radius: 12px 12px 3px 3px; }
.bell::before, .bell::after { position: absolute; content: ''; width: 4px; height: 3px; border-radius: 3px; background: currentColor; left: 50%; transform: translateX(-50%); top: -4px; }
.bell::after { top: auto; bottom: -6px; width: 6px; }
.badge { position: absolute; top: -2px; right: -3px; min-width: 18px; padding: 0 5px; border-radius: 14px; color: white; background: var(--pn-danger-fill); font: 700 11px/18px var(--pn-font-text); }
.hero { position: relative; overflow: hidden; border-radius: 22px; background: var(--latte); }
.hero-photo { position: absolute; width: 100%; height: 100%; top: 0; left: 0; }
.hero-copy { position: relative; padding: 21px 5%; background: linear-gradient(90deg,#fae7d3 0%,rgba(250,231,211,.85) 30%,transparent 62%); }
.hero-title { font-size: 23px; font-weight: 800; line-height: 1.33; letter-spacing: .3px; }
.home-page .primary { display: inline-flex; width: 116px; align-items: center; justify-content: center; margin-top: 14px; padding: 0 12px; min-height: 40px; background: var(--chestnut); color: white; font-size: 14px; font-weight: 650; border-radius: 23px; box-shadow: 0 4px 10px rgba(117,57,22,.16); }
.arrow { display: inline-block; font-size: 19px; line-height: 1; vertical-align: -1px; margin-left: 3px; }
.heading { margin: 13px 2px 6px; font-weight: 750; font-size: 18px; line-height: 38px; }
.home-page .link { color: var(--chestnut); font-size: 13px; font-weight: 550; min-height: 40px; flex: none; }
.panel { padding: 14px 16px; border: 1px solid var(--rule); background: white; box-shadow: var(--pn-shadow-card); border-radius: 20px; }
.pet-list { width: 100%; white-space: nowrap; }
.pet-strip { display: inline-flex; align-items: center; gap: 9px; vertical-align: top; }
.home-page .pet-choice { display: flex; gap: 9px; align-items: center; text-align: left; padding: 7px 12px 7px 7px; background: var(--pn-surface-soft); border: 1px solid var(--rule); border-radius: 16px; min-height: 56px; }
.home-page .pet-choice.selected { border-color: var(--clay); background: var(--latte); }
.portrait, .home-page .add-pet { display: flex; align-items: center; justify-content: center; width: 38px; height: 38px; border-radius: 50%; background: #f1ded0; color: var(--chestnut); font-size: 17px; font-weight: 700; }
.selected .portrait { background: var(--chestnut); color: white; }
.home-page .add-pet { width: 44px; height: 44px; border: 1px dashed #c49c82; background: transparent; font-size: 21px; }
.pet-copy { max-width: 134px; }
.pet-name { font-weight: 700; font-size: 15px; }
.pet-meta, .time, .order-no { color: var(--muted); font-size: 12px; }
.stay { margin-top: 15px; }
.stay-title { font-weight: 700; font-size: 16px; }
.status { flex: none; font-size: 12px; font-weight: 650; color: var(--pn-warning); background: var(--pn-warning-bg); padding: 3px 10px; border-radius: 14px; }
.status.live { background: var(--pn-success-bg); color: var(--pn-success-deep); }
.progress, .step { display: flex; align-items: center; gap: 6px; }
.progress { margin: 16px 0 8px; font-size: 13px; color: var(--muted); }
.dot { width: 10px; height: 10px; border-radius: 50%; border: 2px solid #d4c1b2; }
.reached { font-weight: 650; color: var(--chestnut); }
.reached .dot { background: var(--clay); border-color: var(--clay); box-shadow: 0 0 0 3px var(--latte); }
.rail { height: 2px; background: var(--rule); flex: 1; }
.rail.filled { background: var(--clay); }
.dates, .empty { color: var(--muted); font-size: 13px; line-height: 1.7; }
.stay-footer { margin: 12px 0 -8px; border-top: 1px dashed #e6d3c2; padding-top: 3px; }
.home-page .strong { font-weight: 700; font-size: 14px; }
.empty { text-align: center; padding: 12px 0; }
.home-page .retry { width: 100%; min-height: 44px; color: var(--pn-danger-deep); font-size: 14px; }
.services { display: flex; padding: 15px 6px 13px; }
.home-page .service { flex: 1; font-size: 13px; font-weight: 600; }
.tile { width: 44px; height: 44px; border-radius: 15px; margin: 0 auto 7px; display: flex; align-items: center; justify-content: center; }
.reserve { background: #fbe6d7; color: #aa5026; }
.care { background: #e3f1e8; color: #387858; }
.orders { background: #fff0cf; color: #965e17; }
.chat { background: #f4e4dc; color: #864426; }
.glyph { width: 21px; height: 20px; border: 2px solid; border-radius: 5px; position: relative; }
.glyph::before,.glyph::after { content: ''; position: absolute; background: currentColor; border-radius: 3px; }
.reserve .glyph::before { top: 4px; left: 0; width: 100%; height: 2px; }
.reserve .glyph::after { top: -4px; left: 3px; width: 2px; height: 6px; box-shadow: 9px 0 currentColor; }
.care .glyph { border-radius: 50%; width: 22px; height: 22px; }
.care .glyph::before,.care .glyph::after { width: 10px; height: 2px; left: 4px; top: 8px; }
.care .glyph::after { transform: rotate(90deg); }
.orders .glyph { width: 18px; height: 22px; border-radius: 4px; }
.orders .glyph::before { top: 5px; left: 3px; width: 8px; height: 2px; box-shadow: 0 5px currentColor; }
.chat .glyph { border-radius: 8px 8px 8px 1px; height: 18px; }
.chat .glyph::before { width: 3px; height: 3px; top: 6px; left: 2px; box-shadow: 5px 0 currentColor,10px 0 currentColor; }
.notices { padding-block: 2px; }
.home-page .notice { width: 100%; text-align: left; font-size: 14px; padding: 12px 0; }
.home-page .notice + .notice { border-top: 1px solid var(--rule); }
.kind { color: var(--chestnut); font-size: 12px; font-weight: 650; margin-bottom: 4px; }
.unread::before { content: ''; display: inline-block; width: 7px; height: 7px; border-radius: 50%; background: var(--pn-danger-fill); margin-right: 6px; }
@media (max-width: 355px) {
  .hero-title { font-size: 19px; }
  .hero-copy { padding-block: 16px; }
  .dates, .home-page .service { font-size: 12px; }
  .pet-panel { padding-inline: 12px; }
}
@media (min-width: 575px) {
  .home-page { padding-inline: 22px; }
  .hero-copy { padding-block: 38px; }
  .hero-title { font-size: 28px; }
}
</style>
