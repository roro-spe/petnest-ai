<script setup>
import { ref } from 'vue'
import { onShow, onReachBottom, onPullDownRefresh } from '@dcloudio/uni-app'
import Notifications from '../../components/Notifications.vue'
import { session } from '../../services/session.js'
import { store, setUnread } from '../../services/store.js'
import { ensureOwner } from '../../services/guard.js'
import { goTabBooking, goTabCare } from '../../services/nav.js'
// #ifdef MP-WEIXIN
import PnFeedback from '../../components/shared/PnFeedback.vue'
import { loadSubscribeConfig, isSubscribeAvailable, requestSubscribe } from '../../services/wx-subscribe.js'
// #endif

const notificationsRef = ref(null)

// #ifdef MP-WEIXIN
const subscribeEnabled = ref(false)
const subscribeBusy = ref(false)
const subscribeTip = ref({ tone: 'info', text: '' })

// 按需读取订阅消息配置：未启用 / 无模板 ID / 请求失败一律静默隐藏入口
async function refreshSubscribeConfig() {
  const config = await loadSubscribeConfig(session.authenticatedRequest)
  subscribeEnabled.value = isSubscribeAvailable(config)
  if (!subscribeEnabled.value) subscribeTip.value = { tone: 'info', text: '' }
}

// 一次性订阅必须由用户点击手势触发，不自动弹窗
async function openSubscribe() {
  if (subscribeBusy.value) return
  subscribeBusy.value = true
  try {
    const result = await requestSubscribe(session.authenticatedRequest)
    if (result.accepted.length) {
      subscribeTip.value = { tone: 'success', text: '已开启微信提醒，门店消息将同步推送到微信' }
    } else if (result.requested) {
      subscribeTip.value = { tone: 'info', text: '未开启微信提醒，可随时再次点击开启' }
    }
  } finally {
    subscribeBusy.value = false
  }
}
// #endif

onShow(() => {
  if (!ensureOwner()) return
  // #ifdef MP-WEIXIN
  refreshSubscribeConfig()
  // #endif
})

// 触底加载下一页
onReachBottom(() => { notificationsRef.value && notificationsRef.value.loadMore() })
onPullDownRefresh(async () => {
  try { await notificationsRef.value?.refresh() } finally { uni.stopPullDownRefresh() }
})

function onOpen(item) {
  if (!item || !item.orderId) return
  if (item.target === 'CARE') goTabCare(item.orderId)
  else goTabBooking('orders', item.orderId)
}

function onUnread(count) {
  setUnread(count)
}
</script>

<template>
  <view class="page">
    <!-- #ifdef MP-WEIXIN -->
    <view v-if="subscribeEnabled" class="subscribe-card">
      <view class="subscribe-head">
        <view class="subscribe-title">微信提醒</view>
        <text class="subscribe-hint">服务通知</text>
      </view>
      <view class="subscribe-desc">开启后，预约、日报与照护提醒可同步推送到微信服务通知。</view>
      <button
        class="app-action primary-action subscribe-action"
        :disabled="subscribeBusy"
        :loading="subscribeBusy"
        @click="openSubscribe"
      >开启微信提醒</button>
    </view>
    <PnFeedback v-if="subscribeTip.text" :tone="subscribeTip.tone" :text="subscribeTip.text" />
    <!-- #endif -->
    <Notifications
      ref="notificationsRef"
      :api="session.authenticatedRequest"
      :active="true"
      @open="onOpen"
      @unread="onUnread"
    />
  </view>
</template>

<style scoped>
.page { width: 100%; margin: 0 auto; box-sizing: border-box; padding: 18px 4% 60px; padding-inline: min(4%, 22px); }

/* 微信提醒入口（仅小程序端在配置启用时渲染），沿用暖纸底与陶土棕令牌 */
.subscribe-card {
  display: flex;
  flex-direction: column;
  gap: 10rpx;
  margin-bottom: 20rpx;
  padding: 22rpx;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface-soft);
}
.subscribe-head { display: flex; align-items: center; justify-content: space-between; gap: 12rpx; }
.subscribe-title { margin: 0; color: var(--pn-ink-900); font-size: 16px; font-weight: 650; line-height: 23px; }
.subscribe-hint { flex: none; color: var(--pn-brand-600); font-size: 13px; font-weight: 650; line-height: 20px; }
.subscribe-desc { color: var(--pn-ink-600); font-size: 14px; line-height: 21px; }
.subscribe-action { width: 100%; min-height: 44px; margin-top: 6rpx; }
</style>
