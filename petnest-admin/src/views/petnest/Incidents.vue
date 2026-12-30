<script setup>
import { petAvatar } from '@/utils/petAvatar'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import staffApi from '@/utils/staffApi'
import useUserStore from '@/store/modules/user'
import { alertStateText, metricLabel, metricValueText } from './device/deviceUtils'

const props = defineProps({
  token: String,
  active: Boolean,
  initialOrderId: String,
  initialIncidentId: String
})
const PAGE_SIZE = 20
const categoryLabels = { REFUSAL: '拒食', VOMITING: '呕吐', DIARRHEA: '腹泻', INJURY: '外伤', TASK_OVERDUE: '任务超时', ENVIRONMENT_ALERT: '环境异常', OTHER: '其他' }
const user = useUserStore()
const canViewAlerts = computed(() => user.permissions.includes('staff:iot:manage'))
const statusLabels = { OPEN: '待处理', FOLLOWING: '跟进中', CLOSED: '已关闭' }
const filters = reactive({ status: '', category: '', from: '', to: '' })
const orderIdFilter = ref(props.initialOrderId || '')
const items = ref([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const error = ref('')
const message = ref('')
const handlers = ref([])
const activeIncident = ref(null)
const dialogError = ref('')
const detailError = ref('')
const detailLoading = ref(false)
const busy = ref(false)
const form = reactive({ note: '', followUpLocal: '', assigneeId: '' })
const timeFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
})
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)))
const timeText = value => (value ? timeFormat.format(new Date(value)) : '—')
const isDue = incident => incident.status !== 'CLOSED' && incident.followUpAt && new Date(incident.followUpAt).getTime() <= Date.now()
const statusPill = status => (status === 'OPEN' ? 'pill-hatch' : status === 'FOLLOWING' ? 'pill-info' : 'pill-mute')
const assignDirty = computed(() => {
  const current = activeIncident.value?.handlerId || ''
  return !!form.assigneeId && String(form.assigneeId) !== String(current)
})
let loadSeq = 0
let detailSeq = 0

function alertText(alert) {
  return [alert.deviceName, metricLabel(alert.metric), metricValueText(alert.openedValue, alert.metric), alertStateText(alert.state)].filter(Boolean).join(' · ')
}

/** 兼容原调用签名的薄适配：统一走 staffApi（自动 Bearer、401 跳登录、错误码归一化）。 */
async function api(path, options = {}) {
  const method = (options.method || 'GET').toUpperCase()
  const data = options.body ? (typeof options.body === 'string' ? JSON.parse(options.body) : options.body) : undefined
  return staffApi.request({ method, url: '/staff' + path, data })
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const params = new URLSearchParams({ page: String(page.value), size: String(PAGE_SIZE) })
    if (filters.status) params.set('status', filters.status)
    if (filters.category) params.set('category', filters.category)
    if (filters.from) params.set('from', filters.from)
    if (filters.to) params.set('to', filters.to)
    if (orderIdFilter.value) params.set('orderId', orderIdFilter.value)
    const data = await api('/care/incidents?' + params.toString())
    if (seq !== loadSeq) return
    items.value = data.items || []
    total.value = data.total || 0
    if (page.value > totalPages.value) {
      page.value = totalPages.value
      await load()
    }
  } catch (e) {
    if (seq === loadSeq) error.value = e.code === 'INVALID_REQUEST' ? '筛选条件不合法，请检查日期范围' : '异常列表加载失败，请重试'
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function loadHandlers() {
  try {
    const data = await api('/care/incidents/handlers')
    handlers.value = data.items || []
  } catch {}
}

function applyFilters() {
  page.value = 1
  message.value = ''
  load()
}

function resetFilters() {
  filters.status = ''
  filters.category = ''
  filters.from = ''
  filters.to = ''
  orderIdFilter.value = ''
  applyFilters()
}

function clearOrderFilter() {
  orderIdFilter.value = ''
  applyFilters()
}

function goPage(next) {
  if (loading.value) return
  page.value = next
  load()
}

function toLocalInput(iso) {
  if (!iso) return ''
  const value = new Date(iso)
  const pad = n => String(n).padStart(2, '0')
  return `${value.getFullYear()}-${pad(value.getMonth() + 1)}-${pad(value.getDate())}T${pad(value.getHours())}:${pad(value.getMinutes())}`
}

function fromLocalInput(value) {
  return value ? new Date(value).toISOString() : null
}

function syncForm(incident) {
  form.note = incident.handlingNote || ''
  form.followUpLocal = toLocalInput(incident.followUpAt)
  form.assigneeId = incident.handlerId || ''
}

function openHandling(incident) {
  activeIncident.value = incident
  dialogError.value = ''
  syncForm(incident)
}

function closeHandling() {
  if (busy.value) return
  activeIncident.value = null
  dialogError.value = ''
}

function replaceIncident(updated) {
  const index = items.value.findIndex(item => item.id === updated.id)
  if (index >= 0) items.value[index] = updated
  activeIncident.value = updated
  syncForm(updated)
}

async function assign(incident) {
  if (busy.value || !assignDirty.value) return
  busy.value = true
  dialogError.value = ''
  try {
    const updated = await api('/care/incidents/' + incident.id + '/assign', {
      method: 'PATCH',
      body: JSON.stringify({ version: incident.version, assigneeId: Number(form.assigneeId) })
    })
    replaceIncident(updated)
    message.value = '责任人已分配'
  } catch (e) {
    dialogError.value = e.code === 'VERSION_CONFLICT' ? '记录已变化，请刷新后重试'
      : e.code === 'INCIDENT_CLOSED' ? '异常已关闭，不能再分配'
        : e.code === 'INVALID_ASSIGNEE' ? '请选择有效的在岗员工' : (e.message || '责任人分配失败，请重试')
  } finally {
    busy.value = false
  }
}

async function updateStatus(status) {
  const incident = activeIncident.value
  if (!incident || busy.value) return
  dialogError.value = ''
  const note = (form.note || '').trim()
  if (!note) {
    dialogError.value = '请先填写处理/跟进说明'
    return
  }
  busy.value = true
  try {
    const updated = await api('/care/incidents/' + incident.id, {
      method: 'PATCH',
      body: JSON.stringify({ version: incident.version, status, handlingNote: note, followUpAt: fromLocalInput(form.followUpLocal) })
    })
    activeIncident.value = updated
    syncForm(updated)
    message.value = status === 'CLOSED' ? '异常已关闭' : '已标记为跟进中'
    await load()
  } catch (e) {
    dialogError.value = e.code === 'HANDLING_NOTE_REQUIRED' ? '请先填写处理/跟进说明'
      : e.code === 'VERSION_CONFLICT' ? '记录已变化，请刷新后重试'
        : e.code === 'INCIDENT_CLOSED' ? '异常已关闭，无法重复操作' : (e.message || '异常保存失败，请重试')
  } finally {
    busy.value = false
  }
}

async function openInitialIncident() {
  const seq = ++detailSeq
  const id = props.initialIncidentId
  detailError.value = ''
  detailLoading.value = !!id
  activeIncident.value = null
  if (!id) return
  try {
    const incident = await api('/care/incidents/' + encodeURIComponent(id))
    if (seq === detailSeq) openHandling(incident)
  } catch (e) {
    if (seq === detailSeq) detailError.value = e.message || '异常详情加载失败'
  } finally {
    if (seq === detailSeq) detailLoading.value = false
  }
}

onMounted(async () => {
  loadHandlers()
  await load()
})
watch(() => props.initialIncidentId, openInitialIncident, { immediate: true })
watch(() => props.initialOrderId, id => { orderIdFilter.value = id || ''; applyFilters() })
watch(() => props.active, active => { if (active) load() })
</script>

<template>
  <section class="incidents-page" aria-labelledby="incidents-title">
    <header class="pn-card incidents-head">
      <div>
        <p class="pn-eyebrow">照护质控</p>
        <h2 id="incidents-title" class="pn-card-title">异常照护</h2>
        <p class="pn-muted">异常记录仅供门店内部跟进，不默认推送给主人；逾期未关闭的异常会提醒责任人。</p>
      </div>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </header>

    <p v-if="error" class="pn-alert" data-tone="danger" role="alert">{{ error }}</p>
    <p v-if="detailLoading" role="status">正在读取关联异常…</p>
    <p v-if="detailError" class="pn-alert" data-tone="danger" role="alert">
      {{ detailError }} <el-button link @click="openInitialIncident">重试</el-button>
    </p>
    <p v-if="message" class="pn-alert" role="status">{{ message }}</p>

    <section class="pn-card incidents-filters" aria-label="异常筛选">
      <label class="pn-field">状态
        <el-select v-model="filters.status" @change="applyFilters">
          <el-option value="" label="全部状态" />
          <el-option v-for="(label, code) in statusLabels" :key="code" :value="code" :label="label" />
        </el-select>
      </label>
      <label class="pn-field">类型
        <el-select v-model="filters.category" @change="applyFilters">
          <el-option value="" label="全部类型" />
          <el-option v-for="(label, code) in categoryLabels" :key="code" :value="code" :label="label" />
        </el-select>
      </label>
      <label class="pn-field">开始日期
        <el-date-picker v-model="filters.from" type="date" value-format="YYYY-MM-DD" placeholder="开始日期" @change="applyFilters" />
      </label>
      <label class="pn-field">结束日期
        <el-date-picker v-model="filters.to" type="date" value-format="YYYY-MM-DD" placeholder="结束日期" @change="applyFilters" />
      </label>
      <el-button @click="resetFilters">重置筛选</el-button>
      <span v-if="orderIdFilter" class="pill pill-indigo-line incidents-chip">仅看订单 #{{ orderIdFilter }}<button type="button" aria-label="清除订单筛选" @click="clearOrderFilter">×</button></span>
    </section>

    <section class="pn-card incidents-body" :aria-busy="loading">
      <div class="incidents-summary">
        <strong>共 {{ total }} 条异常记录</strong>
        <span class="pn-muted">第 {{ page }} / {{ totalPages }} 页</span>
      </div>
      <p v-if="loading && !items.length" class="pn-empty">正在读取异常记录…</p>
      <div v-else-if="!items.length" class="pn-empty">当前筛选条件下没有异常记录</div>
      <div v-else class="incidents-table-wrap">
        <table class="incidents-table pn-ledger">
          <thead>
            <tr>
              <th scope="col">异常情况</th>
              <th scope="col">宠物 / 订单</th>
              <th scope="col">报告时间</th>
              <th scope="col">状态</th>
              <th scope="col">责任人</th>
              <th scope="col">跟进到期</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in items" :key="item.id">
              <td class="incident-detail">
                <strong>{{ categoryLabels[item.category] || item.category }}</strong>
                <small>{{ item.description }}</small>
                <small v-if="item.alertSummary">{{ alertText(item.alertSummary) }}</small>
                <small v-if="item.handlingNote">处理说明：{{ item.handlingNote }}</small>
              </td>
              <td>
                <div class="pn-pet-line">
                  <img v-if="petAvatar(item)" class="pn-pet-thumb" :src="petAvatar(item)" alt="" />
                  <div><strong>{{ item.petName || '—' }}</strong><small class="incident-pet">{{ item.orderNo || '#' + item.orderId }}</small></div>
                </div>
              </td>
              <td class="pn-ledger__time">{{ timeText(item.reportedAt) }}</td>
              <td><span class="pill" :class="statusPill(item.status)">{{ statusLabels[item.status] || item.status }}</span></td>
              <td>{{ item.handlerName || (item.handlerId ? '员工 #' + item.handlerId : '未分配') }}</td>
              <td>
                <template v-if="item.followUpAt">
                  <span class="pn-ledger__time">{{ timeText(item.followUpAt) }}</span>
                  <small v-if="isDue(item)" class="incident-due">已到期</small>
                </template>
                <span v-else class="pn-muted">未设置</span>
              </td>
              <td><el-button link type="primary" @click="openHandling(item)">{{ item.status === 'CLOSED' ? '查看' : '处理' }}</el-button></td>
            </tr>
          </tbody>
        </table>
      </div>
      <div class="incidents-pager">
        <span class="pn-muted">第 {{ page }} / {{ totalPages }} 页 · 共 {{ total }} 条</span>
        <div>
          <el-button :disabled="loading || page <= 1" @click="goPage(page - 1)">上一页</el-button>
          <el-button :disabled="loading || page >= totalPages" @click="goPage(page + 1)">下一页</el-button>
        </div>
      </div>
    </section>

    <el-dialog
      :model-value="!!activeIncident"
      title="处理异常照护"
      width="min(94vw, 680px)"
      destroy-on-close
      :close-on-click-modal="!busy"
      :close-on-press-escape="!busy"
      :show-close="!busy"
      @update:model-value="visible => { if (!visible) closeHandling() }"
    >
      <div v-if="activeIncident" class="incident-dialog">
        <dl class="incident-facts">
          <div><dt>订单 / 宠物</dt><dd>{{ activeIncident.orderNo || '#' + activeIncident.orderId }} · {{ activeIncident.petName || '—' }}</dd></div>
          <div><dt>异常类型</dt><dd>{{ categoryLabels[activeIncident.category] || activeIncident.category }}</dd></div>
          <div><dt>当前状态</dt><dd><span class="pill" :class="statusPill(activeIncident.status)">{{ statusLabels[activeIncident.status] || activeIncident.status }}</span></dd></div>
          <div><dt>报告时间</dt><dd>{{ timeText(activeIncident.reportedAt) }}</dd></div>
          <div><dt>当前责任人</dt><dd>{{ activeIncident.handlerName || (activeIncident.handlerId ? '员工 #' + activeIncident.handlerId : '未分配') }}</dd></div>
          <div><dt>跟进到期</dt><dd>{{ timeText(activeIncident.followUpAt) }}<span v-if="isDue(activeIncident)" class="incident-due"> · 已到期</span></dd></div>
        </dl>
        <p class="incident-description">{{ activeIncident.description }}</p>
        <p v-if="activeIncident.alertSummary" class="pn-muted">关联环境告警：{{ alertText(activeIncident.alertSummary) }}</p>
        <router-link v-if="canViewAlerts && activeIncident.alertEventId"
          :to="{ path: '/petnest/devices', query: { tab: 'alerts', alertId: activeIncident.alertEventId } }">查看原告警</router-link>
        <p v-if="activeIncident.handlingNote" class="pn-muted">最近处理说明：{{ activeIncident.handlingNote }}</p>
        <p v-if="dialogError" class="pn-alert" data-tone="danger" role="alert">{{ dialogError }}</p>

        <template v-if="activeIncident.status !== 'CLOSED'">
          <div class="incident-assign">
            <label class="pn-field">责任人
              <el-select v-model="form.assigneeId" :disabled="busy">
                <el-option value="" label="未分配" />
                <el-option v-for="handler in handlers" :key="handler.id" :value="handler.id" :label="handler.name + '（' + handler.username + '）'" />
              </el-select>
            </label>
            <el-button :disabled="busy || !assignDirty" :loading="busy" @click="assign(activeIncident)">保存责任人</el-button>
          </div>
          <label class="pn-field">处理 / 跟进说明
            <el-input v-model="form.note" type="textarea" :rows="3" maxlength="1000" :disabled="busy" placeholder="填写已采取的措施与观察结果" />
          </label>
          <label class="pn-field">下次跟进时间
            <el-date-picker v-model="form.followUpLocal" type="datetime" value-format="YYYY-MM-DDTHH:mm" format="YYYY-MM-DD HH:mm" placeholder="可选：选择下次跟进时间" :disabled="busy" />
          </label>
          <p class="pn-muted">设置跟进时间后，到点会向责任人发送站内提醒；未分配责任人时提醒全部在岗员工。</p>
        </template>
        <p v-else class="pn-muted">异常已于 {{ timeText(activeIncident.closedAt) }} 关闭。</p>
      </div>
      <template #footer>
        <el-button :disabled="busy" @click="closeHandling">关闭</el-button>
        <template v-if="activeIncident && activeIncident.status !== 'CLOSED'">
          <el-button v-if="activeIncident.status === 'OPEN'" :disabled="busy" @click="updateStatus('FOLLOWING')">标记跟进</el-button>
          <el-button type="primary" :loading="busy" @click="updateStatus('CLOSED')">关闭异常</el-button>
        </template>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.incidents-page { display: grid; gap: 16px; min-width: 0; }
.incidents-page :deep(.el-button + .el-button) { margin-left: 0; }
.incidents-head { display: flex; justify-content: space-between; align-items: flex-start; flex-wrap: wrap; gap: 12px 24px; padding: 20px 24px; }
.incidents-head .pn-muted { margin: 6px 0 0; font-size: 13px; }
.incidents-filters { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 12px 16px; padding: 16px 24px; }
.incidents-filters .pn-field { min-width: 150px; }
.incidents-filters .pn-field :deep(.el-select),
.incidents-filters .pn-field :deep(.el-date-editor.el-input) { width: 100%; }
.incidents-chip { display: inline-flex; align-items: center; gap: 6px; align-self: center; }
.incidents-chip button { border: 0; background: transparent; color: inherit; font-size: 15px; line-height: 1; cursor: pointer; padding: 0 2px; }
.incidents-body { padding: 18px 24px; display: grid; gap: 12px; }
.incidents-summary { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 13px; }
.incidents-summary strong { color: var(--pn-ink-900); font-size: 14px; }
.incidents-table-wrap { overflow-x: auto; }
.incidents-table { width: 100%; border-collapse: collapse; font-size: 13px; }
.incidents-table th { padding: 8px 10px; text-align: left; color: var(--pn-ink-500); font-weight: 600; white-space: nowrap; border-bottom: 1px solid var(--pn-line-soft); }
.incidents-table td { padding: 10px; vertical-align: top; border-bottom: 1px solid var(--pn-line-soft); color: var(--pn-ink-700); }
.incidents-table tr:last-child td { border-bottom: 0; }
.incident-detail { min-width: 220px; }
.incident-detail strong { display: block; color: var(--pn-ink-900); }
.incident-detail small { display: block; margin-top: 3px; color: var(--pn-ink-600); line-height: 1.5; overflow-wrap: anywhere; }
.incident-pet { display: block; margin-top: 2px; color: var(--pn-ink-500); }
.incident-due { display: inline-block; margin-left: 4px; color: var(--pn-danger); font-weight: 700; }
.incidents-pager { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 10px; }
.incident-dialog { display: grid; gap: 12px; }
.incident-facts { display: grid; grid-template-columns: repeat(auto-fit, minmax(190px, 1fr)); gap: 10px 16px; margin: 0; padding: 14px 16px; border: 1px solid var(--pn-line-soft); border-radius: var(--pn-radius-control); background: var(--pn-brand-50); }
.incident-facts dt { color: var(--pn-ink-500); font-size: 12px; }
.incident-facts dd { margin: 3px 0 0; color: var(--pn-ink-900); font-size: 14px; font-weight: 600; }
.incident-description { margin: 0; padding: 12px 14px; border-left: 3px solid var(--pn-brand-600); background: var(--pn-surface); color: var(--pn-ink-900); line-height: 1.6; overflow-wrap: anywhere; }
.incident-assign { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 10px 12px; }
.incident-assign .pn-field { flex: 1 1 240px; }
.incident-dialog .pn-field { display: grid; gap: 4px; font-size: 13px; color: var(--pn-ink-600); }
.incident-dialog .pn-field :deep(.el-select),
.incident-dialog .pn-field :deep(.el-date-editor.el-input) { width: 100%; }
.incident-dialog .pn-field :deep(.el-textarea__inner) { min-height: 84px; }
@media (max-width: 640px) {
  .incidents-filters .pn-field { flex: 1 1 140px; min-width: 0; }
}
</style>
