<script setup>
import { onShow } from '@dcloudio/uni-app'
import { session } from '../../services/session.js'
import { clearLocal, store } from '../../services/store.js'
import { ensureOwner } from '../../services/guard.js'
import { goPage, goTabBooking } from '../../services/nav.js'

onShow(() => { ensureOwner() })

async function logout() {
  try {
    await session.logout()
  } catch {
    /* 本地清理优先 */
  }
  clearLocal()
  uni.reLaunch({ url: '/pages/login/login' })
}
</script>

<template>
  <view class="page">
    <view class="owner-card">
      <image class="family" src="/static/nest/family.jpg" mode="aspectFit" />
      <image v-if="store.owner?.avatarUrl" class="owner-avatar" :src="store.owner.avatarUrl" mode="aspectFill" />
      <view v-else class="owner-avatar">{{ store.owner?.displayName?.slice(0, 1) || '宠' }}</view>
      <view class="owner-name">{{ store.owner?.displayName }}</view>
      <view class="owner-sub">宠栖智联 · 宠物主人</view>
    </view>
    <view class="app-heading">我的服务</view>
    <view class="menu">
      <button @click="goPage('/pages/pets/pets')"><image src="/static/icons/care-active.png" />宠物档案</button>
      <button @click="goTabBooking('orders')"><image src="/static/icons/boarding-active.png" />我的订单</button>
      <button @click="goPage('/pages/notifications/notifications')"><view class="symbol mail"></view>消息通知<text v-if="store.unread" class="count">{{ store.unread }}</text></button>
      <button @click="goPage('/pages/chat/chat')"><view class="symbol bubble"></view>寄养客服</button>
    </view>
    <button class="logout" @click="logout">退出登录</button>
  </view>
</template>

<style scoped>
.page { max-width: 540px; margin: auto; padding: 16px 4% 90px; color: var(--pn-ink-900); }
.owner-card, .menu, .logout { background: var(--pn-surface); border-radius: 20px; box-shadow: var(--pn-shadow-card); }
.owner-card { position: relative; padding: 20px; background: linear-gradient(125deg,#fffaf2,#f8e4ce); overflow: hidden; }
.family { position: absolute; bottom: 0; right: 0; width: 55%; height: 100%; mix-blend-mode: multiply; mask-image: radial-gradient(ellipse, black 49%, transparent 73%); }
.owner-avatar { display: block; width: 52px; height: 52px; border-radius: 50%; background: var(--pn-brand-600); color: white; border: 3px solid #fff; line-height: 52px; font-size: 22px; text-align: center; }
.owner-name { position: relative; margin: 10px 0 3px; font-size: 21px; font-weight: bold; width: 46%; overflow-wrap: anywhere; }
.owner-sub { position: relative; color: var(--pn-ink-600); font-size: 12px; }
.app-heading { margin: 24px 0 12px; }
.menu { padding: 0 16px; }
.menu button, .logout { color: inherit; font-size: 16px; font-weight: 600; }
.menu button { display: flex; align-items: center; gap: 12px; padding: 0; height: 68px; background: transparent; border-radius: 0; }
.menu button + button { border-top: 1px solid var(--pn-line-faint); }
.menu button::after { position: static; transform: rotate(45deg); width: 7px; height: 7px; border: solid #b6957b; border-width: 1.5px 1.5px 0 0; border-radius: 0; margin: 0 4px 0 auto; }
.menu image, .symbol { width: 22px; height: 22px; padding: 9px; box-sizing: content-box; border-radius: 14px; background: #faebd9; }
.menu button:nth-child(2) image { background: #fff2ce; }
.symbol { display: flex; align-items: center; justify-content: center; background: #e8f2e8; color: #45715c; }
.symbol::before { content: ''; width: 18px; height: 14px; border: 2px solid currentColor; border-radius: 4px; }
.mail::after { content: ''; position: absolute; width: 9px; height: 9px; transform: translateY(-3px) rotate(45deg); border: solid currentColor; border-width: 0 1.5px 1.5px 0; }
.bubble { background: #f6e5dd; color: #924321; }
.bubble::before { content: ''; background: radial-gradient(circle, currentColor 1px, transparent 1.6px) center / 6px 100% repeat-x; border-radius: 8px 8px 8px 1px; }
.count { padding: 0 7px; border-radius: 12px; font-size: 12px; line-height: 20px; color: #fff; background: var(--pn-brand-600); }
.logout { margin-top: 22px; line-height: 50px; color: var(--pn-brand-600); }
.logout::after { border: none; }
</style>
