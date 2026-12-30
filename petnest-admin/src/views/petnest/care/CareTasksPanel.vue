<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { Clock } from '@element-plus/icons-vue'
import { formatShanghai } from '@/utils/shanghaiTime'

const props = defineProps({
  tasks: { type: Array, default: () => [] },
  selectedOrder: { type: Object, default: null },
  plans: { type: Array, default: () => [] },
  templateId: { type: [String, Number], default: '' },
  busy: Boolean,
  loading: Boolean
})
const emit = defineEmits(['update:templateId', 'start-completion', 'adjust', 'assign'])
const taskStatus = { PENDING: '待执行', NEEDS_REVIEW: '待补核', DONE: '已完成', CLOSED: '已关闭', CANCELLED: '已取消' }
const now = ref(Date.now())
let timer
onMounted(() => { timer = setInterval(() => { now.value = Date.now() }, 30000) })
onBeforeUnmount(() => clearInterval(timer))
const timeline = computed(() => props.tasks.map(task => {
  const time = Date.parse(task.scheduled_at)
  const actionable = ['PENDING', 'NEEDS_REVIEW'].includes(task.status)
  return { task, time: Number.isFinite(time) ? time : Infinity, actionable, late: actionable && time < now.value }
}).sort((a, b) => a.time - b.time))
const completed = computed(() => props.tasks.filter(t => t.status === 'DONE').length)
</script>

<template>
  <section class="care-card pn-card" aria-labelledby="care-tasks-heading">
    <div class="care-heading">
      <h2 id="care-tasks-heading" class="care-title"><Clock aria-hidden="true" />照护任务</h2>
      <span v-if="tasks.length" class="task-total">共 {{ tasks.length }} 项 · 已完成 {{ completed }} 项</span>
    </div>
    <div v-if="selectedOrder?.status === 'RESERVED'" class="care-assign">
      <label class="pn-field">入住计划
        <el-select :model-value="templateId" aria-label="入住计划" @update:model-value="emit('update:templateId', $event)">
          <el-option v-for="plan in plans" :key="plan.id" :value="plan.id" :label="plan.name" />
        </el-select>
      </label>
      <el-button :disabled="busy || !plans.length" @click="emit('assign')">分配给未入住订单</el-button>
    </div>
    <table v-if="tasks.length" class="care-tasks" aria-label="按计划时间排列的照护任务">
      <tbody>
        <tr v-for="{ task, time, actionable, late } in timeline" :key="task.id" :data-state="task.status" :class="{ 'task-row--overdue': late }">
          <th scope="row">
            <time :datetime="task.scheduled_at" :title="Number.isFinite(time) ? formatShanghai(task.scheduled_at) : ''">{{ Number.isFinite(time) ? formatShanghai(task.scheduled_at).slice(11, 16) : '—' }}</time>
          </th>
          <td>
            <div class="task-head">
              <strong>{{ task.label }}</strong>
              <span class="care-status pill" :data-state="task.status">{{ taskStatus[task.status] || task.status }}</span>
              <span v-if="late" class="overdue">已超时</span>
            </div>
            <p v-if="task.instruction">{{ task.instruction }}</p>
            <p v-if="task.change_reason">调整原因：{{ task.change_reason }}</p>
            <p v-if="task.pet_notes" class="notice">宠物注意事项：{{ task.pet_notes }}</p>
            <div v-if="actionable" class="task-actions">
              <el-button size="small" type="primary" :disabled="busy || loading" @click="emit('start-completion', task)">记录打卡</el-button>
              <el-button v-if="task.status === 'PENDING'" size="small" :disabled="busy || loading" @click="emit('adjust', task)">调整</el-button>
            </div>
          </td>
        </tr>
      </tbody>
    </table>
    <p v-else class="pn-empty">{{ loading ? '正在查询任务…' : '本日暂无任务' }}</p>
  </section>
</template>

<style scoped>
.care-heading, .care-assign, .task-head, .task-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.care-heading { justify-content: space-between; margin-bottom: 16px; }
.care-assign { align-items: end; margin-bottom: 14px; }
.care-assign label { flex: 1 1 160px; }
.task-total, td p { color: var(--pn-ink-600); font-size: 13px; }
.care-tasks { width: 100%; table-layout: fixed; border-spacing: 0; text-align: left; }
tr { --dot: var(--care-amber); }
tr[data-state='DONE'] { --dot: var(--care-green); }
tr[data-state='CANCELLED'], tr[data-state='CLOSED'] { --dot: var(--pn-line-control); }
tr.task-row--overdue { --dot: var(--pn-danger-fill); }
th, td { vertical-align: top; padding: 10px 0 16px; }
th { width: 76px; position: relative; font: 600 14px/24px var(--pn-font-mono, monospace); color: var(--pn-brand-700); }
th::before, th::after { content: ''; position: absolute; }
tr:not(:last-child) th::before { top: 22px; bottom: -22px; right: 15px; width: 2px; background: var(--pn-line-soft); }
th::after { right: 11px; top: 17px; width: 10px; height: 10px; background: var(--dot); border-radius: 50%; box-shadow: 0 0 0 4px var(--pn-surface); }
td { overflow-wrap: anywhere; }
tr:not(:last-child) td { border-bottom: 1px dashed var(--pn-line-soft); }
td p { margin: 5px 0 0; white-space: pre-wrap; }
.task-actions { margin-top: 10px; }
.care-status { color: var(--pn-warning); background: var(--pn-warning-bg); }
.care-status[data-state='DONE'] { color: var(--pn-success); background: var(--pn-success-bg); }
.care-status:is([data-state='CLOSED'],[data-state='CANCELLED']) { color: var(--pn-ink-600); background: var(--pn-surface-muted); }
.overdue, .task-row--overdue time, td .notice { color: var(--pn-danger-deep); font-size: 13px; font-weight: 600; }
</style>
