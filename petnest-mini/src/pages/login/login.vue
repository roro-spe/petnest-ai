<script setup>
import { ref, onMounted } from 'vue'
import { session } from '../../services/session.js'
import { request } from '../../services/api.js'
import { store } from '../../services/store.js'

const state = ref('正在检查服务')
const demo = ref(false)
const account = ref('')
const password = ref('')
const busy = ref(false)
const error = ref('')

async function check() {
  state.value = '正在检查服务'
  demo.value = false
  try {
    const result = await request('/health', { skipAuthRedirect: true })
    const connected = result.statusCode === 200 && result.data?.status === 'UP'
    state.value = connected ? '服务已连接' : '服务暂不可用'
    demo.value = connected && result.data.demo === true
  } catch (e) {
    state.value = e.message
  }
}

// #ifdef H5
async function login() {
  if (!account.value.trim() || !password.value) { error.value = '请填写主人账号和密码'; return }
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await session.login(account.value, password.value)
    uni.reLaunch({ url: '/pages/home/home' })
  } catch (e) {
    error.value = e.message
  } finally {
    busy.value = false
    password.value = ''
  }
}
// #endif

// #ifdef MP-WEIXIN
async function loginMini(event) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    if (demo.value) await session.loginDemo()
    else await session.login(event.detail?.code)
    uni.reLaunch({ url: '/pages/home/home' })
  } catch (e) {
    error.value = e.message
  } finally {
    busy.value = false
  }
}
// #endif

onMounted(() => {
  if (store.owner) {
    uni.reLaunch({ url: '/pages/home/home' })
    return
  }
  check()
})
</script>

<template>
  <view class="page">
    <view class="welcome">
      <view class="welcome-hero">
        <image class="welcome-image" src="/static/boarding-dog.jpg" mode="aspectFill" aria-label="躺在软垫上的金毛犬" />
        <view class="welcome-hero-fade"></view>
        <view class="welcome-brand">
          <view class="brand-mark" aria-hidden="true"><view class="brand-paw"></view></view>
          <text class="brand">PETNEST AI</text>
        </view>
      </view>
      <view class="welcome-content">
        <view class="page-title">宠栖智联</view>
        <view class="muted">预订寄养，查看毛孩子的每日照护。</view>
        <!-- #ifdef H5 -->
        <view v-if="demo" class="login-fields">
          <view class="field-label">主人账号</view>
          <view class="input-shell">
            <view class="input-icon icon-user" aria-hidden="true"></view>
            <input v-model="account" aria-label="主人账号" :disabled="busy" class="app-field" placeholder="主人账号" />
          </view>
          <view class="field-label">密码</view>
          <view class="input-shell">
            <view class="input-icon icon-lock" aria-hidden="true"></view>
            <input v-model="password" aria-label="密码" :disabled="busy" class="app-field" password placeholder="密码" @confirm="login" />
          </view>
          <button class="app-action primary-action" :loading="busy" :disabled="busy" @click="login">登录本地演示</button>
          <view class="login-hint">演示账号 user · 密码 user123</view>
        </view>
        <!-- #endif -->
        <!-- #ifdef MP-WEIXIN -->
        <button v-if="demo" class="app-action primary-action" :loading="busy" :disabled="busy" @click="loginMini">进入本地演示</button>
        <button v-else-if="state === '服务已连接'" class="app-action primary-action" open-type="getPhoneNumber" :loading="busy" :disabled="busy" @getphonenumber="loginMini">微信授权登录</button>
        <!-- #endif -->
        <view v-if="error" class="app-feedback" role="alert">{{ error }}</view>
        <view class="connection">
          <text class="connection-state" :class="{ 'is-online': state === '服务已连接' }">{{ state }}</text>
          <button class="text-action" :disabled="busy || state === '正在检查服务'" @click="check">重新检查连接</button>
        </view>
      </view>
    </view>
  </view>
</template>

<style scoped>
.page { width: 100%; margin: 0 auto; box-sizing: border-box; }
.page .welcome { background: #f8eee3; }
.page .welcome-hero { height: 36vh; max-height: 320px; }
.page .welcome-hero-fade { background: linear-gradient(transparent,#f8eee3); }
.page .welcome-content { position: relative; flex: none; margin: -44px 4% 24px; padding: 20px; background: #fffcf8; box-shadow: var(--pn-shadow-card); border-radius: 24px; }
.page .welcome-brand { top: 20px; bottom: auto; }
.page .page-title { margin-top: 0; color: #84401e; }
.page .connection { margin-top: 12px; }

.welcome { display: flex; flex-direction: column; min-height: 100vh; margin: 0; background: var(--pn-surface); }
.welcome-hero { position: relative; height: 480rpx; overflow: hidden; background: var(--pn-brand-100); }
.welcome-image { display: block; width: 100%; height: 100%; }
.welcome-hero-fade { position: absolute; left: 0; right: 0; bottom: 0; height: 180rpx; background: linear-gradient(180deg, rgba(255, 255, 255, 0) 0%, var(--pn-surface) 96%); }
.welcome-brand { position: absolute; left: 40rpx; bottom: 44rpx; display: flex; align-items: center; gap: 16rpx; }
.brand-mark { display: flex; align-items: center; justify-content: center; width: 64rpx; height: 64rpx; border-radius: 18rpx; background: rgba(255, 255, 255, 0.94); box-shadow: var(--pn-shadow-card); }
.brand-paw { position: relative; width: 26rpx; height: 22rpx; margin-top: 8rpx; border-radius: 50% 50% 46% 46%; background: var(--pn-brand-600); }
.brand-paw::before { content: ''; position: absolute; top: -12rpx; left: -3rpx; width: 9rpx; height: 11rpx; border-radius: 50%; background: var(--pn-brand-600); box-shadow: 11rpx -4rpx 0 var(--pn-brand-600), 22rpx 0 0 var(--pn-brand-600); }
.welcome-brand .brand { color: var(--pn-ink-invert); font-size: 14px; font-weight: 800; line-height: 21px; letter-spacing: 0.12em; text-shadow: 0 2rpx 10rpx rgba(21, 26, 45, 0.45); }
.welcome-content { flex: 1; padding: 4rpx 40rpx 48rpx; }
.page-title { margin: 10rpx 0 6rpx; color: var(--pn-ink-900); font-size: 31px; font-weight: 800; line-height: 36px; letter-spacing: -0.01em; }
.muted { color: var(--pn-ink-600); font-size: 15px; line-height: 22px; }
.login-fields { margin-top: 40rpx; }
.input-shell { position: relative; display: flex; align-items: center; margin-bottom: 24rpx; }
.input-shell .app-field { padding-left: 88rpx; }
.input-icon { position: absolute; left: 28rpx; top: 50%; transform: translateY(-50%); width: 36rpx; height: 36rpx; }
.icon-user::before { content: ''; position: absolute; top: 1rpx; left: 50%; transform: translateX(-50%); width: 15rpx; height: 15rpx; box-sizing: border-box; border: 3rpx solid var(--pn-ink-400); border-radius: 50%; }
.icon-user::after { content: ''; position: absolute; bottom: 1rpx; left: 50%; transform: translateX(-50%); width: 28rpx; height: 15rpx; box-sizing: border-box; border: 3rpx solid var(--pn-ink-400); border-bottom: 0; border-radius: 15rpx 15rpx 0 0; }
.icon-lock::before { content: ''; position: absolute; top: 1rpx; left: 50%; transform: translateX(-50%); width: 18rpx; height: 16rpx; box-sizing: border-box; border: 3rpx solid var(--pn-ink-400); border-bottom: 0; border-radius: 10rpx 10rpx 0 0; }
.icon-lock::after { content: ''; position: absolute; bottom: 1rpx; left: 50%; transform: translateX(-50%); width: 28rpx; height: 20rpx; border-radius: 6rpx; background: var(--pn-ink-400); }
.login-fields .primary-action { width: 100%; margin-top: 12rpx; }
.login-hint { margin-top: 24rpx; text-align: center; color: var(--pn-ink-400); font-size: 14px; line-height: 21px; }
.connection { display: flex; align-items: center; justify-content: space-between; gap: 12rpx; margin-top: 44rpx; padding: 0 8rpx; }
.connection-state { display: inline-flex; align-items: center; gap: 10rpx; color: var(--pn-warning); font-size: 14px; font-weight: 600; line-height: 21px; }
.connection-state::before { content: ''; width: 12rpx; height: 12rpx; border-radius: 50%; background: currentColor; }
.connection-state.is-online { color: var(--pn-success); }
.text-action { display: inline-flex; align-items: center; justify-content: center; min-height: 48px; margin: 0; padding: 0 12rpx; border: 0; background: transparent; color: var(--pn-brand-600); font-size: 14px; font-weight: 600; line-height: 21px; }
.text-action::after { border: 0; }
.text-action:active { opacity: 0.72; }
.connection .text-action { min-height: 44px; font-size: 14px; }

@media (min-width: 560px) {
  .page { max-width: 560px; padding: 18px 4% 0; padding-inline: min(4%, 22px); }
  .welcome-hero { height: 32vh; min-height: 165px; max-height: 320px; }
  .welcome-content { padding: 0 6% calc(20px + env(safe-area-inset-bottom)); }
}
</style>
