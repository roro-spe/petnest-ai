<script setup>
import { onShow, onShareAppMessage } from '@dcloudio/uni-app'
import Chat from '../../components/Chat.vue'
import { session } from '../../services/session.js'
import { ensureOwner } from '../../services/guard.js'

onShow(() => { ensureOwner() })

// #ifdef MP-WEIXIN
// 基础转发：标题含品牌名；微信订阅消息需后端模板与配置，本包不实现。
onShareAppMessage(() => ({
  title: '宠栖智联 · 寄养客服，随时咨询门店规则',
  path: '/pages/chat/chat'
}))
// #endif
</script>

<template>
  <view class="page">
    <Chat :api="session.authenticatedRequest" />
  </view>
</template>

<style scoped>
.page { width:100%; max-width:620px; margin:0 auto; box-sizing:border-box; padding:calc(var(--status-bar-height, 0px) + 8px) 3.6% 8px; }
 /* #ifdef MP-WEIXIN */
.page { padding-top:calc(var(--status-bar-height, 0px) + 44px); }
 /* #endif */
</style>
