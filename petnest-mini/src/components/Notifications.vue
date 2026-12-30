<script setup>
import { ref, onMounted, watch } from 'vue'
import { NOTIFICATION_KIND_MAP, messageForCode } from '../services/constants.js'
import { formatClock } from '../services/time.js'
import PnFeedback from './shared/PnFeedback.vue'

const props = defineProps({ api: Function, active: Boolean })
const emit = defineEmits(['open', 'unread'])

const PAGE_SIZE = 20
const list = ref([])
const unread = ref(0)
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const loadingMore = ref(false)
const busy = ref(false)
const feedback = ref({ tone: 'info', text: '' })

function publishUnread() {
  emit('unread', unread.value)
}

async function fetchPage(pageNo) {
  const r = await props.api('/owner/notifications?page=' + pageNo + '&size=' + PAGE_SIZE)
  if (r.statusCode !== 200) throw Error(messageForCode(r.data?.code, '消息加载失败，请重试'))
  return r.data
}

async function load(reset = false) {
  if (loading.value) return
  loading.value = true
  feedback.value = { tone: 'info', text: '' }
  try {
    const data = await fetchPage(page.value)
    const items = data.items || []
    list.value = reset ? items : list.value.concat(items)
    unread.value = data.unread || 0
    total.value = data.total || 0
    publishUnread()
    return true
  } catch (e) {
    feedback.value = { tone: 'error', text: e.message || '消息加载失败，请重试' }
  } finally {
    loading.value = false
  }
}

/** 触底 / 加载更多：追加下一页，保留已读状态 */
async function loadMore() {
  if (loading.value || loadingMore.value || busy.value) return
  if (page.value * PAGE_SIZE >= total.value) return
  loadingMore.value = true
  try {
    page.value += 1
    if (!await load()) page.value -= 1
  } finally {
    loadingMore.value = false
  }
}

async function read(item) {
  if (busy.value) return false
  if (item.read) return true
  busy.value = true
  try {
    const r = await props.api('/owner/notifications/' + item.id + '/read', { method: 'POST' })
    if (r.statusCode === 200) {
      item.read = true
      unread.value = Math.max(0, unread.value - 1)
      publishUnread()
      return true
    }
    feedback.value = { tone: 'error', text: messageForCode(r.data?.code, '标记已读失败，请重试') }
  } catch (e) {
    feedback.value = { tone: 'error', text: e.message || '标记已读失败，请重试' }
  } finally {
    busy.value = false
  }
  return false
}

async function openItem(item) {
  if (!item.orderId) {
    if (!item.read) await read(item)
    return
  }
  if (!item.read) await read(item)
  emit('open', item)
}

async function readAll() {
  if (busy.value || !unread.value) return
  busy.value = true
  try {
    const r = await props.api('/owner/notifications/read-all', { method: 'POST' })
    if (r.statusCode === 200) {
      unread.value = 0
      list.value.forEach(item => { item.read = true })
      feedback.value = { tone: 'info', text: '已全部标为已读' }
      publishUnread()
    } else {
      feedback.value = { tone: 'error', text: messageForCode(r.data?.code, '操作失败，请重试') }
    }
  } catch (e) {
    feedback.value = { tone: 'error', text: e.message || '操作失败，请重试' }
  } finally {
    busy.value = false
  }
}

async function refresh() {
  if (loading.value || loadingMore.value) return
  const previousPage = page.value
  page.value = 1
  if (!await load(true)) page.value = previousPage
}

defineExpose({ loadMore, refresh })

onMounted(() => { if (props.active !== false) load(true) })
watch(() => props.active, active => { if (active) load(true) })
</script>

<template>
  <view class="notifications">
    <view class="messages-heading">
      <view class="app-subheading">站内消息 <text v-if="unread" class="badge">{{ unread }} 未读</text></view>
      <view class="messages-actions">
        <button class="app-action" :disabled="loading || busy" @click="refresh">刷新</button>
        <button class="app-action" :disabled="loading || busy || !unread" @click="readAll">全部已读</button>
      </view>
    </view>

    <PnFeedback :tone="feedback.tone" :text="feedback.text" />

    <view v-if="loading && !list.length" class="app-empty">正在读取消息…</view>
    <view
      v-for="item in list"
      :key="item.id"
      class="message-item"
      :class="{ unread: !item.read, clickable: !!item.orderId }"
      @click="openItem(item)"
    >
      <view class="message-row">
        <text class="message-kind">{{ NOTIFICATION_KIND_MAP[item.kind] || item.kind }}</text>
        <text class="message-time">{{ formatClock(item.createdAt) }}</text>
      </view>
      <view class="message-title">{{ item.title }}</view>
      <view v-if="item.body && item.body !== item.title" class="message-body">{{ item.body }}</view>
      <view class="message-footer">
        <button v-if="!item.read" class="app-action" :disabled="busy" @click.stop="read(item)">标为已读</button>
        <text v-else class="message-read">已读</text>
        <text v-if="item.orderId" class="message-link">{{ item.target === 'CARE' ? '查看照护 ›' : '查看订单 ›' }}</text>
      </view>
    </view>

    <view v-if="!loading && !list.length" class="app-empty">暂无消息</view>

    <view v-if="total > PAGE_SIZE" class="messages-pager">
      <text class="pager-summary">第 {{ page }} / {{ Math.max(1, Math.ceil(total / PAGE_SIZE)) }} 页 · 共 {{ total }} 条</text>
      <button v-if="page * PAGE_SIZE < total" class="app-action" :disabled="loading || busy || loadingMore" @click="loadMore">加载更多</button>
    </view>
  </view>
</template>

<style scoped>
.notifications { display: flex; flex-direction: column; gap: 16rpx; }
.messages-heading { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12rpx; }
.messages-actions { display: flex; align-items: center; gap: 8rpx; }
.message-item {
  display: flex;
  flex-direction: column;
  gap: 8rpx;
  padding: 22rpx;
  border: 1px solid var(--pn-line-soft);
  border-radius: 16px;
  background: var(--pn-surface);
}
.message-item { box-shadow: var(--pn-shadow-card); padding: 16px; gap: 9px; overflow-wrap: anywhere; }
.message-item.unread .message-kind::before { content: ''; display: inline-block; width: 7px; height: 7px; background: #ca592f; margin-right: 6px; border-radius: 50%; }
.badge, .message-kind { border-radius: 20px; background: #faead7; color: #893c1c; padding: 3px 9px; font-size: 12px; }
.messages-actions .app-action, .message-footer .app-action { min-height: 38px; font-size: 13px; padding: 0 9px; border-radius: 18px; }
.message-footer { padding-top: 9px; border-top: 1px solid var(--pn-line-soft); }
.message-time { line-height: 24px; }
.message-item.clickable:active { opacity: 0.82; }
.message-row { display: flex; justify-content: space-between; gap: 12rpx; color: var(--pn-ink-500); font-size: 13px; }
.message-kind { font-weight: 700; color: var(--pn-brand-700); }
.message-title { font-size: 16px; font-weight: 700; color: var(--pn-ink-900); }
.message-body { color: var(--pn-ink-600); font-size: 14px; }
.message-footer { display: flex; align-items: center; justify-content: space-between; gap: 12rpx; }
.message-read { color: var(--pn-ink-400); font-size: 13px; }
.message-link { color: var(--pn-brand-600); font-size: 14px; font-weight: 600; }
.messages-pager { display: flex; align-items: center; justify-content: space-between; gap: 12rpx; }
.pager-summary { color: var(--pn-ink-500); font-size: 13px; }
</style>
