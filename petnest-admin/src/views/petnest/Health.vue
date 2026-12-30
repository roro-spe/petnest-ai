<script setup>
import { petAvatar } from '@/utils/petAvatar'
import { computed, onMounted, ref, watch } from 'vue'
import { staffApi, DEFAULT_PAGE_SIZE } from '@/utils/staffApi'
import PnPagination from '@/components/petnest/PnPagination.vue'
import PetHealthPanel from './PetHealthPanel.vue'

const props = defineProps({ token: String, active: Boolean })
const windowDays = ref(30)
const status = ref('')
const recordType = ref('')
const page = ref(1)
const pageSize = ref(DEFAULT_PAGE_SIZE)
const overview = ref({ summary: { total: 0, expired: 0, dueSoon: 0, missing: 0 }, items: [], total: 0, today: '' })
const loading = ref(false)
const error = ref('')
const activePet = ref(null)
const statusLabels = { EXPIRED: '已过期', DUE_SOON: '即将到期', MISSING: '未填写' }
const statusPill = value => (value === 'EXPIRED' ? 'pill-hatch' : value === 'DUE_SOON' ? 'pill-info' : 'pill-mute')
const summaryCards = computed(() => [
  { key: '', label: '全部提醒', value: overview.value.summary.total },
  { key: 'EXPIRED', label: '已过期', value: overview.value.summary.expired },
  { key: 'DUE_SOON', label: '即将到期', value: overview.value.summary.dueSoon },
  { key: 'MISSING', label: '未填写', value: overview.value.summary.missing }
])
const totalPages = computed(() => Math.max(1, Math.ceil((overview.value.total || 0) / pageSize.value)))
let loadSeq = 0
let controller = null

async function load() {
  const seq = ++loadSeq
  controller?.abort()
  controller = new AbortController()
  loading.value = true
  error.value = ''
  try {
    const params = { windowDays: String(windowDays.value), page: String(page.value), size: String(pageSize.value) }
    if (status.value) params.status = status.value
    if (recordType.value) params.type = recordType.value
    const data = await staffApi.get('/staff/health/overview', { params, signal: controller.signal })
    if (seq !== loadSeq) return
    if (!data?.summary || !Array.isArray(data.items)) throw Error('健康提醒暂不可用，请刷新重试')
    overview.value = data
    if (page.value > totalPages.value) {
      page.value = totalPages.value
      loading.value = false
      await load()
    }
  } catch (err) {
    if (err.name === 'CanceledError') return
    if (seq === loadSeq) error.value = err.message
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function setStatus(value) {
  if (status.value === value) return
  status.value = value
  page.value = 1
  load()
}

function applyFilters() {
  page.value = 1
  load()
}

function onPageChange({ page: next, pageSize: size }) {
  page.value = next
  pageSize.value = size
  load()
}

function openPet(row) {
  activePet.value = { petId: row.petId, petName: row.petName }
}

function closePet() {
  activePet.value = null
}

function dueText(row) {
  if (row.status === 'MISSING') return '未填写记录'
  if (row.daysLeft == null) return '—'
  if (row.daysLeft === 0) return '今天到期'
  if (row.daysLeft < 0) return `已过期 ${Math.abs(row.daysLeft)} 天`
  return `剩余 ${row.daysLeft} 天`
}

onMounted(load)
watch(() => props.active, active => { if (active) load() })
</script>

<template>
  <section class="health-page" aria-labelledby="health-title">
    <header class="pn-card health-head">
      <div>
        <p class="pn-eyebrow">健康档案</p>
        <h2 id="health-title" class="pn-card-title">健康提醒看板</h2>
        <p class="pn-muted">疫苗与驱虫有效期 · 截至 {{ overview.today || '—' }}。提醒仅供核对档案，不影响接单。</p>
      </div>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </header>

    <p v-if="error" class="pn-alert" data-tone="danger" role="alert">{{ error }}</p>

    <div class="health-summary">
      <button v-for="card in summaryCards" :key="card.key" type="button" class="pn-card health-summary-card" :class="{ current: status === card.key, warning: card.key === 'EXPIRED', info: card.key === 'DUE_SOON' }" @click="setStatus(card.key)">
        <span>{{ card.label }}</span>
        <strong>{{ card.value }}</strong>
      </button>
    </div>

    <section class="pn-card health-filters" aria-label="健康提醒筛选">
      <label class="pn-field">到期窗口
        <el-select v-model="windowDays" @change="applyFilters">
          <el-option :value="7" label="7 天内" />
          <el-option :value="15" label="15 天内" />
          <el-option :value="30" label="30 天内" />
          <el-option :value="60" label="60 天内" />
          <el-option :value="90" label="90 天内" />
        </el-select>
      </label>
      <label class="pn-field">项目类型
        <el-select v-model="recordType" @change="applyFilters">
          <el-option value="" label="全部项目" />
          <el-option value="VACCINE" label="疫苗" />
          <el-option value="DEWORM" label="驱虫" />
        </el-select>
      </label>
      <span class="pn-muted health-filter-hint">当前筛选：{{ status ? statusLabels[status] : '全部提醒' }}，共 {{ overview.total }} 条</span>
    </section>

    <section class="pn-card health-body" :aria-busy="loading">
      <p v-if="loading && !overview.items.length" class="pn-empty">正在读取健康提醒…</p>
      <div v-else-if="!overview.items.length" class="pn-empty">当前筛选条件下没有健康提醒</div>
      <div v-else class="health-table-wrap">
        <table class="health-table pn-ledger">
          <thead>
            <tr>
              <th scope="col">宠物</th>
              <th scope="col">主人 / 联系方式</th>
              <th scope="col">项目</th>
              <th scope="col">最近记录</th>
              <th scope="col">有效期</th>
              <th scope="col">提醒</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in overview.items" :key="row.petId + '-' + row.recordType">
              <td>
                <div class="pn-pet-line">
                  <img v-if="petAvatar(row)" class="pn-pet-thumb" :src="petAvatar(row)" alt="" />
                  <div><strong class="health-pet-name">{{ row.petName }}</strong>
                    <small class="health-pet-meta">{{ row.breed || ({ DOG: '狗狗', CAT: '猫咪' })[row.species] || row.species }}</small>
                  </div>
                </div>
              </td>
              <td>
                <span>{{ row.ownerName }}（{{ row.ownerAccount }}）</span>
                <small class="health-pet-meta">{{ row.ownerPhone || '未登记电话' }}</small>
              </td>
              <td>{{ row.typeLabel }}</td>
              <td>{{ row.latestRecordName || '—' }}</td>
              <td class="pn-ledger__time">{{ row.latestValidUntil || '—' }}</td>
              <td>
                <span class="pill" :class="statusPill(row.status)">{{ statusLabels[row.status] }}</span>
                <small class="health-due" :class="{ overdue: row.status === 'EXPIRED' }">{{ dueText(row) }}</small>
              </td>
              <td><el-button link type="primary" @click="openPet(row)">查看健康档案</el-button></td>
            </tr>
          </tbody>
        </table>
      </div>
      <PnPagination
        v-model:page="page"
        v-model:page-size="pageSize"
        :total="overview.total"
        @change="onPageChange"
      />
    </section>

    <el-dialog
      :model-value="!!activePet"
      :title="'健康档案 · ' + (activePet?.petName || '')"
      width="min(96vw, 920px)"
      destroy-on-close
      @update:model-value="visible => { if (!visible) closePet() }"
    >
      <PetHealthPanel v-if="activePet" :key="activePet.petId" :token="token" :pet-id="activePet.petId" :pet-name="activePet.petName" @changed="load" />
      <template #footer>
        <el-button @click="closePet">关闭</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.health-page { display: grid; gap: 16px; min-width: 0; }
.health-head { display: flex; justify-content: space-between; align-items: flex-start; flex-wrap: wrap; gap: 12px 24px; padding: 20px 24px; }
.health-head .pn-muted { margin: 6px 0 0; font-size: 13px; line-height: 1.6; }
.health-summary { display: grid; grid-template-columns: repeat(auto-fit, minmax(150px, 1fr)); gap: 12px; }
.health-summary-card { display: flex; flex-direction: column; gap: 6px; align-items: flex-start; padding: 14px 16px; border: 1px solid var(--pn-line-soft); background: var(--pn-surface); color: var(--pn-ink-600); font: inherit; text-align: left; cursor: pointer; transition: border-color .15s ease, box-shadow .15s ease; }
.health-summary-card span { font-size: 13px; }
.health-summary-card strong { color: var(--pn-ink-900); font-size: 24px; line-height: 1.2; }
.health-summary-card.warning strong { color: var(--pn-danger); }
.health-summary-card.info strong { color: var(--pn-brand-700); }
.health-summary-card:hover { border-color: var(--pn-brand-600); }
.health-summary-card:focus-visible { outline: none; border-color: var(--pn-brand-600); box-shadow: 0 0 0 3px var(--pn-brand-100); }
.health-summary-card.current { border-color: var(--pn-brand-600); background: var(--pn-brand-50); box-shadow: inset 0 0 0 1px var(--pn-brand-600); }
.health-filters { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 12px 16px; padding: 14px 24px; }
.health-filters .pn-field { display: grid; gap: 4px; min-width: 150px; font-size: 13px; color: var(--pn-ink-600); }
.health-filters .pn-field :deep(.el-select) { width: 100%; }
.health-filter-hint { align-self: center; font-size: 13px; }
.health-body { padding: 18px 24px; display: grid; gap: 12px; }
.health-table-wrap { overflow-x: auto; }
.health-table { width: 100%; border-collapse: collapse; font-size: 13px; }
.health-table th { padding: 8px 10px; text-align: left; color: var(--pn-ink-500); font-weight: 600; white-space: nowrap; border-bottom: 1px solid var(--pn-line-soft); }
.health-table td { padding: 10px; vertical-align: top; border-bottom: 1px solid var(--pn-line-soft); color: var(--pn-ink-700); }
.health-table tr:last-child td { border-bottom: 0; }
.health-pet-name { display: block; color: var(--pn-ink-900); }
.health-pet-meta { display: block; margin-top: 2px; color: var(--pn-ink-500); }
.health-due { display: block; margin-top: 4px; color: var(--pn-ink-600); font-weight: 600; }
.health-due.overdue { color: var(--pn-danger); }
.health-filters :deep(.el-button + .el-button) { margin-left: 0; }
@media (max-width: 640px) {
  .health-head, .health-filters, .health-body { padding: 16px; }
}
</style>
