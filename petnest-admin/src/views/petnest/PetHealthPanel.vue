<script setup>
import { petAvatar } from '@/utils/petAvatar'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { staffApi, idempotencyKey } from '@/utils/staffApi'
import PnConfirmDialog from '@/components/petnest/PnConfirmDialog.vue'

const props = defineProps({ token: String, petId: [String, Number], petName: String })
const emit = defineEmits(['changed'])
const HISTORY_SIZE = 20
const MAX_ATTACHMENT_BYTES = 5 * 1024 * 1024
const statusLabels = { VALID: '有效', EXPIRED: '已过期', MISSING: '未填写' }
const statusPill = status => (status === 'VALID' ? 'pill-leaf' : status === 'EXPIRED' ? 'pill-hatch' : 'pill-mute')
const actionLabels = { CREATE: '首次填写', UPDATE: '修改信息', ADD_RECORD: '新增记录', DELETE_RECORD: '删除记录', ADD_ATTACHMENT: '上传附件', DELETE_ATTACHMENT: '删除附件' }
const actionPill = action => (action === 'DELETE_RECORD' || action === 'DELETE_ATTACHMENT' ? 'pill-hatch' : action === 'ADD_ATTACHMENT' ? 'pill-info' : 'pill-leaf')
const emptyRecordForm = () => ({ recordType: 'VACCINE', name: '', performedOn: '', validUntil: '', note: '' })

const health = ref(null)
const loading = ref(false)
const error = ref('')
const message = ref('')
const busy = ref(false)
const editing = ref(false)
const healthForm = ref({})
const recordForm = ref(emptyRecordForm())
const historyItems = ref([])
const historyTotal = ref(0)
const historyPage = ref(1)
const uploading = ref(false)
const uploadRecordId = ref('')
const fileInput = ref(null)
const attachmentUrls = ref({})
const timeFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'
})
const historyPages = computed(() => Math.max(1, Math.ceil(historyTotal.value / HISTORY_SIZE)))
const timeText = value => (value ? timeFormat.format(new Date(value)) : '—')
const formatSize = bytes => (bytes >= 1024 * 1024 ? (bytes / 1024 / 1024).toFixed(1) + ' MB' : Math.max(1, Math.round(bytes / 1024)) + ' KB')

// ---- 竞态防护：请求序号 + AbortController ----
let loadSeq = 0
let controller = null

async function loadAttachmentUrls(signal) {
  for (const url of Object.values(attachmentUrls.value)) URL.revokeObjectURL(url)
  attachmentUrls.value = {}
  const attachments = health.value?.attachments || []
  for (const attachment of attachments) {
    try {
      const blob = await staffApi.request({
        method: 'GET',
        url: `/staff/pets/${props.petId}/health/attachments/${attachment.id}`,
        responseType: 'blob',
        signal
      })
      if (!signal.aborted) attachmentUrls.value = { ...attachmentUrls.value, [attachment.id]: URL.createObjectURL(blob) }
    } catch (e) {
      if (e.name === 'CanceledError') return
    }
  }
}

async function loadHealth() {
  const seq = ++loadSeq
  controller?.abort()
  controller = new AbortController()
  loading.value = true
  error.value = ''
  try {
    health.value = await staffApi.get(`/staff/pets/${props.petId}/health`, { signal: controller.signal })
    if (seq !== loadSeq) return
    await loadAttachmentUrls(controller.signal)
  } catch (e) {
    if (e.name === 'CanceledError') return
    if (seq === loadSeq) error.value = e.message
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function loadHistory() {
  try {
    const data = await staffApi.get(`/staff/pets/${props.petId}/health/history`, {
      params: { page: historyPage.value, size: HISTORY_SIZE },
      signal: controller?.signal
    })
    historyItems.value = data.items || []
    historyTotal.value = data.total || 0
  } catch (e) {
    if (e.name === 'CanceledError') return
    // 历史记录加载失败不阻断主档案
  }
}

function loadAll() {
  return Promise.all([loadHealth(), loadHistory()])
}

function startEdit() {
  editing.value = true
  error.value = ''
  message.value = ''
  healthForm.value = {
    medicalHistory: health.value.medicalHistory || '',
    allergyHistory: health.value.allergyHistory || '',
    medicationNotes: health.value.medicationNotes || '',
    behaviorRestrictions: health.value.behaviorRestrictions || '',
    emergencyContactName: health.value.emergencyContactName || '',
    emergencyContactPhone: health.value.emergencyContactPhone || '',
    version: health.value.version
  }
}

async function saveHealth() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  message.value = ''
  try {
    health.value = await staffApi.put(`/staff/pets/${props.petId}/health`, healthForm.value, { idempotencyKey: idempotencyKey() })
    editing.value = false
    message.value = '健康档案已保存'
    await loadAll()
    emit('changed')
  } catch (e) {
    error.value = e.message
    if (e.code === 'VERSION_CONFLICT') { editing.value = false; await loadAll() }
  } finally {
    busy.value = false
  }
}

async function addRecord() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  message.value = ''
  try {
    await staffApi.post(`/staff/pets/${props.petId}/health/records`, recordForm.value, { idempotencyKey: idempotencyKey() })
    recordForm.value = emptyRecordForm()
    message.value = '已添加健康记录'
    await loadAll()
    emit('changed')
  } catch (e) {
    error.value = e.message
  } finally {
    busy.value = false
  }
}

// ---- 删除确认（PnConfirmDialog，替代 window.confirm）----
const confirmTarget = ref(null)
const confirmVisible = computed({
  get: () => !!confirmTarget.value,
  set: v => { if (!v) confirmTarget.value = null }
})

function askDelete(kind, item) {
  confirmTarget.value = { kind, item }
}

async function confirmDelete() {
  if (!confirmTarget.value) return
  const { kind, item } = confirmTarget.value
  busy.value = true
  error.value = ''
  message.value = ''
  try {
    if (kind === 'record') {
      await staffApi.delete(`/staff/pets/${props.petId}/health/records/${item.id}`, { idempotencyKey: idempotencyKey() })
      message.value = '已删除健康记录'
    } else {
      await staffApi.delete(`/staff/pets/${props.petId}/health/attachments/${item.id}`, { idempotencyKey: idempotencyKey() })
      message.value = '附件已删除'
    }
    confirmTarget.value = null
    await loadAll()
    emit('changed')
  } catch (e) {
    error.value = e.message
  } finally {
    busy.value = false
  }
}

function chooseFile() {
  if (!uploading.value) fileInput.value?.click()
}

async function onFileChange(event) {
  const file = event.target.files && event.target.files[0]
  event.target.value = ''
  if (!file) return
  if (!['image/png', 'image/jpeg'].includes(file.type)) {
    error.value = '仅支持 PNG 或 JPEG 图片'
    return
  }
  if (file.size <= 0 || file.size > MAX_ATTACHMENT_BYTES) {
    error.value = '图片大小需在 5MB 以内'
    return
  }
  uploading.value = true
  error.value = ''
  message.value = ''
  try {
    const form = new FormData()
    form.append('file', file)
    if (uploadRecordId.value) form.append('recordId', uploadRecordId.value)
    await staffApi.post(`/staff/pets/${props.petId}/health/attachments`, form, { idempotencyKey: idempotencyKey() })
    uploadRecordId.value = ''
    message.value = '附件已上传'
    await loadAll()
    emit('changed')
  } catch (e) {
    error.value = e.message
  } finally {
    uploading.value = false
  }
}

function attachmentTarget(attachment) {
  if (!attachment.recordId) return '检查单 / 未关联记录'
  const record = (health.value?.records || []).find(item => item.id === attachment.recordId)
  return record ? `${record.recordType === 'VACCINE' ? '疫苗' : '驱虫'}记录：${record.name}` : '关联记录'
}

function historyEntries(item) {
  if (item.action === 'UPDATE') {
    const before = item.before || {}
    const after = item.after || {}
    const keys = Array.from(new Set([...Object.keys(before), ...Object.keys(after)]))
    return keys.map(key => ({ field: key, text: `${before[key] || '未填写'} → ${after[key] || '未填写'}` }))
  }
  const source = item.after || item.before || {}
  return Object.keys(source).map(key => ({ field: key, text: source[key] || '未填写' }))
}

function changeHistoryPage(next) {
  if (busy.value || next < 1 || next > historyPages.value) return
  historyPage.value = next
  loadHistory()
}

onMounted(loadAll)
watch(() => props.petId, () => { editing.value = false; loadAll() })
onBeforeUnmount(() => {
  controller?.abort()
  for (const url of Object.values(attachmentUrls.value)) URL.revokeObjectURL(url)
})
</script>

<template>
  <section class="health-panel pn-card">
    <div class="pn-card-head health-head">
      <div>
        <p class="pn-eyebrow">健康档案</p>
        <h4 class="pn-card-title pn-pet-line"><img v-if="petAvatar(health)" :src="petAvatar(health)" class="pn-pet-thumb" alt="" />{{ health?.petName || petName || ('宠物 ' + petId) }}</h4>
      </div>
      <el-button v-if="health && !editing" @click="startEdit">编辑健康信息</el-button>
    </div>

    <p v-if="error" role="alert" class="pn-alert" data-tone="danger">{{ error }}</p>
    <p v-if="message" role="status" class="pn-alert">{{ message }}</p>
    <p v-if="loading && !health" class="pn-muted">正在读取健康档案…</p>

    <template v-if="health">
      <div class="health-status-row">
        <span class="health-status-item">疫苗 <span class="pill" :class="statusPill(health.status.vaccine)">{{ statusLabels[health.status.vaccine] }}</span></span>
        <span class="health-status-item">驱虫 <span class="pill" :class="statusPill(health.status.deworming)">{{ statusLabels[health.status.deworming] }}</span></span>
        <span v-if="health.missingFields?.length" class="pn-muted">待补充：{{ health.missingFields.join('、') }}</span>
      </div>
      <p v-if="health.warnings?.length" class="pn-alert" data-tone="warning">{{ health.warnings.join('；') }}</p>

      <template v-if="editing">
        <form class="pn-form-grid health-form" @submit.prevent="saveHealth">
          <div class="pn-field"><label>过敏史</label><el-input v-model="healthForm.allergyHistory" maxlength="500" /></div>
          <div class="pn-field"><label>既往病史</label><el-input v-model="healthForm.medicalHistory" maxlength="1000" /></div>
          <div class="pn-field"><label>用药说明</label><el-input v-model="healthForm.medicationNotes" maxlength="500" /></div>
          <div class="pn-field"><label>行为禁忌</label><el-input v-model="healthForm.behaviorRestrictions" maxlength="500" /></div>
          <div class="pn-field"><label>紧急联系人</label><el-input v-model="healthForm.emergencyContactName" maxlength="64" /></div>
          <div class="pn-field"><label>紧急联系电话</label><el-input v-model="healthForm.emergencyContactPhone" maxlength="32" /></div>
          <div class="health-form-actions">
            <el-button type="primary" native-type="submit" :loading="busy">保存健康档案</el-button>
            <el-button :disabled="busy" @click="editing = false">取消</el-button>
          </div>
        </form>
      </template>
      <p v-else class="health-info-line">
        过敏史：{{ health.allergyHistory || '未填写' }}；既往病史：{{ health.medicalHistory || '未填写' }}；用药：{{ health.medicationNotes || '未填写' }}；行为禁忌：{{ health.behaviorRestrictions || '未填写' }}；紧急联系人：{{ health.emergencyContactName || '未填写' }} {{ health.emergencyContactPhone || '' }}
      </p>

      <section class="health-section" aria-label="疫苗与驱虫记录">
        <h5 class="health-section-title">疫苗与驱虫记录</h5>
        <div v-if="!health.records?.length" class="pn-empty">暂无疫苗或驱虫记录</div>
        <ul v-else class="health-record-list">
          <li v-for="record in health.records" :key="record.id" class="health-record">
            <div class="health-record-main">
              <strong>{{ record.recordType === 'VACCINE' ? '疫苗' : '驱虫' }} · {{ record.name }}</strong>
              <span class="pill" :class="statusPill(record.status)">{{ statusLabels[record.status] }}</span>
              <span v-if="record.expiringSoon" class="pill pill-info">即将到期</span>
              <span class="pn-muted">{{ record.performedOn }} 至 {{ record.validUntil }}</span>
              <span v-if="record.status === 'VALID'" class="health-days">剩余 {{ record.daysLeft }} 天</span>
              <span v-else class="health-days health-days--overdue">已过期 {{ Math.abs(record.daysLeft) }} 天</span>
              <span v-if="record.note" class="pn-muted">{{ record.note }}</span>
            </div>
            <el-button link type="danger" :disabled="busy" @click="askDelete('record', record)">删除</el-button>
          </li>
        </ul>
        <form class="pn-form-grid health-record-form" @submit.prevent="addRecord">
          <div class="pn-field"><label>类型</label><el-select v-model="recordForm.recordType"><el-option value="VACCINE" label="疫苗" /><el-option value="DEWORM" label="驱虫" /></el-select></div>
          <div class="pn-field"><label>名称</label><el-input v-model="recordForm.name" maxlength="64" required /></div>
          <div class="pn-field"><label>执行日期</label><el-input v-model="recordForm.performedOn" type="date" required /></div>
          <div class="pn-field"><label>有效期至</label><el-input v-model="recordForm.validUntil" type="date" required /></div>
          <div class="pn-field"><label>备注</label><el-input v-model="recordForm.note" maxlength="300" /></div>
          <div class="health-form-actions"><el-button type="primary" native-type="submit" :loading="busy">添加记录</el-button></div>
        </form>
      </section>

      <section class="health-section" aria-label="疫苗本与检查单附件">
        <div class="health-section-head">
          <h5 class="health-section-title">疫苗本 / 检查单附件</h5>
          <div class="health-upload-row">
            <el-select v-model="uploadRecordId" :disabled="uploading || busy" aria-label="附件关联记录">
              <el-option value="" label="检查单（不关联记录）" />
              <el-option v-for="record in health.records" :key="record.id" :value="record.id" :label="(record.recordType === 'VACCINE' ? '疫苗' : '驱虫') + ' · ' + record.name + '（' + record.validUntil + '）'" />
            </el-select>
            <input ref="fileInput" class="health-file-input" type="file" accept="image/png,image/jpeg" @change="onFileChange" />
            <el-button :loading="uploading" :disabled="busy" @click="chooseFile">上传图片</el-button>
          </div>
        </div>
        <p class="pn-muted health-upload-hint">支持 PNG / JPEG，单张不超过 5MB，每个宠物最多 20 个附件。</p>
        <div v-if="!health.attachments?.length" class="pn-empty">暂无附件，可上传疫苗本或检查单照片</div>
        <ul v-else class="health-attachment-grid">
          <li v-for="attachment in health.attachments" :key="attachment.id" class="health-attachment">
            <a v-if="attachmentUrls[attachment.id]" :href="attachmentUrls[attachment.id]" target="_blank" rel="noopener" class="health-thumb" :aria-label="'查看 ' + attachment.fileName">
              <img :src="attachmentUrls[attachment.id]" :alt="attachment.fileName" />
            </a>
            <div v-else class="health-thumb health-thumb--loading">读取中…</div>
            <div class="health-attachment-meta">
              <strong :title="attachment.fileName">{{ attachment.fileName }}</strong>
              <span class="pn-muted">{{ formatSize(attachment.sizeBytes) }} · {{ attachmentTarget(attachment) }}</span>
              <span class="pn-muted">{{ attachment.uploaderName || '员工' }} · {{ timeText(attachment.createdAt) }}</span>
            </div>
            <el-button link type="danger" :disabled="busy" @click="askDelete('attachment', attachment)">删除</el-button>
          </li>
        </ul>
      </section>

      <section class="health-section" aria-label="健康档案变更历史">
        <div class="health-section-head">
          <h5 class="health-section-title">变更历史<span v-if="historyTotal" class="pn-muted">（{{ historyTotal }} 条）</span></h5>
          <div v-if="historyPages > 1" class="health-history-pager">
            <el-button size="small" :disabled="historyPage <= 1" @click="changeHistoryPage(historyPage - 1)">上一页</el-button>
            <span class="pn-muted">{{ historyPage }} / {{ historyPages }}</span>
            <el-button size="small" :disabled="historyPage >= historyPages" @click="changeHistoryPage(historyPage + 1)">下一页</el-button>
          </div>
        </div>
        <div v-if="!historyItems.length" class="pn-empty">暂无变更记录</div>
        <ul v-else class="health-history-list">
          <li v-for="item in historyItems" :key="item.id" class="health-history-item">
            <div class="health-history-head">
              <span class="pill" :class="actionPill(item.action)">{{ actionLabels[item.action] || item.action }}</span>
              <strong>{{ item.summary }}</strong>
              <span class="pn-muted">{{ timeText(item.changedAt) }} · {{ item.changedByName }}</span>
            </div>
            <dl v-if="historyEntries(item).length" class="health-history-diff">
              <div v-for="entry in historyEntries(item)" :key="entry.field">
                <dt>{{ entry.field }}</dt>
                <dd>{{ entry.text }}</dd>
              </div>
            </dl>
          </li>
        </ul>
      </section>
    </template>

    <PnConfirmDialog
      v-model="confirmVisible"
      title="删除确认"
      danger
      :loading="busy"
      confirm-text="确认删除"
      @confirm="confirmDelete"
    >
      <p v-if="confirmTarget?.kind === 'record'">确定删除 {{ confirmTarget.item.name }} 记录吗？关联附件会一并删除。</p>
      <p v-else-if="confirmTarget">确定删除附件 {{ confirmTarget.item.fileName }} 吗？</p>
    </PnConfirmDialog>
  </section>
</template>

<style scoped>
.health-panel { display: grid; gap: 12px; min-width: 0; padding: 20px; }
.health-head { padding: 12px 16px; border-radius: 14px; background: #fff6ec; display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 10px 16px; margin: 0; }
.health-head .pn-eyebrow { display: none; }
.health-head .pn-card-title { margin: 0; }
.health-status-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 16px; font-size: 14px; color: var(--pn-ink-700); }
.health-status-item { display: inline-flex; align-items: center; gap: 6px; }
.health-info-line { margin: 0; color: var(--pn-ink-600); font-size: 14px; line-height: 1.7; overflow-wrap: anywhere; }
.health-form, .health-record-form { display: grid; gap: 10px; }
.health-form .pn-field, .health-record-form .pn-field { display: grid; gap: 4px; font-size: 13px; color: var(--pn-ink-600); }
.health-record-form .pn-field :deep(.el-select) { width: 100%; }
.health-form-actions { grid-column: 1 / -1; display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; }
.health-section { display: grid; gap: 8px; padding-top: 12px; border-top: 1px solid var(--pn-line-soft); }
.health-section-head { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px 12px; }
.health-section-title { margin: 0; color: var(--pn-ink-900); font-size: 14px; }
.health-section-title .pn-muted { font-weight: 400; font-size: 12px; }
.health-record-list, .health-history-list { list-style: none; margin: 0; padding: 0; display: grid; gap: 8px; }
.health-record { display: flex; justify-content: space-between; align-items: flex-start; flex-wrap: wrap; gap: 8px 12px; padding: 10px 12px; border: 1px solid var(--pn-line-soft); border-radius: var(--pn-radius-control); background: var(--pn-surface-soft); }
.health-record-main { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; min-width: 0; font-size: 13px; }
.health-record-main strong { color: var(--pn-ink-900); font-size: 14px; }
.health-days { color: var(--pn-brand-700); font-size: 12px; font-weight: 600; }
.health-days--overdue { color: var(--pn-danger); }
.health-record-form { padding: 12px; border: 1px dashed var(--pn-line-soft); border-radius: var(--pn-radius-control); }
.health-upload-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.health-upload-row :deep(.el-select) { width: 320px; max-width: 100%; }
.health-file-input { display: none; }
.health-upload-hint { margin: -2px 0 0; font-size: 12px; }
.health-attachment-grid { list-style: none; margin: 0; padding: 0; display: grid; grid-template-columns: repeat(auto-fill, minmax(230px, 1fr)); gap: 10px; }
.health-attachment { display: grid; grid-template-columns: 64px minmax(0, 1fr) auto; align-items: start; gap: 10px; padding: 10px; border: 1px solid var(--pn-line-soft); border-radius: var(--pn-radius-control); background: var(--pn-surface); }
.health-thumb { width: 64px; height: 64px; display: grid; place-items: center; overflow: hidden; border-radius: 8px; border: 1px solid var(--pn-line-soft); background: var(--pn-brand-50); color: var(--pn-ink-500); font-size: 11px; }
.health-thumb img { width: 100%; height: 100%; object-fit: cover; display: block; }
.health-thumb--loading { padding: 4px; text-align: center; }
.health-attachment-meta { display: grid; gap: 3px; min-width: 0; font-size: 12px; }
.health-attachment-meta strong { color: var(--pn-ink-900); font-size: 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.health-history-item { display: grid; gap: 6px; padding: 10px 12px; border: 1px solid var(--pn-line-soft); border-radius: var(--pn-radius-control); background: var(--pn-surface-soft); font-size: 13px; }
.health-history-head { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; }
.health-history-head strong { color: var(--pn-ink-900); }
.health-history-head .pn-muted { margin-left: auto; font-size: 12px; }
.health-history-diff { display: grid; gap: 4px; margin: 0; padding: 6px 0 0 4px; border-top: 1px dashed var(--pn-line-soft); }
.health-history-diff div { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 8px; align-items: baseline; }
.health-history-diff dt { color: var(--pn-ink-500); white-space: nowrap; }
.health-history-diff dd { margin: 0; color: var(--pn-ink-700); overflow-wrap: anywhere; }
@media (max-width: 640px) {
  .health-panel { padding: 16px; }
  .health-attachment-grid { grid-template-columns: 1fr; }
  .health-history-head .pn-muted { margin-left: 0; }
}
</style>
