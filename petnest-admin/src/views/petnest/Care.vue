<script setup>
/**
 * Care.vue —— 照护工作台容器
 *
 * 职责：订单 / 日期选择、订单分页、打卡与发布等写操作编排、生命周期与竞态防护。
 * 展示区块在 ./care/ 子组件；异常照护与任务 / 记录 / 日报 / 照片加载编排下沉到
 * 同目录组合式函数（useIncidents / useCareLoader），请求仍走 staffApi，
 * 路径、时机与次数与原实现一致。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { staffApi, DEFAULT_PAGE_SIZE, idempotencyKey } from '@/utils/staffApi'
import PnPagination from '@/components/petnest/PnPagination.vue'
import { todayShanghai, compareShanghaiDay } from '@/utils/shanghaiTime'
import { useIncidents } from './care/useIncidents'
import { useCareLoader } from './care/useCareLoader'
import { usePublish } from './care/usePublish'
import CareControlsPanel from './care/CareControlsPanel.vue'
import CareQueuePanel from './care/CareQueuePanel.vue'
import CareTasksPanel from './care/CareTasksPanel.vue'
import CareRecordsPanel from './care/CareRecordsPanel.vue'
import CareReportsPanel from './care/CareReportsPanel.vue'
import CarePlanTemplatePanel from './care/CarePlanTemplatePanel.vue'
import CareCheckinDialog from './care/CareCheckinDialog.vue'
import CareIncidentsPanel from './care/CareIncidentsPanel.vue'
import CareAdjustDialog from './care/CareAdjustDialog.vue'
import CarePublishDialog from './care/CarePublishDialog.vue'

const props = defineProps({ token: String, canPublish: Boolean, active: Boolean, initialOrderId: String, initialDate: String })

// ---- 今日基准（上海时区，跨午夜 / 窗口重新聚焦时重算）----
const todayText = ref(todayShanghai())
function refreshToday() {
  const next = todayShanghai()
  if (next === todayText.value) return
  todayText.value = next
  if (date.value && compareShanghaiDay(date.value, next) < 0) date.value = next
}
function onVisibilityChange() { if (!document.hidden) refreshToday() }

const orders = ref([])
const orderId = ref(props.initialOrderId || '')
const orderPage = ref(1)
const orderPageSize = ref(DEFAULT_PAGE_SIZE)
const orderTotal = ref(0)
const selectedOrder = computed(() => orders.value.find(order => order.id === orderId.value))
const date = ref(/^\d{4}-\d{2}-\d{2}$/.test(props.initialDate || '') ? props.initialDate : todayText.value)

const error = ref('')
const busy = ref(false)

const {
  incidents: incidentList,
  incidentNotes,
  incidentForm,
  incidentBusy,
  reset: resetIncidents,
  resetNotes,
  setIncidentNote,
  createIncident,
  updateIncident
} = useIncidents({ orderId, error })

const {
  tasks,
  records,
  reports,
  photos,
  failedPhotos,
  loading,
  load,
  reset: resetCare,
  abort
} = useCareLoader({
  orderId,
  date,
  error,
  incidents: incidentList,
  resetIncidentNotes: resetNotes
})

const waiting = computed(() => tasks.value.filter(t => ['PENDING', 'NEEDS_REVIEW'].includes(t.status)).length)
const draftCount = computed(() => reports.value.filter(r => r.status === 'DRAFT').length)
const generating = ref(false)
const plans = ref([])
const templateId = ref('1')

const queue = ref([])
const queueError = ref(false)
const change = ref(null)

// ---- 打卡表单 ----
const manualSummary = ref('')
const taskToComplete = ref(null)

// 写操作幂等键：同一签名重试复用同一键
const keys = new Map()
let orderRequest = 0
let queueTimer
let todayTimer

async function refreshQueue() {
  try {
    queue.value = await staffApi.get('/staff/tasks/queue')
    queueError.value = false
  } catch {
    queueError.value = true
  }
}

function openTask(item) {
  orderId.value = item.order_id
  date.value = item.business_date
  if (!orders.value.some(o => o.id === item.order_id)) {
    orders.value.push({ id: item.order_id, orderNo: item.order_no, petName: item.pet_name, status: 'CHECKED_IN' })
  }
}

/** 到点待办行内直达打卡，消除三跳 */
function goCheckin(item) {
  openTask(item)
  startCompletion(item)
}

function openAdjust(task) {
  change.value = { id: task.id, version: task.version, time: '', reason: '', cancel: false }
}

async function saveChange() {
  await run(async () => {
    const { id, ...body } = change.value
    await staffApi.patch('/staff/tasks/' + id + '/schedule', body, { idempotencyKey: idempotencyKey() })
    change.value = null
    await Promise.all([load(), refreshQueue()])
  })
}

async function refreshOrders() {
  const request = ++orderRequest
  try {
    const result = await staffApi.get('/staff/orders', { params: { page: orderPage.value, size: orderPageSize.value } })
    if (request !== orderRequest) return
    const list = Array.isArray(result) ? result : (result.items || [])
    orders.value = list
    orderTotal.value = Array.isArray(result) ? list.length : (result.total ?? list.length)
    if (orderId.value && !list.some(order => order.id === orderId.value)) {
      orders.value = [{ id: orderId.value, orderNo: '订单 #' + orderId.value, petName: '', status: 'CHECKED_IN' }, ...list]
    }
  } catch (err) {
    if (request === orderRequest) error.value = err.message
  }
}

watch([orderId, date], () => {
  resetCare()
  resetIncidents()
  manualSummary.value = ''
  load()
})

async function run(action) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try { await action() }
  catch (err) { error.value = err.message }
  finally { busy.value = false }
}

async function write(path, body) {
  const signature = path + JSON.stringify(body)
  const key = keys.get(signature) || idempotencyKey()
  keys.set(signature, key)
  const result = await staffApi.post(path, body, { idempotencyKey: key })
  keys.delete(signature)
  return result
}

function startCompletion(task) {
  taskToComplete.value = task
  error.value = ''
}

function closeCompletion() {
  taskToComplete.value = null
}

async function uploadPhoto(file) {
  const form = new FormData()
  form.append('orderId', orderId.value)
  form.append('taskId', taskToComplete.value.id)
  form.append('file', file)
  const res = await staffApi.post('/staff/media', form, { idempotencyKey: idempotencyKey() })
  return res.mediaId
}

async function onComplete(payload) {
  await run(async () => {
    const task = taskToComplete.value
    let mid = payload.mediaId
    if (!mid) {
      if (!payload.file) throw Error('请先选择照护照片')
      mid = await uploadPhoto(payload.file)
    }
    await write('/staff/tasks/' + task.id + '/complete', { version: task.version, note: payload.note, mediaId: mid })
    taskToComplete.value = null
    await Promise.all([load(), refreshQueue()])
  })
}

async function generate() {
  await run(async () => {
    generating.value = true
    try {
      await write('/staff/orders/' + orderId.value + '/reports', { date: date.value })
      await load()
    } finally { generating.value = false }
  })
}

async function manualReport(summary) {
  await run(async () => {
    await write('/staff/orders/' + orderId.value + '/reports/manual', { date: date.value, summary })
    manualSummary.value = ''
    await load()
  })
}

const {
  publishTarget,
  publishSummary,
  publishBusy,
  publishError,
  publishDialogVisible,
  onOpenPublish,
  confirmPublish
} = usePublish({ load })

async function assign() {
  await run(async () => {
    await staffApi.put('/staff/orders/' + orderId.value + '/care-plan', { version: selectedOrder.value.version, templateId: Number(templateId.value) }, { idempotencyKey: idempotencyKey() })
    await refreshOrders()
  })
}

async function savePlan({ name, items }) {
  await run(async () => {
    if (!name.trim() || items.some(i => !i.label.trim() || !i.time || !/^[A-Z0-9_]{1,32}$/.test(i.code) || !Number.isInteger(i.intervalDays) || i.intervalDays < 1 || i.intervalDays > 30) || new Set(items.map(i => i.code)).size !== items.length) {
      throw Error('请填写名称、时间和 1 至 30 天的执行间隔，项目编码须为不重复的大写字母、数字或下划线')
    }
    const created = await staffApi.post('/staff/care-plans', { name, items }, { idempotencyKey: idempotencyKey() })
    plans.value = await staffApi.get('/staff/care-plans')
    templateId.value = created.id
  })
}

onMounted(async () => {
  refreshQueue()
  queueTimer = setInterval(refreshQueue, 60000)
  todayTimer = setInterval(refreshToday, 30000)
  document.addEventListener('visibilitychange', onVisibilityChange)
  if (orderId.value) load()
  try { plans.value = await staffApi.get('/staff/care-plans') }
  catch (err) { error.value = err.message }
})

watch(() => props.active, active => { if (active) refreshOrders() }, { immediate: true })

onBeforeUnmount(() => {
  clearInterval(queueTimer)
  clearInterval(todayTimer)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  abort()
})
</script>

<template>
  <section class="care" aria-labelledby="care-heading">
    <header class="care-banner">
      <svg viewBox="0 0 80 76" class="care-mark" aria-hidden="true">
        <g fill="currentColor" transform="rotate(-12 40 38)">
          <ellipse cx="14" cy="33" rx="7" ry="10" transform="rotate(-24 14 33)"/>
          <ellipse cx="30" cy="18" rx="8" ry="11"/><ellipse cx="50" cy="18" rx="8" ry="11"/>
          <ellipse cx="66" cy="33" rx="7" ry="10" transform="rotate(24 66 33)"/>
          <path d="M40 33C31 33 14 50 16 60S29 68 40 65 62 74 64 60 49 33 40 33Z"/>
          <path fill="white" d="M40 59 33 52C26 44 37 40 40 47 43 40 54 44 47 52Z"/>
        </g>
      </svg>
      <div class="care-identity">
        <h1 id="care-heading">照护与日报</h1>
        <p v-if="orderId && date">{{ selectedOrder?.petName || selectedOrder?.orderNo || '订单 #' + orderId }} · {{ date }}</p>
        <p v-else>选择寄养订单和日期，核对打卡记录并整理日报。</p>
      </div>
      <dl v-if="orderId && date && !error" class="care-stats" aria-label="所选订单当日概览">
        <div><dt>待处理任务</dt><dd>{{ loading ? '—' : waiting }}</dd></div>
        <div><dt>照护记录</dt><dd>{{ loading ? '—' : records.length }}</dd></div>
        <div><dt>待审核日报</dt><dd>{{ loading ? '—' : draftCount }}</dd></div>
      </dl>
    </header>
    <CareControlsPanel
      :orders="orders"
      :order-id="orderId"
      :date="date"
      :busy="busy"
      :loading="loading"
      @update:order-id="orderId = $event"
      @update:date="date = $event"
      @refresh="refreshOrders"
      @submit="load"
    />

    <PnPagination
      v-if="orderTotal > orderPageSize || orderPage > 1"
      v-model:page="orderPage"
      v-model:page-size="orderPageSize"
      :total="orderTotal"
      @change="refreshOrders"
    />
    <p v-if="error && !taskToComplete" class="care-error pn-alert" data-tone="danger" role="alert">{{ error }}</p>

    <CareQueuePanel
      :queue="queue"
      :queue-error="queueError"
      :busy="busy"
      @refresh="refreshQueue"
      @checkin="goCheckin"
    />

    <CareAdjustDialog
      :change="change"
      :busy="busy"
      :error="error"
      @save="saveChange"
      @close="change = null"
    />

    <CarePlanTemplatePanel :busy="busy" @save-plan="savePlan" />

    <div v-if="orderId && date" class="care-sections" :aria-busy="loading">
      <CareTasksPanel
        :tasks="tasks"
        :selected-order="selectedOrder"
        :plans="plans"
        :template-id="templateId"
        :busy="busy"
        :loading="loading"
        @update:template-id="templateId = $event"
        @start-completion="startCompletion"
        @adjust="openAdjust"
        @assign="assign"
      />

      <div class="care-evidence-grid">
        <CareRecordsPanel
          :records="records"
          :photos="photos"
          :failed-photos="failedPhotos"
          :loading="loading"
        />
        <CareReportsPanel
          :key="`${orderId}:${date}`"
          :reports="reports"
          :generating="generating"
          :loading="loading"
          :busy="busy"
          :can-publish="canPublish"
          :summary="manualSummary"
          @generate="generate"
          @manual-save="manualReport"
          @update:summary="manualSummary = $event"
          @open-publish="(report, summary) => onOpenPublish({ ...report, careDate: date, petName: selectedOrder?.petName, orderNo: selectedOrder?.orderNo || report.orderNo }, summary)"
        />
      </div>

      <CareIncidentsPanel
        :incidents="incidentList"
        :loading="loading"
        :incident-notes="incidentNotes"
        :incident-busy="incidentBusy"
        :form="incidentForm"
        @update:note="setIncidentNote"
        @update:form="incidentForm = $event"
        @create="createIncident"
        @update="updateIncident"
      />
    </div>
    <p v-else class="care-empty pn-empty care-empty-page">还没有选定照护对象。也可以从全店待办中直接进入打卡。</p>

    <CareCheckinDialog
      :task="taskToComplete"
      :pet-name="taskToComplete?.pet_name || selectedOrder?.petName"
      :error="error"
      :busy="busy"
      @close="closeCompletion"
      @complete="onComplete"
    />

    <CarePublishDialog
      :target="publishTarget"
      :summary="publishSummary"
      :pet-name="publishTarget?.petName"
      :error="publishError"
      :date="publishTarget?.careDate"
      :busy="publishBusy"
      @confirm="confirmPublish"
      @close="publishDialogVisible = false"
    />
  </section>
</template>

<style scoped lang="scss">
@use '@/assets/styles/petnest-warm-theme.scss' as warm;

.care {
  --care-brand: #{warm.$petnest-primary};
  --care-green: #{warm.$petnest-success};
  --care-amber: #{warm.$petnest-warning};
  --pn-ink-900: #{warm.$petnest-text-primary};
  --pn-brand-600: #{warm.$petnest-primary-dark};
  --pn-brand-50: #{warm.$petnest-primary-bg};
  --pn-radius-card: #{warm.$petnest-radius-lg};
  --pn-shadow-card: #{warm.$petnest-shadow-sm};
  --pn-line-soft: #{warm.$petnest-border};
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 16px;
  min-width: 0;
  color: var(--pn-ink-900);
}
.care-banner {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 22px 26px;
  border-radius: warm.$petnest-radius-xl;
  border: 1px solid var(--pn-line-soft);
  background: linear-gradient(110deg, var(--pn-surface-soft), var(--pn-brand-50));
}
.care-mark { width: 56px; flex: none; color: var(--care-brand); }
.care-identity { min-width: 0; overflow-wrap: anywhere; }
.care-identity h1 { margin: 0; font-size: 25px; line-height: 1.3; color: var(--pn-brand-900); }
.care-identity p { margin: 5px 0 0; font-size: 14px; color: var(--pn-ink-600); }
.care-stats { display: grid; grid-template-columns: repeat(3, 1fr); margin: 0 0 0 auto; text-align: center; flex: none; }
.care-stats div { padding: 0 clamp(12px, 2vw, 32px); border-left: 1px solid var(--pn-line-soft); }
.care-stats dt { color: var(--pn-ink-600); font-size: 13px; }
.care-stats dd { margin: 5px 0 0; font: 700 23px/1.2 var(--pn-font-mono); color: var(--pn-brand-600); }
.care-stats div:nth-child(2) dd { color: var(--pn-success-deep); }
.care :deep(.pn-card) { min-width: 0; border-color: var(--pn-line-soft); }
.care :deep(.care-title) { display: flex; gap: 8px; align-items: center; margin: 0; color: var(--pn-ink-900); font-size: 18px; font-weight: 650; }
.care :deep(.care-title svg) { width: 21px; height: 21px; color: var(--care-brand); }
.care :deep(.care-incidents) { grid-column: 1 / -1; }
.care :deep(.el-collapse-item__header) { padding-inline: 16px; background: var(--pn-surface-soft); color: var(--pn-brand-700); }
@media (max-width: 900px) {
  .care-banner { flex-wrap: wrap; padding: 16px; gap: 12px; }
  .care-identity { flex: 1; }
  .care-mark { width: 42px; }
  .care-stats { width: 100%; padding-top: 12px; border-top: 1px solid var(--pn-line-soft); }
  .care-stats div { padding-inline: 3px; }
  .care-stats div:first-child { border-left: none; }
}
.care :deep(.el-button + .el-button) { margin-left: 0; }

.care-error { margin: 0; }

/* ---------- 主体两列：任务 + 原始记录并排，日报整行 ---------- */
.care-sections { display: grid; grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr); gap: 16px; align-items: start; }
.care-evidence-grid { display: contents; }

/* ---------- 空态 ---------- */
.care-empty { margin: 0; color: var(--pn-ink-600); font-size: 14px; line-height: 20px; }
.care-empty-page { padding: 40px 20px; }

@media (max-width: 1100px) {
  .care-sections { grid-template-columns: minmax(0, 1fr); }
}
</style>
