<script setup>
/**
 * CarePublishDialog —— 日报发布确认弹窗
 *
 * 发布目标与摘要由容器持有；本面板只渲染预览并回传确认动作。
 * 确认后的请求（幂等键、乐观锁 version）仍由容器 confirmPublish 完成。
 */
import { computed } from 'vue'
import PnConfirmDialog from '@/components/petnest/PnConfirmDialog.vue'
import CareEnvironmentSummary from './CareEnvironmentSummary.vue'

const props = defineProps({
  target: { type: Object, default: null },
  summary: { type: String, default: '' },
  error: { type: String, default: '' },
  petName: { type: String, default: '' },
  date: { type: String, default: '' },
  busy: { type: Boolean, default: false }
})

const emit = defineEmits(['confirm', 'close'])

const visible = computed({
  get: () => !!props.target,
  set: v => { if (!v) emit('close') }
})
</script>

<template>
  <PnConfirmDialog
    v-model="visible"
    title="发布日报"
    :loading="busy"
    confirm-text="确认发布"
    @confirm="emit('confirm')"
  >
    <div v-if="target" class="publish-preview">
      <p v-if="error" class="pn-alert" data-tone="danger" role="alert">{{ error }}</p>
      <p class="pn-muted">请核对宠物、日期和正文。确认后，主人将看到这份日报。</p>
      <dl class="publish-preview__meta">
        <template v-if="petName"><dt>宠物</dt><dd>{{ petName }}</dd></template>
        <dt>版本</dt><dd>修订 {{ target.revision }}</dd>
        <dt>订单</dt><dd>{{ target.orderNo || ('订单 #' + target.order_id) }}</dd>
        <dt>日期</dt><dd>{{ date || target.business_date }}</dd>
      </dl>
      <p class="publish-preview__summary">{{ summary || '（暂无内容）' }}</p>
      <CareEnvironmentSummary :summary="target.environmentSummary" />
      <p v-if="target.evidence_refs" class="pn-muted">依据任务：{{ target.evidence_refs }}</p>
      <p v-if="target.pending_items" class="pn-muted">未完成项：{{ target.pending_items }}</p>
    </div>
  </PnConfirmDialog>
</template>

<style scoped>
.publish-preview { display: grid; gap: 10px; overflow-wrap: anywhere; }
.publish-preview__summary { max-height: 36vh; overflow: auto; }
.publish-preview__meta { display: grid; grid-template-columns: auto 1fr; gap: 4px 12px; margin: 0; font-size: 14px; }
.publish-preview__meta dt { color: var(--pn-ink-600); }
.publish-preview__meta dd { margin: 0; color: var(--pn-ink-900); }
.publish-preview__summary {
  margin: 0;
  padding: 12px 14px;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface-soft);
  color: var(--pn-ink-900);
  white-space: pre-wrap;
  line-height: 22px;
}
</style>
