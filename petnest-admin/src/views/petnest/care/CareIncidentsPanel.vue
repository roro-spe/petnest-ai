<script setup>
/**
 * CareIncidentsPanel —— 异常照护区块
 *
 * 异常列表、跟进说明草稿与忙碌态由容器编排；本面板只持有新增异常的类型 /
 * 描述本地表单，并回传创建、更新、说明改动动作。请求仍走容器 staffApi。
 */
import { formatShanghai } from '@/utils/shanghaiTime'

const props = defineProps({
  incidents: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  incidentNotes: { type: Object, default: () => ({}) },
  incidentBusy: { type: Boolean, default: false },
  form: { type: Object, default: () => ({ category: 'REFUSAL', description: '' }) }
})

const emit = defineEmits(['create', 'update', 'update:note', 'update:form'])

const incidentLabels = { REFUSAL: '拒食', VOMITING: '呕吐', DIARRHEA: '腹泻', INJURY: '外伤', TASK_OVERDUE: '任务超时', OTHER: '其他' }
const incidentStatus = { OPEN: '待处理', FOLLOWING: '跟进中', CLOSED: '已关闭' }

function timeText(instant) {
  if (!instant) return '—'
  return formatShanghai(instant).slice(5)
}

function onCreate() {
  emit('create', { category: props.form.category, description: props.form.description })
}

function onUpdate(incident, status) {
  emit('update', incident, status, props.incidentNotes[incident.id] || '')
}
</script>

<template>
  <section class="care-card pn-card care-incidents" aria-labelledby="care-incidents-heading">
    <div class="care-heading">
      <h2 id="care-incidents-heading" class="care-title">异常照护</h2>
      <span class="care-count">{{ incidents.length }} 条</span>
    </div>
    <p class="pn-muted">异常记录仅供门店内部跟进，不默认推送给主人，也不自动写入公开日报。</p>
    <form class="incident-form" @submit.prevent="onCreate">
      <label class="pn-field">类型
        <el-select
          :model-value="form.category"
          aria-label="异常类型"
          @update:model-value="emit('update:form', { ...form, category: $event })"
        >
          <el-option v-for="(label, code) in incidentLabels" :key="code" :value="code" :label="label" />
        </el-select>
      </label>
      <label class="pn-field incident-desc">情况描述
        <el-input
          :model-value="form.description"
          maxlength="1000"
          placeholder="记录发现时间、原始情况与宠物状态"
          @update:model-value="emit('update:form', { ...form, description: $event })"
        />
      </label>
      <el-button type="primary" native-type="submit" :disabled="incidentBusy || loading">记录异常</el-button>
    </form>
    <p v-if="!incidents.length" class="care-empty pn-empty">本订单暂无异常记录</p>
    <article v-for="incident in incidents" :key="incident.id" class="care-entry incident-entry">
      <div class="care-entry-heading">
        <strong>{{ incident.category === 'ENVIRONMENT_ALERT' ? '环境异常' : (incidentLabels[incident.category] || incident.category) }} · {{ incidentStatus[incident.status] || incident.status }}</strong>
        <span class="care-entry-meta">{{ timeText(incident.reportedAt) }}</span>
      </div>
      <p class="record-note">{{ incident.description }}</p>
      <router-link v-if="incident.alertEventId" :to="{ path: '/petnest/incidents', query: { incidentId: incident.id } }">查看关联异常详情</router-link>
      <p v-if="incident.handlingNote" class="pn-muted">处理说明：{{ incident.handlingNote }}<span v-if="incident.closedAt"> · 关闭于 {{ timeText(incident.closedAt) }}</span></p>
      <div v-if="incident.status !== 'CLOSED'" class="incident-actions">
        <el-input
          :model-value="incidentNotes[incident.id] || ''"
          maxlength="1000"
          placeholder="填写跟进或处理说明"
          @update:model-value="emit('update:note', incident.id, $event)"
        />
        <el-button v-if="incident.status === 'OPEN'" :disabled="incidentBusy" @click="onUpdate(incident, 'FOLLOWING')">标记跟进</el-button>
        <el-button type="primary" :disabled="incidentBusy" @click="onUpdate(incident, 'CLOSED')">关闭异常</el-button>
      </div>
    </article>
  </section>
</template>

<style scoped>
.care-card { min-width: 0; }
.care-heading { display: flex; justify-content: space-between; align-items: center; gap: 10px 16px; flex-wrap: wrap; margin-bottom: 16px; }
.care-title { margin: 0; color: var(--pn-ink-900); font-size: 18px; line-height: 26px; font-weight: 600; }
.care-count { display: inline-flex; align-items: center; padding: 2px 10px; border-radius: 999px; background: var(--pn-brand-50); color: var(--pn-brand-700); font-size: 13px; line-height: 20px; font-weight: 600; }
.care-empty { margin: 0; color: var(--pn-ink-600); font-size: 14px; line-height: 20px; }

.care-incidents { display: grid; gap: 12px; margin-top: 16px; }
.incident-form { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 10px 12px; }
.incident-form .pn-field { display: grid; gap: 4px; font-size: 13px; color: var(--pn-ink-600); }
.incident-form .incident-desc { flex: 1 1 320px; }
.incident-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.incident-actions .el-input { flex: 1 1 260px; }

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
.care-entry .record-note { margin: 8px 0; color: var(--pn-ink-900); font-size: 14px; line-height: 22px; white-space: pre-wrap; }
</style>
