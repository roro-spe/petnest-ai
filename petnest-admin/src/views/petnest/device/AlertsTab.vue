<script setup>
/**
 * 告警中心 Tab：待处理告警行内“确认处理”（带处理备注，PATCH/POST 带乐观锁 version）；
 * 已恢复告警保留邮戳样式；分页走 PnPagination。
 * 竞态防护：请求序号 + AbortController；主动中止（CanceledError）不提示。
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { staffApi, DEFAULT_PAGE_SIZE, idempotencyKey } from '@/utils/staffApi'
import { formatShanghai } from '@/utils/shanghaiTime'
import PnPagination from '@/components/petnest/PnPagination.vue'
import PnConfirmDialog from '@/components/petnest/PnConfirmDialog.vue'
import useUserStore from '@/store/modules/user'
import {
  metricLabel,
  sourceLabel,
  metricValueText,
  closeReasonLabel,
  alertStateText
} from './deviceUtils'

const route = useRoute()
const router = useRouter()
const user = useUserStore()
const canCare = computed(() => user.permissions.includes('staff:care:manage'))
const targetId = computed(() => typeof route.query.alertId === 'string' ? route.query.alertId : '')
const alerts = ref([])
const visibleAlerts = computed(() => targetId.value ? alerts.value.filter(alert => String(alert.id) === targetId.value) : alerts.value)
const total = ref(0)
const page = ref(1)
const pageSize = ref(DEFAULT_PAGE_SIZE)
const state = ref('')

const loaded = ref(false)
const loading = ref(false)
const loadError = ref('')
const syncError = ref('')
const message = ref('')

const ackNotes = ref({})
const ackErrors = ref({})
const ackingId = ref('')
const pendingIncident = ref(null)
const incidentNote = ref('')
const incidentBusy = ref(false)
const incidentError = ref('')
const incidentVisible = computed({
  get: () => !!pendingIncident.value,
  set: show => { if (!show && !incidentBusy.value) pendingIncident.value = null }
})

let seq = 0
let controller = null

function setAckError(id, text) {
  ackErrors.value = { ...ackErrors.value, [id]: text }
}

function clearAckError(id) {
  if (!(id in ackErrors.value)) return
  const next = { ...ackErrors.value }
  delete next[id]
  ackErrors.value = next
}

async function reload(options = {}) {
  const silent = options.silent === true
  const currentSeq = ++seq
  controller?.abort()
  controller = new AbortController()
  loading.value = true
  message.value = ''
  try {
    const data = targetId.value ? { items: [await staffApi.get('/staff/alerts/' + encodeURIComponent(targetId.value), {
      signal: controller.signal
    })] } : await staffApi.get('/staff/alerts', {
      params: { state: state.value || undefined, page: page.value, size: pageSize.value },
      signal: controller.signal
    })
    if (currentSeq !== seq) return
    const items = data && Array.isArray(data.items) ? data.items : []
    const totalNumber = Number(data && data.total)
    total.value = Number.isFinite(totalNumber) ? totalNumber : items.length
    if (page.value > 1 && items.length === 0 && total.value > 0) {
      page.value = 1
      await reload(options)
      return
    }
    alerts.value = items
    loaded.value = true
    loadError.value = ''
    syncError.value = ''
  } catch (error) {
    if (error.name === 'CanceledError') return
    if (currentSeq !== seq) return
    const text = error.message || '告警记录加载失败，请稍后重试'
    if (silent) {
      syncError.value = '自动刷新告警失败：' + text
    } else {
      loadError.value = text
      syncError.value = ''
    }
  } finally {
    if (currentSeq === seq) loading.value = false
  }
}

function onStateChange() {
  page.value = 1
  alerts.value = []
  total.value = 0
  loaded.value = false
  loadError.value = ''
  syncError.value = ''
  message.value = ''
  reload()
}

function onPageChange({ page: nextPage, pageSize: nextSize }) {
  page.value = nextPage
  pageSize.value = nextSize
  message.value = ''
  reload()
}

async function acknowledgeAlert(alert) {
  if (!alert || ackingId.value) return
  const id = alert.id
  const note = String(ackNotes.value[id] || '').trim()
  message.value = ''
  if (!note) {
    setAckError(id, '请先填写处理说明，再点击“确认处理”')
    return
  }
  clearAckError(id)
  ackingId.value = id
  try {
    await staffApi.post('/staff/alerts/' + encodeURIComponent(id) + '/ack', {
      version: alert.version,
      note
    }, { idempotencyKey: idempotencyKey() })
    ackNotes.value = { ...ackNotes.value, [id]: '' }
    await reload({ silent: true })
    message.value = '告警已确认处理。'
  } catch (error) {
    if (error.name === 'CanceledError') return
    const text = error.message || '确认处理失败，请稍后重试'
    // 乐观锁 / 已被他人确认：刷新列表并让店员核对，不直接覆盖
    if (error.code === 'VERSION_CONFLICT' || error.code === 'ALREADY_ACKNOWLEDGED') {
      await reload({ silent: true })
      clearAckError(id)
      message.value = text
    } else {
      setAckError(id, text)
    }
  } finally {
    if (ackingId.value === id) ackingId.value = ''
  }
}

function startIncident(alert, order) {
  pendingIncident.value = { alert, order }
  incidentNote.value = '环境告警：' + (alert.deviceName || '设备') + ' · ' + metricLabel(alert.metric) + ' ' + metricValueText(alert.openedValue, alert.metric)
  incidentError.value = ''
}

async function createIncident() {
  if (!canCare.value || incidentBusy.value || !incidentNote.value.trim() || !pendingIncident.value) return
  const draft = pendingIncident.value
  const { alert, order } = draft
  const description = incidentNote.value.trim()
  if (!draft.key || draft.lastDescription !== description) {
    draft.key = idempotencyKey()
    draft.lastDescription = description
  }
  incidentBusy.value = true
  incidentError.value = ''
  try {
    const incident = await staffApi.post('/staff/care/incidents', {
      orderId: order.orderId,
      alertEventId: alert.id,
      category: 'ENVIRONMENT_ALERT',
      description
    }, { idempotencyKey: draft.key })
    pendingIncident.value = null
    await router.push({ path: '/petnest/incidents', query: { incidentId: incident.id } })
  } catch (error) {
    if (error.code === 'INCIDENT_ALREADY_LINKED') {
      pendingIncident.value = null
      await reload({ silent: true })
      message.value = '此订单已有待处理的关联异常，请查看关联异常。'
    } else {
      incidentError.value = error.message || '创建异常工单失败，请重试'
    }
  } finally {
    incidentBusy.value = false
  }
}

watch(targetId, () => {
  alerts.value = []
  loaded.value = false
  loadError.value = ''
  page.value = 1
  reload()
}, { immediate: true })

onBeforeUnmount(() => {
  controller?.abort()
  controller = null
})

defineExpose({ reload })
</script>

<template>
  <section class="pn-card" aria-labelledby="alerts-title">
    <div class="pn-card-head">
      <h4 id="alerts-title" class="pn-card-title">告警记录</h4>
      <span v-if="loaded" class="pn-muted">共 {{ total }} 条</span>
    </div>

    <div class="pn-toolbar">
      <div v-if="!targetId" class="pn-field filter-field">
        <label for="alert-state">告警状态</label>
        <el-select id="alert-state" v-model="state" name="state" @change="onStateChange">
          <el-option value="" label="全部" />
          <el-option value="OPEN" label="待处理" />
          <el-option value="CLOSED" label="已关闭" />
        </el-select>
      </div>
    </div>

    <p v-if="syncError" class="pn-alert error" role="alert" data-tone="danger">{{ syncError }}</p>
    <p v-if="loadError" class="pn-alert error" role="alert" data-tone="danger">
      <span>{{ loadError }}</span>
      <button type="button" class="secondary" :disabled="loading" @click="reload()">重试</button>
    </p>
    <p v-if="loading && !loaded" class="pn-empty" role="status"><span>正在加载告警…</span></p>
    <p v-else-if="loaded && !alerts.length && !loadError" class="pn-empty" role="status"><span>暂无告警记录。</span></p>
    <p v-if="message" class="pn-alert success" role="status" data-tone="success">{{ message }}</p>

    <p v-if="targetId"><router-link :to="{ path: route.path, query: { tab: 'alerts' } }">查看全部告警</router-link></p>
    <div v-if="visibleAlerts.length" class="alert-list">
      <article
        v-for="alert in visibleAlerts"
        :key="alert.id"
        class="alert-item"
        :class="'alert-state-' + String(alert.state || 'unknown').toLowerCase()"
        :data-alert-id="alert.id"
        :data-alert-state="alert.state"
      >
        <div class="card-head">
          <strong class="alert-rule">{{ alert.ruleName || alert.ruleCode || '告警规则' }}</strong>
          <span class="pn-tag" :data-tone="alert.state === 'OPEN' ? 'danger' : 'success'">{{ alertStateText(alert.state) }}</span>
          <span v-if="alert.acknowledged" class="pn-tag" data-tone="success">已确认</span>
          <span v-else class="pn-tag" data-tone="warning">未确认</span>
          <span v-if="alert.state === 'CLOSED'" class="pn-stamp" :data-tone="alert.closeReason === 'RECOVERED' ? 'recovered' : ''">
            {{ closeReasonLabel(alert.closeReason) || '已关闭' }}
          </span>
        </div>

        <p class="meta">规则编码 {{ alert.ruleCode || '—' }} · 指标 {{ metricLabel(alert.metric) }}</p>
        <p class="meta">
          设备 {{ alert.deviceName || '—' }}<span v-if="alert.externalId">（{{ alert.externalId }}）</span> · 来源 {{ sourceLabel(alert.source) }}
        </p>
        <p class="alert-values">触发值 <strong>{{ metricValueText(alert.openedValue, alert.metric) }}</strong> / 阈值 {{ metricValueText(alert.threshold, alert.metric) }}</p>
        <p class="meta">
          打开时间：{{ alert.openedAt ? formatShanghai(alert.openedAt, true) : '—' }} ·
          关闭时间：{{ alert.closedAt ? formatShanghai(alert.closedAt, true) : (alert.state === 'CLOSED' ? '—' : '尚未关闭') }}
          <span v-if="alert.closeReason">（{{ closeReasonLabel(alert.closeReason) }}）</span>
        </p>
        <div class="ack-info">
          <strong>受影响宠物 / 订单</strong>
          <p v-if="!Array.isArray(alert.affectedOrders)" class="pn-muted">影响范围暂不可用</p>
          <p v-else-if="!alert.affectedOrders.length" class="pn-muted">当前无在住宠物</p>
          <div v-for="order in alert.affectedOrders" :key="order.orderId">
            <p>{{ order.petName || '宠物' }} · {{ order.orderNo || '#' + order.orderId }}<template v-if="order.slotCode"> · {{ order.slotCode }}</template><template v-if="order.ownerName"> · {{ order.ownerName }}</template></p>
            <template v-if="canCare">
              <router-link v-if="order.linkedIncidentId" :to="{ path: '/petnest/incidents', query: { incidentId: order.linkedIncidentId } }">查看关联异常</router-link>
              <el-button v-else link type="primary" @click="startIncident(alert, order)">转异常照护跟进</el-button>
              <el-button link type="primary" @click="router.push({ path: '/petnest/care', query: { orderId: order.orderId } })">查看订单照护</el-button>
            </template>
          </div>
        </div>

        <div v-if="alert.acknowledged" class="ack-info">
          <p>确认人：{{ alert.acknowledgedByName || alert.acknowledgedBy || '—' }}</p>
          <p>确认时间：{{ alert.acknowledgedAt ? formatShanghai(alert.acknowledgedAt, true) : '—' }}</p>
          <p>处理备注：{{ alert.ackNote || '无' }}</p>
        </div>

        <div v-else class="ack-form">
          <label :for="'ack-note-' + alert.id">处理说明</label>
          <textarea
            :id="'ack-note-' + alert.id"
            v-model="ackNotes[alert.id]"
            name="ackNote"
            rows="2"
            maxlength="500"
            placeholder="请填写处理说明（必填），再点击“确认处理”"
          ></textarea>
          <p v-if="ackErrors[alert.id]" class="pn-alert error" role="alert" data-tone="danger">{{ ackErrors[alert.id] }}</p>
          <button type="button" :disabled="!!ackingId" :aria-busy="ackingId === alert.id" @click="acknowledgeAlert(alert)">确认处理</button>
        </div>
      </article>
    </div>

    <PnPagination
      v-if="loaded && !targetId"
      v-model:page="page"
      v-model:page-size="pageSize"
      :total="total"
      @change="onPageChange"
    />
    <PnConfirmDialog v-model="incidentVisible" title="转异常照护跟进" confirm-text="创建异常工单"
      :description="pendingIncident?.order.orderNo || ''" :loading="incidentBusy" :disable-confirm="!incidentNote.trim()" @confirm="createIncident">
      <label class="pn-field">异常描述
        <el-input v-model="incidentNote" type="textarea" maxlength="500" :disabled="incidentBusy" />
      </label>
      <p v-if="incidentError" class="pn-alert" data-tone="danger" role="alert">{{ incidentError }}</p>
    </PnConfirmDialog>
    <p v-if="loaded" class="pn-muted foot-hint">确认处理后自动刷新。切换到后台或手动暂停时停止刷新。</p>
  </section>
</template>

<style scoped lang="scss">
.filter-field { max-width: 260px; }
.alert-list {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(440px, 100%), 1fr));
  gap: 16px;
}
.alert-item {
  min-width: 0;
  padding: 18px;
  border: 1px solid var(--pn-line-soft);
  border-left-width: 4px;
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface);
  &.alert-state-open { border-left-color: var(--pn-danger-fill); }
  &.alert-state-closed { border-left-color: var(--pn-success); }
}
.card-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  strong { margin-right: auto; font-size: 17px; }
}
.meta, .alert-values { margin-top: 8px; color: var(--pn-ink-600); font-size: 14px; line-height: 1.65; }
.alert-values strong { font-size: 17px; color: var(--pn-ink-900); }
.ack-form, .ack-info {
  display: grid;
  gap: 8px;
  margin-top: 14px;
  padding-top: 14px;
  border-top: 1px dashed var(--pn-line-soft);
}
.ack-form textarea { min-height: 76px; }
.ack-form label { font-size: 14px; font-weight: 600; }
.ack-form button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 44px;
  min-width: 120px;
  padding: 8px 16px;
  border: 1px solid var(--pn-brand-600);
  border-radius: var(--pn-radius-control);
  background: var(--pn-brand-600);
  color: var(--pn-ink-invert);
  font: inherit;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
  &:enabled:hover { background: var(--pn-brand-700); }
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
.pn-alert.success { color: var(--pn-success-deep); }
.foot-hint { margin-top: 8px; }
</style>
