<script setup>
import { ref } from 'vue'
import { onLoad, onShow, onReachBottom, onPullDownRefresh, onHide, onUnload } from '@dcloudio/uni-app'
import Care from '../../components/Care.vue'
import { session } from '../../services/session.js'
import { store } from '../../services/store.js'
import { ensureOwner } from '../../services/guard.js'

const initialOrder = ref('')
const careRef = ref(null)

onLoad(query => {
  initialOrder.value = query.orderId || store.pendingCareId || ''
})

onShow(() => {
  if (!ensureOwner()) return
  if (store.pendingCareId) {
    initialOrder.value = store.pendingCareId
    store.pendingCareId = ''
  }
  // 从其他 tab 返回时重连网格观察器，让可见照片重新懒加载
  careRef.value?.resumePhotos?.()
})

// 触底加载：委托给组件内部的订单分页追加逻辑
onReachBottom(() => careRef.value?.loadMoreOrders?.())

// 下拉刷新：委托组件重拉首屏；成功/失败/超时都收回下拉圈，序号防竞态在组件内沿用
onPullDownRefresh(async () => {
  if (!ensureOwner()) { uni.stopPullDownRefresh(); return }
  try {
    await careRef.value?.refresh?.()
  } catch {
    /* 错误归一化由组件反馈条承接，此处仅保证下拉圈收回 */
  } finally {
    uni.stopPullDownRefresh()
  }
})

// 离开照护页（切 tab / 返回 / 卸载）释放缩略图与大图引用，避免多次进出内存累积
onHide(() => { initialOrder.value = ''; careRef.value?.releasePhotos?.() })
onUnload(() => { careRef.value?.releasePhotos?.() })
</script>

<template>
  <view class="page">
    <Care
      ref="careRef"
      :api="session.authenticatedRequest"
      :initial-order="initialOrder"
    />
  </view>
</template>

<style scoped>
.page { width:100%; max-width:620px; margin:0 auto; box-sizing:border-box; padding:calc(var(--status-bar-height, 0px) + 8px) 3.6% 36px; }
 /* #ifdef MP-WEIXIN */
.page { padding-top:calc(var(--status-bar-height, 0px) + 44px); }
 /* #endif */
</style>
