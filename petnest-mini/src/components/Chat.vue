<script setup>
import { computed, reactive, ref, onMounted, watch, nextTick } from 'vue'
import { store } from '../services/store.js'
import { messageForCode, CHAT_SOURCE_MAP, ORDER_STATUS_MAP } from '../services/constants.js'
import { shanghaiDateText, formatClock } from '../services/time.js'
import PnMarkdown from './chat/PnMarkdown.vue'
import PnFeedback from './shared/PnFeedback.vue'

const props = defineProps({ api: Function })

/* ---------------- 会话与消息 ---------------- */
const conversation = ref('')
const messages = ref([])
const message = ref('')
const busy = ref(false)
const error = ref('')
const careDate = ref(shanghaiDateText(0))

/* ---------------- 订单上下文（自动关联，可切换） ---------------- */
const navItems = [
  { key:'home', name:'首页', icon:'home' }, { key:'booking', name:'预订', icon:'boarding' },
  { key:'care', name:'照护', icon:'care' }, { key:'mine', name:'我的', icon:'mine' }
]
function switchPage(key) {
  if (key === 'booking') store.bookingMode = 'reserve'
  uni.switchTab({ url:'/pages/' + key + '/' + key })
}
const contextOpen = ref(false)
const emojiOpen = ref(false)
function back() {
  if (getCurrentPages().length > 1) uni.navigateBack()
  else uni.switchTab({ url:'/pages/home/home' })
}
function openCare() {
  store.pendingCareId = String(selectedOrder.value?.id || '')
  uni.switchTab({ url:'/pages/care/care' })
}
const orders = ref((store.orders || []).slice())
const orderId = ref('')
const orderPage = ref(1)
const orderTotal = ref(0)
const orderState = ref('')

const suggestions = [
  '如何取消预订？',
  '明晚还有空房吗？',
  '寄养期间可以探望宠物吗？',
  '帮我查一下我的订单'
]

let pending = null
let stopRequested = false
let streamTask = null
let orderSeq = 0

const orderOptions = computed(() => orders.value.map(orderLabel))
const selectedOrder = computed(() => orders.value.find(o => o.id === orderId.value) || null)
const orderIndex = computed(() => orders.value.findIndex(o => o.id === orderId.value))

/** 订单摘要：宠物名 · 日期区间 · 状态中文 */
function orderLabel(order) {
  if (!order) return ''
  const pet = order.petName || ('宠物编号 ' + order.petId)
  const range = order.arrival && order.departure ? `${order.arrival} 至 ${order.departure}` : '日期未填'
  const status = ORDER_STATUS_MAP[order.status] || order.status
  return `${pet} · ${range} · ${status}`
}

function applyDefaultOrder() {
  if (orderId.value && orders.value.some(o => o.id === orderId.value)) return
  const recent = store.recentOrder
  const fallback = (recent && orders.value.find(o => o.id === recent.id)) || orders.value[0]
  orderId.value = fallback ? fallback.id : ''
}

/* 序列号防竞态：丢弃在途旧响应 */
async function loadOrders() {
  const request = ++orderSeq
  orderState.value = 'loading'
  try {
    const r = await props.api('/owner/orders?size=50&page=' + orderPage.value)
    if (request !== orderSeq) return
    if (r.statusCode !== 200) throw Error()
    orders.value = r.data.items || []
    orderTotal.value = r.data.total || 0
    orderState.value = 'ready'
    applyDefaultOrder()
  } catch {
    if (request === orderSeq) orderState.value = 'error'
  }
}

function onOrderChange(e) {
  const picked = orders.value[Number(e.detail.value)]
  orderId.value = picked ? picked.id : ''
}

function buildBody(text) {
  const o = selectedOrder.value
  return {
    conversationId: conversation.value || null,
    message: text,
    petId: o ? o.petId || null : null,
    arrival: o ? o.arrival || null : null,
    departure: o ? o.departure || null : null,
    orderId: o ? o.id : null,
    date: careDate.value
  }
}

/* ---------------- 自动滚底 ---------------- */
const scrollAnchor = ref('')
async function scrollToBottom() {
  await nextTick()
  const last = messages.value[messages.value.length - 1]
  if (last) scrollAnchor.value = last.id
}

function makeId() {
  return 'msg-' + Date.now() + '-' + Math.random().toString(36).slice(2)
}

async function send(presetText) {
  const text = (presetText != null ? presetText : message.value).trim()
  if (busy.value || !text) return
  const body = buildBody(text)
  const signature = JSON.stringify(body)
  /* 幂等键：同一请求体复用，避免重复提交产生重复记录 */
  if (!pending || pending.signature !== signature) {
    pending = { signature, key: 'chat-' + Date.now() + '-' + Math.random().toString(36).slice(2) }
  }
  busy.value = true
  stopRequested = false
  streamTask = null
  error.value = ''

  const userMsg = { id: makeId(), role: 'user', text, time: Date.now() }
  const assistant = reactive({
    id: makeId(), role: 'assistant', text: '', source: '', citations: [], result: null,
    stopped: false, time: Date.now()
  })
  messages.value.push(userMsg, assistant)
  scrollToBottom()

  try {
    const r = await props.api('/owner/chat/messages', {
      method: 'POST',
      onDelta: part => {
        if (stopRequested) return
        assistant.text += part
        scrollToBottom()
      },
      onTask: task => { streamTask = task },
      headers: { 'Idempotency-Key': pending.key },
      data: body
    })
    if (r.statusCode !== 200) throw Error(r.data?.code || '客服暂不可用，请重试')
    conversation.value = r.data.conversationId
    assistant.source = r.data.source || ''
    assistant.citations = r.data.citations || []
    assistant.result = r.data.answer?.result || null
    if (!stopRequested) assistant.text = r.data.answer?.text || assistant.text
    if (stopRequested) assistant.stopped = true
    message.value = ''
    pending = null
  } catch (e) {
    if (stopRequested) {
      assistant.stopped = true
    } else {
      error.value = messageForCode(e.message, '客服暂不可用，请重试')
      const aiIdx = messages.value.indexOf(assistant)
      if (aiIdx >= 0) messages.value.splice(aiIdx, 1)
    }
  } finally {
    stopRequested = false
    streamTask = null
    busy.value = false
    scrollToBottom()
  }
}

/** 停止生成：先置停止标志（保留已收部分并标注已停止），再中止底层网络流。 */
function stopGeneration() {
  if (!busy.value) return
  stopRequested = true
  if (streamTask && typeof streamTask.abort === 'function') streamTask.abort()
  streamTask = null
}

function reset() {
  conversation.value = ''
  messages.value = []
  pending = null
  message.value = ''
  error.value = ''
  stopRequested = false
  streamTask = null
}

onMounted(loadOrders)
watch(() => store.ordersVersion, loadOrders)
watch(() => store.petsVersion, loadOrders)
</script>

<template>
  <view class="chat">
    <view class="chat-head">
      <button aria-label="返回" class="back" @click="back">←</button>
      <view class="chat-intro">小窝 AI 客服<view class="context-note">{{ selectedOrder ? '已关联 · ' + selectedOrder.petName + '的寄养订单' : '寄养咨询与照护查询' }}</view></view>
      <button class="context-toggle" @click="contextOpen = !contextOpen">▤ 订单上下文</button>
    </view>
    <view v-show="contextOpen" class="chat-context-bar">
      <picker
        aria-label="订单"
        class="app-field chat-order-picker"
        :range="orderOptions"
        :value="Math.max(0, orderIndex)"
        :disabled="!orders.length || busy"
        @change="onOrderChange"
      >
        <view class="chat-order-label">{{ orderLabel(selectedOrder) || '查询订单（选填）' }}</view>
      </picker>
      <picker
        class="app-field chat-date-picker"
        mode="date"
        :value="careDate"
        :disabled="busy"
        aria-label="照护日期"
        @change="careDate = $event.detail.value"
      >
        <view>照护日期 · {{ careDate }}</view>
      </picker>
    </view>



    <scroll-view scroll-y class="chat-scroll" :scroll-into-view="scrollAnchor" :scroll-with-animation="true">
      <view v-if="messages.length" class="today-time">{{ formatClock(messages[0].time) }}</view>
      <view v-if="!messages.length" class="chat-guide">
        <image class="welcome-avatar" src="/static/nest/avatars/golden.jpg" mode="aspectFill" />
        <view class="chat-guide-title">想了解什么？</view>
        <view class="chat-guide-desc">点选问题即可发送，也可以在下方补充。</view>
        <view class="chat-chips">
          <button
            v-for="s in suggestions"
            :key="s"
            class="chat-chip"
            :disabled="busy"
            @click="send(s)"
          >{{ s }}</button>
        </view>
      </view>

      <view v-for="m in messages" :id="m.id" :key="m.id" class="chat-turn">
        <view v-if="m.role === 'user'" class="chat-question">
          <text class="chat-question-text">{{ m.text }}</text>

        </view>

        <view v-else class="chat-answer">
          <image src="/static/nest/avatars/golden.jpg" mode="aspectFill" class="assistant-avatar" />
          <view class="chat-answer-head">
            <text class="assistant-label">小窝 AI 客服</text>
            <text v-if="m.source" class="chat-source">{{ CHAT_SOURCE_MAP[m.source] || '自建客服' }}</text>
            <text v-if="m.stopped" class="chat-stopped">已停止</text>
          </view>
          <PnMarkdown v-if="m.text" :text="m.text" />
          <text v-else-if="busy && !m.stopped">正在整理回复…</text>
          <view v-for="c in m.citations" :key="c.revisionId + '-' + c.section" class="chat-citation">依据：{{ c.title }} v{{ c.version }} 第{{ c.section }}节</view>
          <view v-if="m.result?.orderNo" class="chat-result">{{ m.result.orderNo }} · {{ m.result.status }} · {{ m.result.arrival }} 至 {{ m.result.departure }}</view>
          <view v-for="record in (m.result?.records || [])" :key="record.task_id" class="chat-result">{{ record.label }}：{{ record.note }}</view>
          <view v-for="report in (m.result?.reports || [])" :key="report.id" class="chat-result">{{ report.summary }}</view>
          <view v-if="Array.isArray(m.result)" class="chat-result">
            <view v-for="(slot, j) in m.result" :key="j">{{ slot.slotCode || slot.title }} {{ slot.roomTypeName || '' }}</view>
          </view>
        </view>
      </view>

      <view class="chat-scroll-space" />
    </scroll-view>

    <view class="shortcuts">
      <button :disabled="busy" @click="send('查看今日照护日报')">▤ 今日日报</button>
      <button :disabled="busy" @click="send('房间环境正常吗？')">♨ 环境正常吗</button>
      <button @click="openCare">▧ 照护照片</button>
    </view>
    <view class="chat-composer">
      <view class="compose-line">
      <textarea
        v-model="message"
        auto-height
        :cursor-spacing="100"
        :disabled="busy"
        aria-label="你的问题"
        class="app-field chat-input"
        placeholder="问问宝贝的情况…"
        maxlength="2000"
        confirm-type="send"
        @confirm="send()"
      />
        <button v-if="!busy" class="send" aria-label="发送问题" :disabled="!message.trim()" @click="send()">↑</button>
        <button v-else class="stop" @click="stopGeneration">■ 停止生成</button>
      </view>
      <view v-if="emojiOpen" class="toolbar">
        <button v-for="emoji in ['🐾','🐶','🐱','❤️','😊','👍']" :key="emoji" :disabled="busy" @click="message += emoji">{{ emoji }}</button>
      </view>
      <view class="toolbar">
        <button aria-label="订单上下文" @click="contextOpen = !contextOpen">＠</button>
        <button aria-label="查看照护照片" @click="openCare">▧</button>
        <button aria-label="表情" @click="emojiOpen = !emojiOpen">☺</button>
        <button class="new-chat" :disabled="busy" @click="reset">＋ 新会话</button>
      </view>
      <PnFeedback v-if="error" tone="error" :text="error" />
    </view>
    <view class="chat-nav">
      <button v-for="item in navItems" :key="item.key" @click="switchPage(item.key)">
        <image mode="aspectFit" :src="'/static/icons/' + item.icon + '-mute.png'" />{{ item.name }}
      </button>
    </view>
  </view>
</template>

<style scoped>
.chat { height:calc(100vh - var(--status-bar-height, 0px) - 16px - env(safe-area-inset-bottom)); display:flex; flex-direction:column; gap:12px; color:#482e21; font-size:15px; }
 /* #ifdef MP-WEIXIN */
.chat { height:calc(100vh - var(--status-bar-height, 0px) - 52px - env(safe-area-inset-bottom)); }
 /* #endif */
.chat button { margin:0; padding:0; line-height:1.45; background:none; color:#833719; font-size:14px; }
.chat button::after { border:0; }
.chat-head,.shortcuts,.toolbar,.compose-line,.chat-answer-head,.chat-chips { display:flex; align-items:center; gap:8px; }
.chat-head { position:relative; justify-content:space-between; padding:8px 0; }
.chat-head .back { font-size:23px; width:40px; }
.chat-intro { flex:1; font-size:18px; font-weight:700; text-align:center; padding-left:24px; }
.context-note { color:#8b6b52; margin-top:5px; font-size:11px; font-weight:400; }
.chat-head .context-toggle { background:#ffd074; color:#633114; padding:8px; font-size:12px; border-radius:30px; box-shadow:0 3px 10px #aa6a2330; }
.chat-context-bar { display:grid; gap:6px; }
.chat-context-bar .app-field { min-height:34px; padding:7px; font-size:13px; }
.chat-scroll { flex:1; height:0; min-height:120px; }
.today-time { margin:6px auto 18px; display:flex; gap:10px; align-items:center; justify-content:center; font-size:12px; color:#8b715f; }
.today-time::before,.today-time::after { content:''; width:48px; border-top:1px solid #dfc9b7; }
.chat-guide,.chat-answer,.chat-composer { background:#fffcf8; padding:14px; border-radius:18px; box-shadow:0 3px 10px #86421c20,0 1px 2px #79523122; }
.chat-guide { text-align:center; margin:12px 4px; padding:26px 14px; }
.welcome-avatar { width:56px; height:56px; border-radius:50%; }
.chat-guide-title { font-size:19px; font-weight:700; margin:12px 0 4px; }
.chat-guide-desc,.chat-source,.chat-stopped { font-size:12px; color:#84664e; }
.chat-chips { flex-wrap:wrap; justify-content:center; margin-top:18px; }
.chat-chips .chat-chip { background:#fcf0e2; padding:9px 13px; border-radius:28px; }
.chat-turn { display:flex; margin:0 5px 18px; overflow-wrap:anywhere; }
.chat-question { margin-left:auto; background:linear-gradient(120deg,#ad5027,#8a381b); color:white; max-width:77%; padding:11px 16px; border-radius:20px 20px 4px 20px; white-space:pre-wrap; box-shadow:0 3px 8px #6e361633; }
.chat-answer { margin:0 8% 0 43px; min-width:0; position:relative; border-top-left-radius:5px; }
.assistant-avatar { position:absolute; left:-44px; top:0; width:34px; height:34px; border-radius:50%; border:2px solid white; box-shadow:0 2px 6px #98551238; }
.chat-answer-head { flex-wrap:wrap; margin-bottom:6px; }
.assistant-label { font-weight:700; font-size:14px; }
.chat-result,.chat-citation { margin-top:6px; padding:5px 9px; color:#785335; background:#faeee0; font-size:12px; border-radius:12px; }
.shortcuts { justify-content:space-around; gap:4px; }
.shortcuts button,.compose-line .stop { font-size:12px; font-weight:600; background:#fffaf4; border:1px solid #f1e0d0; border-radius:32px; padding:9px 8px; box-shadow:0 3px 7px #7f421821; }
.chat-composer { padding:11px 13px 6px; }
.compose-line .chat-input { flex:1; width:0; min-height:46px; max-height:120px; padding:12px; background:#f9f0e8; border:none; border-radius:16px; font-size:15px; }
.compose-line .send { color:white; font-size:24px; width:38px; height:38px; background:#9b421e; border-radius:50%; }
.toolbar { margin-top:5px; }
.toolbar button { font-size:22px; min-width:36px; line-height:36px; }
.toolbar .new-chat { margin-left:auto; font-size:13px; }
.chat button[disabled] { opacity:.6; }
.chat-scroll-space { height:6px; }
.chat-nav { display:flex; margin:0 -3.8% -8px; border-radius:22px 22px 0 0; background:#fffbf7; padding:5px 0 7px; box-shadow:0 -3px 10px #6733130d; }
.chat-nav button { display:flex; flex:1; flex-direction:column; align-items:center; gap:2px; font-size:11px; color:#765e50; }
.chat-nav image { width:22px; height:22px; }
@media(max-height:620px) { .chat-nav { display:none; } .chat { gap:5px; } }
</style>
