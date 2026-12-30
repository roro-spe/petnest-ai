<script setup>
/**
 * CareReportsPanel —— 日报审核区块（草稿本地副本 + 人工日报）
 *
 * 每条日报的本地草稿由本面板持有（可还原，不直接改服务端对象）；
 * 生成草稿 / 保存人工日报 / 发布动作回传容器，由容器走 staffApi 请求。
 * 人工日报摘要通过 summary 属性与容器双向同步，保存成功后由容器清空。
 */
import { ref } from 'vue'
import { DocumentChecked, MagicStick } from '@element-plus/icons-vue'
import { formatShanghai } from '@/utils/shanghaiTime'
import CareEnvironmentSummary from './CareEnvironmentSummary.vue'

defineProps({
  reports: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  generating: Boolean,
  busy: { type: Boolean, default: false },
  canPublish: { type: Boolean, default: false },
  summary: { type: String, default: '' }
})

const emit = defineEmits(['generate', 'manual-save', 'update:summary', 'open-publish'])

const reportStatus = { DRAFT: '待审核', PUBLISHED: '已发布' }

// ---- 日报草稿：本地副本，不直接绑定服务端对象；可还原 ----
const drafts = ref({})
function draftOf(report) {
  if (!drafts.value[report.id]) drafts.value[report.id] = { summary: report.summary || '', dirty: false }
  return drafts.value[report.id]
}
function markDraftDirty(report) { drafts.value[report.id].dirty = drafts.value[report.id].summary !== (report.summary || '') }
function resetDraft(report) { drafts.value[report.id] = { summary: report.summary || '', dirty: false } }

function onDraftInput(report, value) {
  drafts.value[report.id].summary = value
  markDraftDirty(report)
}

function reportPill(status) {
  return status === 'PUBLISHED' ? 'pill-leaf' : 'pill-hatch'
}

function reportSource(report) {
  if (report.source === 'LOCAL_TEMPLATE') return '本地模板'
  if (report.source === 'MANUAL') return '人工填写'
  return [report.source, report.provider_model].filter(Boolean).join(' · ')
}

function timeText(instant) {
  if (!instant) return '—'
  return formatShanghai(instant).slice(5)
}
</script>

<template>
  <section class="care-card pn-card care-reports" aria-labelledby="care-reports-heading">
    <div class="care-heading">
      <div>
        <h2 id="care-reports-heading" class="care-title"><DocumentChecked aria-hidden="true" />日报审核</h2>
        <p class="review-hint" role="status">{{ generating ? '正在整理当日照护记录，请稍候…' : '根据当日记录生成草稿，核对未完成项后再发布。' }}</p>
      </div>
      <el-button type="primary" :icon="MagicStick" :loading="generating" :disabled="busy || loading" @click="emit('generate')">生成日报草稿</el-button>
    </div>
    <el-collapse class="manual-report">
      <el-collapse-item title="人工填写日报" name="manual">
        <div class="manual-report-body">
          <label class="pn-field">人工日报
            <el-input
              :model-value="summary"
              type="textarea"
              maxlength="4000" :rows="5" show-word-limit :disabled="busy"
              placeholder="记录进食、饮水、活动及需向主人交代的情况。"
              @update:model-value="emit('update:summary', $event)"
            />
          </label>
          <div class="manual-report-actions">
            <el-button :disabled="busy || loading || !summary.trim()" @click="emit('manual-save', summary)">保存人工日报草稿</el-button>
          </div>
        </div>
      </el-collapse-item>
    </el-collapse>
    <p v-if="!reports.length" class="care-empty pn-empty">{{ loading ? '正在查询日报…' : '本日暂无日报版本' }}</p>
    <article v-for="report in reports" :key="report.id" class="care-entry care-report">
      <div class="care-entry-heading">
        <strong>修订 {{ report.revision }} · {{ reportSource(report) }}</strong>
        <span class="care-status pill" :data-state="report.status" :class="reportPill(report.status)">{{ reportStatus[report.status] }}</span>
      </div>
      <div class="report-meta">
        <span>依据任务：{{ report.evidence_refs || '无' }}</span>
        <span :class="{ 'pending-items': report.pending_items && report.pending_items !== '无' }">未完成项：{{ report.pending_items || '无' }}</span>
      </div>
      <label v-if="report.status === 'DRAFT'" class="pn-field care-report-field">日报内容
        <el-input
          type="textarea" :autosize="{ minRows: 4, maxRows: 12 }" show-word-limit
          :model-value="draftOf(report).summary"
          maxlength="4000"
          @update:model-value="onDraftInput(report, $event)"
        />
      </label>
      <p v-else class="report-text">{{ report.summary || '暂无内容' }}</p>
      <CareEnvironmentSummary :summary="report.environmentSummary" />
      <div v-if="report.status === 'DRAFT'" class="care-report-actions">
        <small v-if="draftOf(report).dirty">仅在本页修改，尚未发布</small>
        <small v-if="!canPublish">需由有发布权限的员工审核发布。</small>
        <el-button v-if="canPublish" class="care-publish" type="primary" :disabled="busy || loading || !draftOf(report).summary.trim()" @click="emit('open-publish', report, draftOf(report).summary)">审核并发布</el-button>
        <el-button v-if="draftOf(report).dirty" size="small" @click="resetDraft(report)">还原草稿</el-button>
      </div>
      <p v-if="report.published_at" class="care-published">发布时间 <time :datetime="report.published_at">{{ timeText(report.published_at) }}</time></p>
    </article>
  </section>
</template>

<style scoped>
.care-card { min-width: 0; }
.care-reports { grid-column: 1 / -1; }
.care-heading { display: flex; justify-content: space-between; align-items: center; gap: 10px 16px; flex-wrap: wrap; margin-bottom: 16px; }
.care-title { margin: 0; color: var(--pn-ink-900); font-size: 18px; line-height: 26px; font-weight: 600; }
.care-empty { margin: 0; color: var(--pn-ink-600); font-size: 14px; line-height: 20px; }

.manual-report {
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface-soft);
  margin-bottom: 0;
}
.manual-report-body { display: grid; gap: 12px; padding: 14px 16px 16px; }
.manual-report-actions { display: flex; justify-content: flex-end; gap: 10px; }

.care-entry {
  margin-top: 12px;
  padding: 16px;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface-soft);
  color: var(--pn-ink-900);
  font-size: 14px;
  line-height: 22px;
  overflow-wrap: anywhere;
}
.care-entry-heading { display: flex; justify-content: space-between; align-items: center; gap: 8px 12px; flex-wrap: wrap; margin-bottom: 8px; }
.care-entry-heading strong { color: var(--pn-ink-900); font-size: 15px; line-height: 22px; font-weight: 600; }
.care-entry-meta { color: var(--pn-ink-600); font-size: 13px; line-height: 20px; }
.care-entry p { margin: 4px 0; color: var(--pn-ink-600); font-size: 14px; line-height: 20px; }
.care-entry time { font-variant-numeric: tabular-nums; }

.care-report-field { margin-top: 10px; }
.review-hint { font-size: 13px; margin: 5px 0 0; color: var(--pn-ink-600); }
.manual-report { overflow: hidden; margin-bottom: 12px; }
.report-meta { display: flex; flex-wrap: wrap; gap: 6px 20px; color: var(--pn-ink-600); font-size: 13px; }
.pending-items { color: var(--pn-danger-deep); font-weight: 600; }
.care-entry .report-text { white-space: pre-wrap; background: var(--pn-surface); border-left: 3px solid var(--care-green); padding: 12px 16px; margin-top: 12px; line-height: 1.85; color: var(--pn-ink-900); }
.care-report-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin-top: 12px; }
.care-report-actions small { color: var(--pn-ink-600); margin-right: auto; }
.care-publish { margin-top: 0; }
.care-entry .care-published { margin-top: 10px; font-size: 13px; line-height: 18px; }

@media (max-width: 760px) {
  .care-report-actions { width: 100%; }
}
</style>
