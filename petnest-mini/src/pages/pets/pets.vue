<script setup>
import { ref } from 'vue'
import { onShow, onReachBottom, onPullDownRefresh } from '@dcloudio/uni-app'
import Pets from '../../components/Pets.vue'
import { session } from '../../services/session.js'
import { bumpPets } from '../../services/store.js'
import { ensureOwner } from '../../services/guard.js'

const petsRef = ref(null)

onShow(() => { ensureOwner() })

// 触底加载下一页
onReachBottom(() => { petsRef.value && petsRef.value.loadMore() })

// 下拉刷新：委托组件重拉首屏；成功/失败/超时都收回下拉圈，在途加载跳过防并发
onPullDownRefresh(async () => {
  if (!ensureOwner()) { uni.stopPullDownRefresh(); return }
  try {
    await petsRef.value?.refresh?.()
  } catch {
    /* 错误归一化由组件反馈条承接，此处仅保证下拉圈收回 */
  } finally {
    uni.stopPullDownRefresh()
  }
})
</script>

<template>
  <view class="page">
    <Pets ref="petsRef" :api="session.authenticatedRequest" @changed="bumpPets" />
  </view>
</template>

<style scoped>
.page { width: 100%; margin: 0 auto; box-sizing: border-box; padding: 18px 4% 60px; padding-inline: min(4%, 22px); }
</style>
