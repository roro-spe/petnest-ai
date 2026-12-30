<script setup>
/**
 * 数据留存 Tab：历史趋势（echarts 阈值线）/ 归档查询与恢复 / 留存策略预览与清理。
 * 破坏性操作（归档并清理、归档恢复）一律走 PnConfirmDialog，替代 window.confirm。
 */
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { staffApi, DEFAULT_PAGE_SIZE, idempotencyKey } from '@/utils/staffApi'
import { todayShanghai, addShanghaiDays, formatShanghai } from '@/utils/shanghaiTime'
import PnPagination from '@/components/petnest/PnPagination.vue'
import PnConfirmDialog from '@/components/petnest/PnConfirmDialog.vue'
import TrendChart from '@/components/petnest/TrendChart.vue'
import {
  metricLabel,
  sourceLabel,
  formatReading,
  unitText,
  ruleForMetric,
  hasValue
} from './deviceUtils'

defineProps({
  devices: { type: Array, default: () => [] }
})

// ---- 历史趋势 ----
const trendForm = ref({
  deviceId: '',
  metric: 'temperature',
  from: addShanghaiDays(todayShanghai(), -1),
  to: todayShanghai()
})
const trend = ref(null)
const trendError = ref('')
const trendBusy = ref(false)
let trendController = null

// ---- 告警规则（用于趋势图阈值线） ----
const rules = ref([])

// ---- 归档查询与恢复 ----
const archiveForm = ref({ deviceId: '', metric: '', from: '', to: '' })
const archiveItems = ref([])
const archiveTotal = ref(0)
const archivePage = ref(1)
const archivePageSize = ref(DEFAULT_PAGE_SIZE)
const archiveSelection = ref([])
const archiveLoaded = ref(false)
const archiveLoading = ref(false)
const archiveError = ref('')
const archiveMessage = ref('')
const archiveBusy = ref(false)
let archiveController = null

// ---- 留存策略 ----
const retentionDays = ref(90)
const retentionInfo = ref(null)
const retentionMessage = ref('')
const retentionError = ref('')
const retentionBusy = ref(false)
let retentionController = null

// ---- 确认弹窗 ----
const restoreDialogVisible = ref(false)
const purgeDialogVisible = ref(false)

function dayBoundaryIso(dateText, endOfDay = false) {
  if (!dateText) return ''
  const date = new Date(dateText + (endOfDay ? 'T23:59:59' : 'T00:00:00'))
  return Number.isNaN(date.getTime()) ? '' : date.toISOString()
}

function thresholdForMetric(metric) {
  const rule = ruleForMetric(rules.value, metric)
  return rule && hasValue(rule.threshold) ? Number(rule.threshold) : null
}

async function loadRules() {
  try {
    const data = await staffApi.get('/staff/alert-rules')
    rules.value = Array.isArray(data) ? data : (data && Array.isArray(data.items) ? data.items : [])
  } catch (error) {
    if (error.name === 'CanceledError') return
    // 规则加载失败不阻断趋势查询，阈值线留空
    rules.value = []
  }
}

async function loadTrend() {
  if (!trendForm.value.deviceId) { trendError.value = '请先选择设备'; return }
  const fromIso = dayBoundaryIso(trendForm.value.from)
  const toIso = dayBoundaryIso(trendForm.value.to, true)
  if (!fromIso || !toIso) { trendError.value = '请选择有效的开始与结束日期'; return }
  if (new Date(toIso).getTime() < new Date(fromIso).getTime()) {
    trendError.value = '开始日期不能晚于结束日期'
    trend.value = null
    return
  }
  trendController?.abort()
  trendController = new AbortController()
  trendBusy.value = true
  trendError.value = ''
  try {
    const q = { metric: trendForm.value.metric, from: fromIso, to: toIso, limit: '200' }
    trend.value = await staffApi.get('/staff/devices/' + trendForm.value.deviceId + '/trend', {
      params: q,
      signal: trendController.signal
    })
  } catch (error) {
    if (error.name === 'CanceledError') return
    trendError.value = error.message || '趋势查询失败'
    trend.value = null
  } finally {
    trendBusy.value = false
  }
}

async function loadArchive(targetPage = archivePage.value) {
  const target = Number.isInteger(targetPage) && targetPage > 0 ? targetPage : 1
  const fromIso = archiveForm.value.from ? dayBoundaryIso(archiveForm.value.from) : ''
  const toIso = archiveForm.value.to ? dayBoundaryIso(archiveForm.value.to, true) : ''
  if (archiveForm.value.from && !fromIso) { archiveError.value = '开始日期无效'; return }
  if (archiveForm.value.to && !toIso) { archiveError.value = '结束日期无效'; return }
  if (fromIso && toIso && new Date(toIso).getTime() < new Date(fromIso).getTime()) {
    archiveError.value = '开始日期不能晚于结束日期'
    return
  }
  archiveController?.abort()
  archiveController = new AbortController()
  archiveLoading.value = true
  archiveError.value = ''
  archiveMessage.value = ''
  try {
    const params = { page: String(target), size: String(archivePageSize.value) }
    if (archiveForm.value.deviceId) params.deviceId = archiveForm.value.deviceId
    if (archiveForm.value.metric) params.metric = archiveForm.value.metric
    if (fromIso) params.from = fromIso
    if (toIso) params.to = toIso
    const data = await staffApi.get('/staff/iot/archive', { params, signal: archiveController.signal })
    const items = data && Array.isArray(data.items) ? data.items : []
    const totalNumber = Number(data && data.total)
    const total = Number.isFinite(totalNumber) ? totalNumber : items.length
    if (target > 1 && items.length === 0 && total > 0) {
      archiveLoading.value = false
      await loadArchive(1)
      return
    }
    archiveItems.value = items
    archiveTotal.value = total
    archivePage.value = target
    archiveSelection.value = []
    archiveLoaded.value = true
  } catch (error) {
    if (error.name === 'CanceledError') return
    archiveError.value = error.message || '归档数据加载失败'
    if (target === 1) { archiveItems.value = []; archiveTotal.value = 0 }
    archiveSelection.value = []
  } finally {
    archiveLoading.value = false
  }
}

function onArchivePageChange({ page, pageSize }) {
  archivePage.value = page
  archivePageSize.value = pageSize
  loadArchive(page)
}

function openRestore() {
  const rows = archiveSelection.value.slice()
  if (!rows.length) {
    archiveError.value = '请先勾选需要恢复的归档样本'
    return
  }
  archiveError.value = ''
  restoreDialogVisible.value = true
}

async function confirmRestore() {
  const rows = archiveSelection.value.slice()
  if (!rows.length) return
  archiveBusy.value = true
  archiveError.value = ''
  archiveMessage.value = ''
  try {
    const result = await staffApi.post('/staff/iot/archive/restore', { ids: rows.map(row => row.id) }, {
      idempotencyKey: idempotencyKey()
    })
    const restored = Number(result && result.restored) || 0
    const skipped = Number(result && result.skipped) || 0
    restoreDialogVisible.value = false
    await loadArchive(archivePage.value)
    archiveMessage.value = '已恢复 ' + restored + ' 条归档样本' + (skipped ? '，跳过 ' + skipped + ' 条（已不存在、设备缺失或在线表已有同一样本）' : '')
    if (retentionInfo.value) await loadRetention()
  } catch (error) {
    if (error.name === 'CanceledError') return
    archiveError.value = error.message || '归档恢复失败'
  } finally {
    archiveBusy.value = false
  }
}

async function loadRetention() {
  retentionController?.abort()
  retentionController = new AbortController()
  retentionBusy.value = true
  retentionError.value = ''
  try {
    retentionInfo.value = await staffApi.get('/staff/iot/retention', {
      params: { days: retentionDays.value },
      signal: retentionController.signal
    })
  } catch (error) {
    if (error.name === 'CanceledError') return
    retentionError.value = error.message || '留存预览失败'
    retentionInfo.value = null
  } finally {
    retentionBusy.value = false
  }
}

function previewRetention() {
  retentionMessage.value = ''
  loadRetention()
}

function openPurge() {
  retentionError.value = ''
  purgeDialogVisible.value = true
}

async function confirmPurge() {
  retentionBusy.value = true
  retentionError.value = ''
  retentionMessage.value = ''
  try {
    const result = await staffApi.post('/staff/iot/retention/purge', { days: Number(retentionDays.value) }, {
      idempotencyKey: idempotencyKey()
    })
    purgeDialogVisible.value = false
    retentionMessage.value = '已归档 ' + (result.archived || 0) + ' 条，移除 ' + (result.deleted || 0) + ' 条'
    await loadRetention()
    await loadArchive(1)
  } catch (error) {
    if (error.name === 'CanceledError') return
    retentionError.value = error.message || '归档清理失败'
  } finally {
    retentionBusy.value = false
  }
}

function reload() {
  loadRules()
  loadArchive(1)
}

onMounted(reload)

defineExpose({ reload })

onBeforeUnmount(() => {
  trendController?.abort()
  archiveController?.abort()
  retentionController?.abort()
  trendController = archiveController = retentionController = null
})
</script>

<template>
  <div class="retention-stack pn-stack">
    <!-- 历史趋势 -->
    <section class="pn-card" aria-labelledby="retention-trend-title">
      <div class="pn-card-head">
        <h4 id="retention-trend-title" class="pn-card-title">历史趋势</h4>
      </div>
      <form class="trend-form" @submit.prevent="loadTrend">
        <label class="pn-field">设备
          <el-select v-model="trendForm.deviceId">
            <el-option value="" label="请选择" />
            <el-option v-for="device in devices" :key="device.id" :value="device.id" :label="device.name + ' · ' + sourceLabel(device.source)" />
          </el-select>
        </label>
        <label class="pn-field">指标
          <el-select v-model="trendForm.metric">
            <el-option value="temperature" label="温度" />
            <el-option value="humidity" label="湿度" />
          </el-select>
        </label>
        <label class="pn-field">开始日期 <el-input v-model="trendForm.from" type="date" /></label>
        <label class="pn-field">结束日期 <el-input v-model="trendForm.to" type="date" /></label>
        <el-button type="primary" native-type="submit" :loading="trendBusy">查询趋势</el-button>
      </form>
      <p v-if="trendError" class="pn-alert error" data-tone="danger" role="alert">{{ trendError }}</p>
      <div v-if="trend" class="trend-result">
        <TrendChart
          :points="trend.points || []"
          :gaps="trend.gaps || []"
          :metric="trend.metric"
          :from="trend.from"
          :to="trend.to"
          :gap-threshold-ms="Number(trend.gapThresholdMs) || 120000"
          :upper-threshold="thresholdForMetric(trend.metric)"
        />
        <p class="trend-stats pn-muted">
          样本数 <strong>{{ trend.count }}</strong> · 来源 {{ (trend.sources || []).join('、') || '—' }} ·
          最小 {{ trend.min ?? '—' }} {{ unitText(null, trend.metric) }} /
          最大 {{ trend.max ?? '—' }} {{ unitText(null, trend.metric) }} /
          平均 {{ trend.avg ?? '—' }} {{ unitText(null, trend.metric) }}<span v-if="trend.truncated">（已截断，仅展示前 {{ trend.count }} 条）</span>
        </p>
        <p class="pn-muted">缺测提示：{{ trend.missingGapCount }} 段超过 {{ Math.round((Number(trend.gapThresholdMs) || 120000) / 60000) }} 分钟无样本</p>
        <ul v-if="(trend.gaps || []).length" class="trend-gaps">
          <li v-for="(gap, idx) in trend.gaps" :key="idx">{{ formatShanghai(gap.from, true) }} → {{ formatShanghai(gap.to, true) }}（{{ gap.minutes }} 分钟）</li>
        </ul>
      </div>
    </section>

    <!-- 留存策略 -->
    <section class="pn-card" aria-labelledby="retention-policy-title">
      <div class="pn-card-head">
        <h4 id="retention-policy-title" class="pn-card-title">留存策略</h4>
      </div>
      <div class="retention-box">
        <label class="pn-field">留存天数（≥30）
          <el-input v-model.number="retentionDays" type="number" min="30" max="3650" class="days-input" />
        </label>
        <el-button :loading="retentionBusy" @click="previewRetention">预览可归档</el-button>
        <el-button type="danger" plain :loading="retentionBusy" @click="openPurge">归档并清理</el-button>
        <span v-if="retentionInfo" class="pn-muted">可归档 {{ retentionInfo.eligibleCount }} 条（截止 {{ formatShanghai(retentionInfo.cutoff, true) }}），已归档 {{ retentionInfo.archivedCount }} 条</span>
        <span v-if="retentionMessage" class="pn-muted">{{ retentionMessage }}</span>
        <span v-if="retentionError" class="pn-alert error" role="alert" data-tone="danger">{{ retentionError }}</span>
      </div>
      <div v-if="retentionInfo" class="retention-preview" data-testid="retention-preview">
        <p class="pn-muted">
          在线样本范围 {{ formatShanghai(retentionInfo.oldest, '暂无样本') }} ~ {{ formatShanghai(retentionInfo.newest, '暂无样本') }}；
          清理明细按“设备 + 指标”汇总展示，确认清理时会将这些样本归档到归档表并从在线表移除。
        </p>
        <el-table :data="retentionInfo.preview || []" size="small" empty-text="没有超过留存期、可归档的样本" data-testid="retention-preview-table">
          <el-table-column label="设备" min-width="140"><template #default="{ row }">{{ row.deviceName || ('#' + row.deviceId) }}</template></el-table-column>
          <el-table-column label="指标" width="80"><template #default="{ row }">{{ metricLabel(row.metric) }}</template></el-table-column>
          <el-table-column label="待归档条数" width="110"><template #default="{ row }">{{ row.count }}</template></el-table-column>
          <el-table-column label="最早样本" min-width="165"><template #default="{ row }">{{ formatShanghai(row.oldest, true) }}</template></el-table-column>
          <el-table-column label="最新样本" min-width="165"><template #default="{ row }">{{ formatShanghai(row.newest, true) }}</template></el-table-column>
        </el-table>
      </div>
    </section>

    <!-- 归档数据查询与恢复 -->
    <section class="pn-card" aria-labelledby="retention-archive-title" data-testid="archive-section">
      <div class="pn-card-head">
        <h4 id="retention-archive-title" class="pn-card-title">归档数据查询与恢复</h4>
        <span v-if="archiveLoaded" class="pn-muted">共 {{ archiveTotal }} 条归档</span>
      </div>
      <form class="trend-form archive-form" @submit.prevent="loadArchive(1)">
        <label class="pn-field">设备
          <el-select v-model="archiveForm.deviceId">
            <el-option value="" label="全部设备" />
            <el-option v-for="device in devices" :key="device.id" :value="device.id" :label="device.name + ' · ' + sourceLabel(device.source)" />
          </el-select>
        </label>
        <label class="pn-field">指标
          <el-select v-model="archiveForm.metric">
            <el-option value="" label="全部指标" />
            <el-option value="temperature" label="温度" />
            <el-option value="humidity" label="湿度" />
          </el-select>
        </label>
        <label class="pn-field">开始日期 <el-input v-model="archiveForm.from" type="date" clearable /></label>
        <label class="pn-field">结束日期 <el-input v-model="archiveForm.to" type="date" clearable /></label>
        <el-button type="primary" native-type="submit" :loading="archiveLoading">查询归档</el-button>
        <el-button type="warning" plain :loading="archiveBusy" :disabled="!archiveSelection.length || archiveLoading" @click="openRestore">恢复选中（{{ archiveSelection.length }}）</el-button>
      </form>
      <p v-if="archiveError" class="pn-alert error" role="alert" data-tone="danger">{{ archiveError }}</p>
      <p v-if="archiveMessage" class="pn-alert success" role="status" data-tone="success">{{ archiveMessage }}</p>
      <p v-else-if="archiveLoading && !archiveLoaded" class="pn-empty" role="status"><span>正在加载归档数据…</span></p>
      <el-table
        v-if="archiveLoaded"
        v-loading="archiveLoading"
        :data="archiveItems"
        row-key="id"
        size="small"
        empty-text="暂无符合条件的归档数据"
        data-testid="archive-table"
        @selection-change="rows => archiveSelection = rows"
      >
        <el-table-column type="selection" width="44" />
        <el-table-column label="设备" min-width="130"><template #default="{ row }">{{ row.deviceName || ('#' + row.deviceId) }}</template></el-table-column>
        <el-table-column label="指标" width="80"><template #default="{ row }">{{ metricLabel(row.metric) }}</template></el-table-column>
        <el-table-column label="采样时间" min-width="165"><template #default="{ row }">{{ formatShanghai(row.sampleAt, true) }}</template></el-table-column>
        <el-table-column label="数值" width="105"><template #default="{ row }">{{ formatReading(row.value) }} {{ unitText(row.unit, row.metric) }}</template></el-table-column>
        <el-table-column label="来源" width="120"><template #default="{ row }">{{ sourceLabel(row.source) }}</template></el-table-column>
        <el-table-column label="归档时间" min-width="165"><template #default="{ row }">{{ formatShanghai(row.archivedAt, true) }}</template></el-table-column>
      </el-table>
      <PnPagination
        v-if="archiveLoaded"
        v-model:page="archivePage"
        v-model:page-size="archivePageSize"
        :total="archiveTotal"
        @change="onArchivePageChange"
      />
    </section>

    <!-- 归档恢复确认（危险操作） -->
    <PnConfirmDialog
      v-model="restoreDialogVisible"
      title="恢复归档样本"
      :description="`确认将选中的 ${archiveSelection.length} 条归档样本恢复到在线表吗？恢复成功后会从归档表移除。`"
      confirm-text="恢复选中"
      danger
      :loading="archiveBusy"
      @confirm="confirmRestore"
    />

    <!-- 归档并清理确认（危险操作） -->
    <PnConfirmDialog
      v-model="purgeDialogVisible"
      title="归档并清理遥测"
      :description="`确认将 ${retentionDays} 天前的遥测归档并从在线表移除吗？该操作会先归档到归档表，再从在线表删除，不可直接撤销。`"
      confirm-text="归档并清理"
      danger
      :loading="retentionBusy"
      @confirm="confirmPurge"
    />
  </div>
</template>

<style scoped lang="scss">
.trend-form, .retention-box {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 10px 12px;
  margin: 12px 0;
}
.trend-form .pn-field, .retention-box .pn-field {
  display: grid;
  gap: 4px;
  font-size: 13px;
  color: var(--pn-ink-600);
}
.days-input { width: 120px; }
.trend-result { display: grid; gap: 8px; margin: 8px 0 16px; }
.trend-result p { margin: 0; }
.trend-gaps { margin: 6px 0 0; padding-left: 20px; color: var(--pn-ink-600); font-size: 13px; }
.retention-preview { padding-top: 12px; border-top: 1px dashed var(--pn-line-soft); }
.archive-form { margin-top: 0; }
.pn-alert.error {
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  font-size: 15px;
  color: var(--pn-danger-deep);
  border-left: 4px solid var(--pn-danger-fill);
}
.pn-alert.success { color: var(--pn-success-deep); }
:deep(.el-table) { width: 100%; font-size: 14px; }
:deep(.el-table .cell) { line-height: 1.5; }
</style>
