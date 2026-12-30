<script setup>
import { petAvatar } from '@/utils/petAvatar'
/**
 * CareQueuePanel —— 到点待办列表（纯展示区块）
 *
 * 数据与请求由容器 Care.vue 编排；本面板只接收待办队列并回传刷新 / 打卡动作。
 * 展示语义、空态文案、超时标红规则与原容器内实现保持一致。
 */
import { formatShanghai } from '@/utils/shanghaiTime'

defineProps({
  queue: { type: Array, default: () => [] },
  queueError: { type: Boolean, default: false },
  busy: { type: Boolean, default: false }
})

const emit = defineEmits(['refresh', 'checkin'])

const taskStatus = { PENDING: '待执行', NEEDS_REVIEW: '待补核', DONE: '已完成', CLOSED: '已关闭', CANCELLED: '已取消' }

function taskPill(status) {
  if (status === 'DONE' || status === 'CLOSED') return 'pill-leaf'
  if (status === 'NEEDS_REVIEW') return 'pill-hatch'
  if (status === 'PENDING') return 'pill-info'
  return 'pill-mute'
}

/** 待执行 / 待补核且已过计划时间：超时分级标红 */
function isOverdue(item) {
  return ['PENDING', 'NEEDS_REVIEW'].includes(item.status) && new Date(item.scheduled_at).getTime() < Date.now()
}

function timeText(instant) {
  if (!instant) return '—'
  // MM-DD HH:mm
  return formatShanghai(instant).slice(5)
}
</script>

<template>
  <section class="pn-card">
    <div class="care-heading">
      <h2 class="care-title">到点待办</h2>
      <span class="queue-scope">全店 · 每分钟刷新</span>
      <el-button size="small" @click="emit('refresh')">刷新待办</el-button>
    </div>
    <p v-if="queueError" role="alert">待办加载失败，请刷新</p>
    <p v-else-if="!queue.length" class="pn-muted">暂无到点任务</p>
    <template v-else>
      <div class="queue-list" tabindex="0" aria-label="全店最早的 50 项到点待办" role="region">
        <div v-for="item in queue" :key="item.id" class="queue-row" :class="{ 'queue-row--overdue': isOverdue(item) }">
          <div class="queue-row__main">
            <span class="queue-row__time">{{ timeText(item.scheduled_at) }}</span>
            <img v-if="petAvatar(item)" class="pn-pet-thumb" :src="petAvatar(item)" alt="" />
            <strong>{{ item.pet_name }}</strong><span>{{ item.label }}</span>
            <span class="pill" :class="taskPill(item.status)">{{ taskStatus[item.status] }}</span>
            <span v-if="isOverdue(item)" class="pn-tag" data-tone="danger">已超时</span>
          </div>
          <el-button v-if="['PENDING', 'NEEDS_REVIEW'].includes(item.status)" size="small" type="primary" plain :disabled="busy" @click="emit('checkin', item)">去打卡</el-button>
        </div>
      </div>
      <small v-if="queue.length >= 50">仅显示最早的 50 项任务</small>
    </template>
  </section>
</template>

<style scoped>
.care-heading { display: flex; justify-content: space-between; align-items: center; gap: 10px 16px; flex-wrap: wrap; margin-bottom: 16px; }
.care-title { margin: 0; color: var(--pn-ink-900); font-size: 18px; line-height: 26px; font-weight: 600; }

.queue-scope { margin-right: auto; color: var(--pn-ink-600); font-size: 13px; }
.queue-list { max-height: 260px; overflow: auto; padding-inline: 4px; }
.queue-row__main { overflow-wrap: anywhere; }
.queue-row { display: flex; justify-content: space-between; align-items: center; gap: 10px 16px; padding: 10px 0; border-bottom: 1px solid var(--pn-line-faint); }
.queue-row:last-child { border-bottom: 0; }
.queue-row__main { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 12px; min-width: 0; }
.queue-row__time { color: var(--pn-ink-600); font-variant-numeric: tabular-nums; }
.queue-row__main strong { color: var(--pn-ink-900); }
.queue-row--overdue .queue-row__time { color: var(--pn-danger); font-weight: 600; }
</style>
