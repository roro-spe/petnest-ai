<template>
  <header class="navbar">
    <button type="button" class="navbar-toggle" :aria-label="appStore.sidebar.opened ? '收起侧栏' : '展开侧栏'" @click="toggleSideBar">
      <span class="navbar-toggle-lines" aria-hidden="true"></span>
    </button>
    <breadcrumb class="navbar-breadcrumb" />
    <div class="navbar-right">
      <button type="button" class="navbar-notify" :aria-label="notificationStore.unread ? '消息通知，' + notificationStore.unread + ' 条未读' : '消息通知'" title="消息通知" @click="openNotifications">
        <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M6 9a6 6 0 1 1 12 0c0 4 1.5 5.5 2 6H4c.5-.5 2-2 2-6Z" />
          <path d="M10 19a2 2 0 0 0 4 0" />
        </svg>
        <span v-if="notificationStore.unread > 0" class="navbar-notify-badge">{{ notificationStore.unread > 99 ? '99+' : notificationStore.unread }}</span>
      </button>
      <router-link to="/user/profile" class="navbar-user" aria-label="查看当前账号">
        <img v-if="userStore.avatar && userStore.avatar !== defAva" class="navbar-avatar" :src="userStore.avatar" alt="">
        <span v-else class="navbar-avatar" aria-hidden="true">{{ initial }}</span>
        <span class="navbar-name">{{ userStore.name || '门店员工' }}</span>
      </router-link>
      <el-button class="logout-button" @click="exit">退出</el-button>
    </div>
  </header>
</template>

<script setup>
import defAva from '@/assets/images/profile.jpg'
import { computed, onBeforeUnmount, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import Breadcrumb from '@/components/Breadcrumb'
import useAppStore from '@/store/modules/app'
import useUserStore from '@/store/modules/user'
import useStaffNotificationStore from '@/store/modules/notification'

const POLL_INTERVAL_MS = 30000
defineEmits(['setLayout'])
const router = useRouter()
const appStore = useAppStore()
const userStore = useUserStore()
const notificationStore = useStaffNotificationStore()
const initial = computed(() => (userStore.name || '员').trim().slice(0, 1))
let pollTimer = null

function refreshUnread() {
  notificationStore.refresh(userStore.token)
}

function openNotifications() {
  router.push('/petnest/notifications')
}

function toggleSideBar() {
  appStore.toggleSideBar()
}

onMounted(() => {
  refreshUnread()
  pollTimer = setInterval(refreshUnread, POLL_INTERVAL_MS)
})

onBeforeUnmount(() => {
  if (pollTimer) clearInterval(pollTimer)
})

async function exit() {
  try {
    await userStore.logOut()
    location.href = '/login'
  } catch {
    ElMessage.error('退出失败，请重试')
  }
}
</script>

<style lang="scss" scoped>
.navbar {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 56px;
  padding: 0 24px 0 10px;
  background: var(--pn-surface);
  border-bottom: 1px solid var(--pn-line-soft);
}

.navbar-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  border: 0;
  border-radius: var(--pn-radius-control);
  background: transparent;
  cursor: pointer;

  &:hover {
    background: var(--pn-brand-50);
  }
}

.navbar-toggle-lines,
.navbar-toggle-lines::before,
.navbar-toggle-lines::after {
  display: block;
  width: 16px;
  height: 1.6px;
  border-radius: 2px;
  background: var(--pn-ink-600);
  position: relative;
}

.navbar-toggle-lines::before,
.navbar-toggle-lines::after {
  content: '';
  position: absolute;
  left: 0;
}

.navbar-toggle-lines::before {
  top: -5px;
}

.navbar-toggle-lines::after {
  top: 5px;
}

.navbar-breadcrumb {
  flex: 1;
  min-width: 0;
  line-height: 56px;
  font-size: 13px;
  color: var(--pn-ink-600);
}

.navbar-right {
  display: flex;
  align-items: center;
  gap: 14px;
  flex: none;
}

.navbar-notify {
  position: relative;
  display: inline-grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border: 0;
  border-radius: var(--pn-radius-control);
  background: transparent;
  color: var(--pn-ink-600);
  cursor: pointer;

  &:hover {
    background: var(--pn-brand-50);
    color: var(--pn-brand-700);
  }
}

.navbar-notify-badge {
  position: absolute;
  top: 1px;
  right: 0;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  box-sizing: border-box;
  border-radius: 999px;
  background: var(--pn-danger-fill);
  color: #fff;
  font-size: 10px;
  font-weight: 700;
  line-height: 16px;
  text-align: center;
}

.navbar-user {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: var(--pn-ink-900);
  font-size: 14px;
  font-weight: 600;
}

.navbar-avatar {
  display: inline-grid;
  place-items: center;
  width: 32px;
  height: 32px;
  object-fit: cover;
  border-radius: 50%;
  background: var(--pn-brand-600);
  color: var(--pn-ink-invert);
  font-size: 13px;
  font-weight: 700;
}

.logout-button {
  --el-button-bg-color: var(--pn-surface);
  --el-button-border-color: var(--pn-line-control);
  --el-button-text-color: var(--pn-brand-600);
  --el-button-hover-bg-color: var(--pn-brand-50);
  --el-button-hover-border-color: var(--pn-brand-600);
  --el-button-hover-text-color: var(--pn-brand-700);
  min-height: 34px;
  padding: 6px 14px;
  border-radius: var(--pn-radius-control);
}

@media (max-width: 720px) {
  .navbar {
    padding-right: 12px;
  }

  .navbar-name {
    display: none;
  }
}
</style>
