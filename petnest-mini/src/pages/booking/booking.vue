<script setup>
import { ref } from 'vue'
import { onLoad, onHide, onShow, onReachBottom, onPullDownRefresh } from '@dcloudio/uni-app'
import Booking from '../../components/Booking.vue'
import { session } from '../../services/session.js'
import { store, bumpOrders } from '../../services/store.js'
import { ensureOwner } from '../../services/guard.js'
import { goPage } from '../../services/nav.js'

const mode = ref('reserve')
const focusOrderId = ref('')
const bookingRef = ref(null)

onLoad(query => {
  if (query.mode === 'orders') store.bookingMode = 'orders'
  focusOrderId.value = query.orderId || store.pendingOrderId || ''
})

onShow(() => {
  if (!ensureOwner()) return
  // switchTab 返回时读取 store 暂存的展示模式与聚焦订单
  mode.value = store.bookingMode || 'reserve'
  if (store.pendingOrderId) {
    focusOrderId.value = store.pendingOrderId
    store.pendingOrderId = ''
  }
})
onHide(() => { focusOrderId.value = '' })

function onProfile() {
  goPage('/pages/pets/pets')
}

function onOrdersChanged() {
  bumpOrders()
}

// 触底加载：委托给组件内部的分页追加逻辑
onReachBottom(() => bookingRef.value?.loadMore?.())

// 下拉刷新：委托组件重拉首屏；成功/失败/超时都收回下拉圈，序号防竞态在组件内沿用
onPullDownRefresh(async () => {
  if (!ensureOwner()) { uni.stopPullDownRefresh(); return }
  try {
    await bookingRef.value?.refresh?.()
  } catch {
    /* 错误归一化由组件反馈条承接，此处仅保证下拉圈收回 */
  } finally {
    uni.stopPullDownRefresh()
  }
})
</script>

<template>
  <view class="page">
    <Booking
      ref="bookingRef"
      :api="session.authenticatedRequest"
      v-model:mode="mode"
      :focus-order-id="focusOrderId"
      @profile="onProfile"
      @orders-changed="onOrdersChanged"
    />
  </view>
</template>

<style scoped>
.page { width:100%; max-width:620px; margin:0 auto; box-sizing:border-box; padding:calc(var(--status-bar-height, 0px) + 8px) 3.6% 36px; }
 /* #ifdef MP-WEIXIN */
.page { padding-top:calc(var(--status-bar-height, 0px) + 44px); }
 /* #endif */
</style>
