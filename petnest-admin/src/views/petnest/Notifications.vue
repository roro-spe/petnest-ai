<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import useStaffNotificationStore from '@/store/modules/notification'
import staffApi from '@/utils/staffApi'
import useUserStore from '@/store/modules/user'
const user = useUserStore()
const can = key => user.permissions.includes(key)
function linkFor(item) {
  if (item.alertId && can('staff:iot:manage')) return { path: '/petnest/devices', query: { tab: 'alerts', alertId: String(item.alertId) } }
  return null
}

const props = defineProps({ token: String, active: Boolean })
const notificationStore = useStaffNotificationStore()
const size = 20
const list = ref([])
const page = ref(1)
const total = ref(0)
const unread = ref(0)
const unreadOnly = ref(false)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const message = ref('')
const kindLabels = { BOOKING: '预约', STAY: '入住', REPORT: '日报', CARE: '照护', DEPARTURE: '离店', ALERT: '告警', CARE_DUE: '照护到期', INCIDENT_DUE: '异常跟进', HEALTH: '健康档案' }
const timeFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
})
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / size)))
const timeText = value => (value ? timeFormat.format(new Date(value)) : '')

/** 统一走 staffApi：401 清会话跳登录、403 中文提示、超时/错误码归一化。 */
function request(path, method = 'GET') {
  const url = '/staff/notifications' + path
  return method === 'POST' ? staffApi.post(url) : staffApi.get(url)
}

async function load() {
  if (loading.value) return
  loading.value = true
  error.value = ''
  try {
    const data = await request(`?page=${page.value}&size=${size}&unreadOnly=${unreadOnly.value}`)
    list.value = data.items || []
    total.value = data.total || 0
    unread.value = data.unread || 0
    notificationStore.setUnread(unread.value)
    if (page.value > totalPages.value) {
      page.value = totalPages.value
      loading.value = false
      await load()
    }
  } catch (e) {
    error.value = e.message || '消息加载失败，请重试'
  } finally {
    loading.value = false
  }
}

async function markRead(item) {
  if (item.read || busy.value) return
  busy.value = true
  error.value = ''
  message.value = ''
  try {
    await request('/' + item.id + '/read', 'POST')
    await load()
  } catch (e) {
    error.value = e.message || '标记已读失败，请重试'
  } finally {
    busy.value = false
  }
}

async function readAll() {
  if (busy.value || unread.value === 0) return
  busy.value = true
  error.value = ''
  message.value = ''
  try {
    const result = await request('/read-all', 'POST')
    message.value = `已全部标为已读（${result.updated || 0} 条）`
    await load()
  } catch (e) {
    error.value = e.message || '全部已读失败，请重试'
  } finally {
    busy.value = false
  }
}

function switchFilter(value) {
  if (unreadOnly.value === value) return
  unreadOnly.value = value
  page.value = 1
  message.value = ''
  load()
}

function goPage(next) {
  if (loading.value) return
  page.value = next
  load()
}

onMounted(load)
watch(() => props.active, active => { if (active) load() })
</script>

<template>
  <section class="notifications-page" aria-labelledby="notifications-title">
    <header class="pn-card notifications-head">
      <div>
        <p class="pn-eyebrow">消息中心</p>
        <h2 id="notifications-title" class="pn-card-title">站内通知</h2>
        <p class="pn-muted">共 {{ total }} 条{{ unread ? `，其中 ${unread} 条未读` : '，暂无未读' }}</p>
      </div>
      <div class="notifications-actions">
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button type="primary" :disabled="loading || busy || unread === 0" :loading="busy" @click="readAll">全部已读</el-button>
      </div>
    </header>

    <p v-if="error" class="pn-alert" data-tone="danger" role="alert">{{ error }}</p>
    <p v-if="message" class="pn-alert" role="status">{{ message }}</p>

    <div class="pn-card notifications-body">
      <div class="notifications-tabs" role="tablist" aria-label="通知筛选">
        <button type="button" role="tab" :aria-selected="!unreadOnly" :class="{ current: !unreadOnly }" @click="switchFilter(false)">全部</button>
        <button type="button" role="tab" :aria-selected="unreadOnly" :class="{ current: unreadOnly }" @click="switchFilter(true)">仅未读<span v-if="unread">{{ unread }}</span></button>
      </div>

      <p v-if="loading && !list.length" class="pn-empty">正在读取通知…</p>
      <div v-else-if="!list.length" class="pn-empty">{{ unreadOnly ? '暂无未读通知' : '暂无通知' }}</div>
      <ul v-else class="notification-list">
        <li v-for="item in list" :key="item.id" class="notification-item" :class="{ unread: !item.read }">
          <div class="notification-main">
            <div class="notification-meta">
              <span class="pill" :class="item.read ? 'pill-mute' : 'pill-indigo'">{{ kindLabels[item.kind] || item.kind }}</span>
              <span class="pn-muted">{{ timeText(item.createdAt) }}</span>
              <span v-if="!item.read" class="notification-dot" aria-label="未读"></span>
            </div>
            <strong class="notification-title">{{ item.title }}</strong>
            <p v-if="item.body && item.body !== item.title" class="notification-content">{{ item.body }}</p>
          </div>
          <div class="notification-side">
            <router-link v-if="linkFor(item)" :to="linkFor(item)">查看关联记录</router-link>
            <el-button v-if="!item.read" link type="primary" :disabled="busy" @click="markRead(item)">标为已读</el-button>
            <span v-else-if="item.read" class="pn-muted">已读</span>
          </div>
        </li>
      </ul>

      <div class="notifications-pager">
        <span class="pn-muted">第 {{ page }} / {{ totalPages }} 页 · 共 {{ total }} 条</span>
        <div>
          <el-button :disabled="loading || page <= 1" @click="goPage(page - 1)">上一页</el-button>
          <el-button :disabled="loading || page >= totalPages" @click="goPage(page + 1)">下一页</el-button>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.notifications-page { display: grid; gap: 16px; min-width: 0; }
.notifications-head { display: flex; justify-content: space-between; align-items: flex-start; flex-wrap: wrap; gap: 12px 24px; padding: 20px 24px; }
.notifications-head .pn-muted { margin: 6px 0 0; font-size: 13px; }
.notifications-actions { display: flex; gap: 8px; align-items: center; }
.notifications-body { padding: 18px 24px; }
.notifications-tabs { display: flex; gap: 8px; margin-bottom: 12px; }
.notifications-tabs button { min-height: 36px; padding: 0 16px; border: 1px solid var(--pn-line-soft); border-radius: 999px; background: var(--pn-surface); color: var(--pn-ink-600); font-size: 13px; font-weight: 600; cursor: pointer; }
.notifications-tabs button.current { border-color: var(--pn-brand-600); background: var(--pn-brand-50); color: var(--pn-brand-700); }
.notifications-tabs button span { margin-left: 6px; padding: 1px 7px; border-radius: 999px; background: var(--pn-danger-fill); color: #fff; font-size: 11px; }
.notification-list { display: grid; gap: 10px; margin: 0; padding: 0; list-style: none; }
.notification-item { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; padding: 14px 16px; border: 1px solid var(--pn-line-soft); border-radius: var(--pn-radius-control); background: var(--pn-surface); }
.notification-item.unread { border-color: #f2dfcc; background: #fffaf4; box-shadow: inset 4px 0 #e7a45e; }
.notification-main { min-width: 0; display: grid; gap: 4px; }
.notification-meta { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 12px; }
.notification-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--pn-danger-fill); }
.notification-title { color: var(--pn-ink-900); font-size: 15px; }
.notification-content { margin: 0; color: var(--pn-ink-600); font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; }
.notification-side { flex: none; font-size: 13px; }
.notifications-pager { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 10px; margin-top: 16px; }
@media (max-width: 640px) {
  .notification-item { flex-direction: column; gap: 8px; }
  .notification-side { align-self: flex-end; }
}
</style>
