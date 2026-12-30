<script setup>
/**
 * 设备监控页（壳）。
 *
 * 拆为四个 Tab：实时监控 / 告警中心 / 设备管理 / 数据留存；各 Tab 按需渲染（v-if），
 * 非当前 Tab 不轮询。轮询 5 秒一次：
 * - 后台标签页（document.hidden）自动暂停；
 * - 支持手动暂停 / 恢复；
 * - 组件卸载时清理定时器、监听与未完成请求（AbortController）。
 *
 * 请求统一走 staffApi（自动 Bearer / 401 跳登录 / 403 提示 / 超时 / 错误码中文兜底）；
 * 写操作携带幂等键；告警确认带乐观锁 version，409 / 已确认后刷新核对。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElNotification } from 'element-plus'
import { staffApi } from '@/utils/staffApi'
import { getToken } from '@/utils/auth'
import { formatShanghai } from '@/utils/shanghaiTime'
import useStaffNotificationStore from '@/store/modules/notification'
import MonitorTab from './device/MonitorTab.vue'
import AlertsTab from './device/AlertsTab.vue'
import ManagementTab from './device/ManagementTab.vue'
import RetentionTab from './device/RetentionTab.vue'
import { LISTENER_LABELS } from './device/deviceUtils'

// 迁移期保留 token 入参（module.vue 仍透传）；新代码不再手写 Bearer
defineProps({ token: String })

const POLL_INTERVAL = 5000

const TABS = [
  { key: 'monitor', label: '实时监控' },
  { key: 'alerts', label: '告警中心' },
  { key: 'management', label: '设备管理' },
  { key: 'retention', label: '数据留存' }
]

const route = useRoute()
const router = useRouter()
const activeTab = computed(() => TABS.some(tab => tab.key === route.query.tab) ? route.query.tab : 'monitor')
const filterText = ref('')
const pollingEnabled = ref(true)
const isHidden = ref(false)

// 设备与基础数据（壳级持有，下发给监控 / 管理 Tab）
const devices = ref([])
const rooms = ref([])
const slots = ref([])
const mode = ref('')
const amqpListener = ref(null)
const offlineAfterSeconds = ref(60)
const rules = ref([])
const devicesLoaded = ref(false)
const devicesError = ref('')
const syncDeviceError = ref('')

const loading = ref(false)
const refreshing = ref(false)
const polling = ref(false)
const sseConnected = ref(false)
let pollTimer = null
let sseReconnectTimer = null
let disposed = false
let devicesSeq = 0
let deviceController = null
let sseController = null
const notificationStore = useStaffNotificationStore()

const monitorRef = ref(null)
const alertsRef = ref(null)
const managementRef = ref(null)
const retentionRef = ref(null)

function applyDeviceData(data) {
  mode.value = data && data.mode === 'demo' ? 'demo' : data && data.mode === 'prod' ? 'prod' : ''
  amqpListener.value = data && data.amqpListener ? data.amqpListener : null
  const offline = Number(data && data.offlineAfterSeconds)
  offlineAfterSeconds.value = Number.isFinite(offline) && offline > 0 ? offline : 60
  devices.value = data && Array.isArray(data.devices) ? data.devices : []
  rooms.value = data && Array.isArray(data.rooms) ? data.rooms : []
  slots.value = data && Array.isArray(data.slots) ? data.slots : []
}

async function loadDevices(options = {}) {
  const silent = options.silent === true
  const currentSeq = ++devicesSeq
  deviceController?.abort()
  deviceController = new AbortController()
  try {
    const data = await staffApi.get('/staff/devices', { signal: deviceController.signal })
    if (currentSeq !== devicesSeq) return false
    applyDeviceData(data || {})
    devicesLoaded.value = true
    devicesError.value = ''
    syncDeviceError.value = ''
    return true
  } catch (error) {
    if (error.name === 'CanceledError') return false
    if (currentSeq !== devicesSeq) return false
    const text = error.message || '设备数据加载失败，请稍后重试'
    if (silent) {
      syncDeviceError.value = '自动刷新设备失败：' + text
    } else {
      devicesError.value = text
      syncDeviceError.value = ''
    }
    return false
  }
}

async function loadRules() {
  try {
    const data = await staffApi.get('/staff/alert-rules')
    rules.value = Array.isArray(data) ? data : (data && Array.isArray(data.items) ? data.items : [])
  } catch (error) {
    if (error.name === 'CanceledError') return
    rules.value = []
  }
}

async function initialLoad() {
  loading.value = true
  try {
    await Promise.all([loadDevices(), loadRules()])
  } finally {
    loading.value = false
  }
}

async function refreshAll() {
  if (loading.value || refreshing.value) return
  refreshing.value = true
  try {
    await Promise.all([loadDevices(), loadRules()])
    if (activeTab.value === 'alerts') await alertsRef.value?.reload?.({ silent: false })
    if (activeTab.value === 'management') await managementRef.value?.reload?.()
    if (activeTab.value === 'retention') await retentionRef.value?.reload?.()
  } finally {
    refreshing.value = false
  }
}

async function pollOnce() {
  if (disposed || loading.value || refreshing.value || polling.value) return
  polling.value = true
  try {
    if (activeTab.value === 'monitor') {
      await loadDevices({ silent: true })
    } else if (activeTab.value === 'alerts') {
      await alertsRef.value?.reload?.({ silent: true })
    } else if (activeTab.value === 'management') {
      await loadDevices({ silent: true })
    }
    // 数据留存 Tab 不参与自动轮询
  } finally {
    polling.value = false
  }
}

function tick() {
  if (disposed || isHidden.value || !pollingEnabled.value) return
  pollOnce()
}

function switchTab(key) {
  if (activeTab.value === key) return
  if (TABS.some(tab => tab.key === key)) router.push({ path: route.path, query: { tab: key } })
}
watch(activeTab, key => {
  filterText.value = ''
  if (key === 'monitor' && !devicesLoaded.value) loadDevices()
})

function onVisibilityChange() {
  isHidden.value = document.hidden
}

function handleAlertNotification(payload) {
  if (disposed || !payload || payload.category !== 'ALERT') return
  const title = payload.title || '环境告警更新'
  const recovered = title.includes('恢复')
  ElNotification({
    title,
    message: payload.content || '',
    type: recovered ? 'success' : 'warning',
    duration: 5000
  })
  notificationStore.refresh()
  loadDevices({ silent: true })
  if (activeTab.value === 'alerts') alertsRef.value?.reload?.({ silent: true })
}

function scheduleSseReconnect() {
  if (disposed || sseReconnectTimer !== null) return
  sseReconnectTimer = setTimeout(() => {
    sseReconnectTimer = null
    if (!disposed) connectAlertStream()
  }, 5000)
}

async function connectAlertStream() {
  const token = getToken()
  if (disposed || !token) return
  sseController?.abort()
  sseController = new AbortController()
  try {
    const response = await fetch('/api/v1/staff/notifications/stream', {
      headers: { Authorization: 'Bearer ' + token, Accept: 'text/event-stream' },
      cache: 'no-store',
      signal: sseController.signal
    })
    if (!response.ok || !response.body) {
      sseConnected.value = false
      scheduleSseReconnect()
      return
    }
    sseConnected.value = true
    const reader = response.body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''
    while (!disposed) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      const blocks = buffer.split(/\r?\n\r?\n/)
      buffer = blocks.pop() || ''
      for (const block of blocks) {
        let eventName = 'message'
        const dataLines = []
        for (const line of block.split(/\r?\n/)) {
          if (line.startsWith('event:')) eventName = line.slice(6).trim()
          else if (line.startsWith('data:')) dataLines.push(line.slice(5).trim())
        }
        if (eventName === 'notification' && dataLines.length) {
          try {
            handleAlertNotification(JSON.parse(dataLines.join('\n')))
          } catch { /* ignore malformed frame */ }
        }
      }
    }
  } catch (error) {
    if (error && error.name === 'AbortError') return
  } finally {
    sseConnected.value = false
    if (!disposed) scheduleSseReconnect()
  }
}

function onDevicesChanged() {
  loadDevices()
}

function listenerLabel(state) {
  return LISTENER_LABELS[state] || state || '未知'
}

onMounted(async () => {
  await initialLoad()
  if (disposed) return
  document.addEventListener('visibilitychange', onVisibilityChange)
  pollTimer = setInterval(tick, POLL_INTERVAL)
  connectAlertStream()
})

onBeforeUnmount(() => {
  disposed = true
  if (pollTimer !== null) {
    clearInterval(pollTimer)
    pollTimer = null
  }
  if (sseReconnectTimer !== null) {
    clearTimeout(sseReconnectTimer)
    sseReconnectTimer = null
  }
  document.removeEventListener('visibilitychange', onVisibilityChange)
  deviceController?.abort()
  deviceController = null
  sseController?.abort()
  sseController = null
})
</script>

<template>
  <section class="iot" aria-labelledby="iot-title">
    <div class="pn-page-head iot-head">
      <div class="iot-title-wrap">
        <h3 id="iot-title" class="pn-page-title">设备与环境</h3>
        <p class="pn-page-desc">实时监测设备状态与环境数据，守护毛孩子的舒适与安全</p>
      </div>
      <div class="head-actions">
        <span v-if="sseConnected" class="sse-pill" title="已接入服务端 SSE 告警实时推送">● SSE 实时推送</span>
        <button type="button" class="secondary" :aria-pressed="!pollingEnabled" @click="pollingEnabled = !pollingEnabled">
          {{ pollingEnabled ? '● 自动刷新 · 5 秒　Ⅱ' : '▶ 恢复自动刷新' }}
        </button>
        <button type="button" class="secondary" :disabled="refreshing || loading" :aria-busy="refreshing || loading" @click="refreshAll">
          {{ refreshing || loading ? '刷新中…' : '刷新设备' }}
        </button>
        <el-button type="primary" @click="switchTab('management')">＋ 设备管理</el-button>
      </div>
    </div>

    <div class="iot-meta">
      <details v-if="mode || amqpListener"><summary>运行信息</summary><p v-if="mode" class="mode-line">
        当前环境：<strong>{{ mode === 'demo' ? '演示模式' : '正式模式' }}</strong>
        <span v-if="mode === 'demo'">（可注册模拟设备并切换上报场景）</span>
        <span v-else>（仅展示真实设备上报，不提供模拟场景）</span>
        <span> · 超过 {{ offlineAfterSeconds }} 秒未上报判定为离线</span>
      </p>
      <p v-if="amqpListener" class="pn-muted" data-testid="amqp-listener-status">
        AMQP 监听：<strong>{{ listenerLabel(amqpListener.state) }}</strong>
        <span v-if="amqpListener.state === 'RETRYING'"> · 第 {{ amqpListener.attempts }} 次失败，稍后自动重试</span>
        <span v-if="amqpListener.lastMessageAt"> · 最近消息 {{ formatShanghai(amqpListener.lastMessageAt, true) }}</span>
        <span v-else-if="amqpListener.state === 'CONNECTED'"> · 暂无新消息</span>
      </p></details>

      <nav class="pn-tabs" aria-label="设备监控分区">
        <button
          v-for="tab in TABS"
          :key="tab.key"
          type="button"
          class="pn-tab"
          :class="{ 'is-active': activeTab === tab.key }"
          :aria-pressed="activeTab === tab.key"
          @click="switchTab(tab.key)"
        >{{ tab.label }}</button>
        <el-input v-if="activeTab === 'monitor'" v-model="filterText" clearable placeholder="搜索设备、位置或编号…" aria-label="搜索设备" />
      </nav>
    </div>

    <p v-if="syncDeviceError" class="pn-alert error" role="alert" data-tone="danger">{{ syncDeviceError }}</p>

    <MonitorTab
      v-if="activeTab === 'monitor'"
      ref="monitorRef"
      :filter-text="filterText"
      :devices="devices"
      :rules="rules"
      :mode="mode"
      :offline-after-seconds="offlineAfterSeconds"
      :loaded="devicesLoaded"
      :loading="loading || refreshing"
      :error="devicesError"
      @retry="refreshAll"
      @alerts="switchTab('alerts')"
    />
    <AlertsTab v-else-if="activeTab === 'alerts'" ref="alertsRef" />
    <ManagementTab
      v-else-if="activeTab === 'management'"
      ref="managementRef"
      :devices="devices"
      :rooms="rooms"
      :slots="slots"
      :mode="mode"
      @refresh-devices="onDevicesChanged"
    />
    <RetentionTab v-else-if="activeTab === 'retention'" ref="retentionRef" :devices="devices" />
  </section>
</template>

<style scoped lang="scss">
.iot {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 20px;
  color: var(--pn-ink-900);
  font-size: 16px;
  line-height: 1.55;
  overflow-wrap: anywhere;
  text-align: left;
}
.iot-head { align-items: center; margin-bottom: 0; }
.head-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.iot-meta { display: grid; gap: 12px; }
.mode-line {
  padding: 12px 16px;
  border-radius: var(--pn-radius-control);
  background: var(--pn-brand-50);
  color: var(--pn-ink-600);
  strong { color: var(--pn-brand-900); }
}
.iot .head-actions button.secondary {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 44px;
  padding: 8px 16px;
  border: 1px solid var(--pn-line-control);
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface);
  color: var(--pn-brand-700);
  font: inherit;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
  &:enabled:hover {
    background: var(--pn-brand-50);
    border-color: var(--pn-brand-600);
  }
  &:disabled {
    background: var(--pn-surface-muted);
    border-color: var(--pn-line-soft);
    color: var(--pn-ink-500);
    cursor: not-allowed;
  }
}
.pn-alert.error {
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  font-size: 15px;
  color: var(--pn-danger-deep);
  border-left: 4px solid var(--pn-danger-fill);
}
.iot { gap:14px; }
.iot .iot-head { background:none; padding:0 4px; margin:0; }
.iot-title-wrap .pn-page-desc { margin:4px 0 0; }
.sse-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border-radius: 999px;
  background: #edf7f0;
  color: #1f6b3b;
  font-size: 12px;
  font-weight: 600;
}
.iot .head-actions button.secondary { background:transparent; border:0; font-size:13px; min-height:34px; padding:4px; }
.iot-meta { position:relative; gap:4px; }
.iot-meta details { order:2; font-size:12px; color:var(--pn-ink-600); }
.iot-meta summary { cursor:pointer; }
.iot-meta .pn-tabs { margin:0; background:#fffbf6; border-radius:16px; padding:7px 12px; align-items:center; display:flex; flex-wrap:wrap; }
.iot-meta .pn-tab { line-height:28px; border-radius:0; border-bottom:3px solid transparent; }
.iot-meta .pn-tab.is-active { background:transparent; border-bottom-color:#a44d22; box-shadow:none; }
.iot-meta .el-input { margin-left:auto; max-width:295px; }
</style>
