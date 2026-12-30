<template>
  <el-dialog
    v-model="visible"
    :title="title"
    :width="dialogWidth"
    align-center
    class="pn-confirm-dialog"
    :close-on-click-modal="!loading"
    :close-on-press-escape="!loading"
  >
    <template v-if="refund" #header><div class="refund-title"><b>!</b> {{ title }}</div><small>请确认退款信息并填写退款原因</small></template>
    <p v-if="description" class="pn-confirm-dialog__desc">{{ description }}</p>
    <slot />

    <!-- 退款结构化明细：已付 / 应退 / 保留 + 规则 + 渠道与到账 + 必填原因 -->
    <div v-if="refund" class="pn-refund">
      <div class="pn-refund__rows">
        <div class="pn-refund__row">
          <span class="pn-refund__label">已付金额</span>
          <span class="pn-refund__amount">{{ money(refund.paidCents) }}</span>
        </div>
        <div class="pn-refund__row pn-refund__row--refundable">
          <span class="pn-refund__label">应退金额</span>
          <span class="pn-refund__amount">{{ money(refund.refundableCents) }}</span>
        </div>
        <div class="pn-refund__row">
          <span class="pn-refund__label">按规则保留</span>
          <span class="pn-refund__amount">{{ money(refund.retainedCents) }}</span>
        </div>
        <p v-if="refund.ruleNote" class="pn-refund__rule">{{ refund.ruleNote }}</p>
      </div>

      <dl class="pn-refund__meta">
        <div v-if="refund.channel">
          <dt>退款渠道</dt>
          <dd>{{ refund.channel }}</dd>
        </div>
        <div v-if="refund.arrivalNote">
          <dt>到账时间</dt>
          <dd>{{ refund.arrivalNote }}</dd>
        </div>
      </dl>

      <el-form label-position="top" class="pn-refund__reason" @submit.prevent>
        <el-form-item :label="reasonLabel" :required="reasonRequired">
          <el-input
            :model-value="reason"
            type="textarea"
            :rows="3"
            :placeholder="reasonPlaceholder"
            maxlength="200"
            show-word-limit
            :disabled="loading"
            @update:model-value="onReasonInput"
          />
        </el-form-item>
      </el-form>
      <p class="pn-refund__sync-tip">该原因将同步告知主人。</p>
    </div>

    <template #footer>
      <el-button :disabled="loading" @click="onCancel">{{ cancelText }}</el-button>
      <el-button
        :type="confirmButtonType"
        :loading="loading"
        :disabled="confirmDisabled"
        @click="onConfirm"
      >
        {{ confirmText }}
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  /** 双向绑定弹窗显隐（v-model） */
  modelValue: { type: Boolean, default: false },
  /** 弹窗标题 */
  title: { type: String, default: '确认操作' },
  /** 纯文本正文；需要自定义内容时用默认插槽 */
  description: { type: String, default: '' },
  /** 确认按钮文案 */
  confirmText: { type: String, default: '确认' },
  /** 取消按钮文案 */
  cancelText: { type: String, default: '取消' },
  /** 危险操作：确认按钮使用危险色（删除 / 取消退款等） */
  danger: { type: Boolean, default: false },
  /** 确认按钮加载态（提交中置灰并禁止重复点击） */
  loading: { type: Boolean, default: false },
  disableConfirm: { type: Boolean, default: false },
  /**
   * 退款明细数据结构，传 null 表示普通确认弹窗。
   * @property {number}  paidCents      已付金额（分）
   * @property {number}  refundableCents 应退金额（分）
   * @property {number}  retainedCents  保留金额（分）
   * @property {string}  [ruleNote]     退款规则说明
   * @property {string}  [channel]      退款渠道
   * @property {string}  [arrivalNote]  到账时间说明
   * @property {boolean} [reasonRequired=true] 是否必填退款原因
   * @property {string}  [reasonLabel] 原因输入框标签
   * @property {string}  [reasonPlaceholder] 原因占位文案
   */
  refund: { type: Object, default: null },
  /** 退款原因文本（v-model:reason），同步主人 */
  reason: { type: String, default: '' },
  /** 退款原因是否必填；未传时跟随 refund.reasonRequired，默认 true */
  reasonRequired: { type: Boolean, default: undefined }
})

const emit = defineEmits([
  'update:modelValue',
  'update:reason',
  'confirm',
  'cancel'
])

const visible = computed({
  get: () => props.modelValue,
  set: val => emit('update:modelValue', val)
})

const dialogWidth = computed(() => (props.refund ? '620px' : '440px'))

const reasonRequired = computed(() => {
  if (props.reasonRequired !== undefined) return props.reasonRequired
  return props.refund?.reasonRequired ?? true
})

const reasonLabel = computed(() => props.refund?.reasonLabel || '退款原因')
const reasonPlaceholder = computed(
  () => props.refund?.reasonPlaceholder || '请填写取消 / 退款原因，将同步告知主人'
)

const confirmButtonType = computed(() => (props.danger || props.refund ? 'danger' : 'primary'))

const confirmDisabled = computed(() => {
  if (props.loading || props.disableConfirm) return true
  if (props.refund && reasonRequired.value && !props.reason.trim()) return true
  return false
})

function money(cents) {
  return '¥' + ((Number(cents) || 0) / 100).toFixed(2)
}

function onConfirm() {
  if (confirmDisabled.value) return
  emit('confirm', { reason: props.reason.trim() })
}

function onReasonInput(value) {
  emit('update:reason', value)
}

function onCancel() {
  emit('cancel')
  emit('update:modelValue', false)
}
</script>

<style scoped>
.pn-confirm-dialog__desc {
  margin: 0;
  color: var(--pn-ink-600);
  font-size: 15px;
  line-height: 23px;
}

.pn-refund {
  margin-top: 16px;
}

.pn-refund__rows {
  display: grid;
  gap: 8px;
  padding: 12px 14px;
  background: var(--pn-surface-soft);
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-control);
}

.pn-refund__row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.pn-refund__row--refundable {
  padding: 10px 0;
  border-block: 1px dashed var(--pn-line-soft);
}
.pn-refund__row--refundable .pn-refund__amount {
  font-size: 22px;
  color: var(--pn-success-deep);
  font-weight: 700;
}

.pn-refund__label {
  color: var(--pn-ink-600);
  font-size: 14px;
}

.pn-refund__amount {
  color: var(--pn-ink-900);
  font-size: 15px;
  font-variant-numeric: tabular-nums;
}

.pn-refund__rule {
  margin: 10px 2px 0;
  color: var(--pn-ink-600);
  font-size: 13px;
  line-height: 20px;
}

.pn-refund__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 24px;
  margin: 12px 2px 0;
}

.pn-refund__meta > div {
  display: flex;
  gap: 6px;
  font-size: 14px;
}

.pn-refund__meta dt {
  color: var(--pn-ink-600);
}

.pn-refund__meta dd {
  margin: 0;
  color: var(--pn-ink-900);
}

.pn-refund__reason {
  margin-top: 14px;
}

.pn-refund__sync-tip {
  margin: 4px 2px 0;
  color: var(--pn-ink-500);
  font-size: 12px;
  line-height: 18px;
}
.refund-title { display:flex; align-items:center; gap:10px; font-weight:700; font-size:21px; }
.refund-title b { display:inline-grid; place-items:center; background:#c1481f; color:white; width:26px; height:26px; border-radius:50%; font-size:17px; }
.refund-title + small { display:block; margin:4px 0 0 36px; color:#806957; }
.pn-confirm-dialog__desc { color:#75431e; font-weight:600; }
.pn-refund .pn-refund__rows { background:linear-gradient(130deg,#fff5e9,#fffaf4); padding:17px 20px; border-radius:16px; }
.pn-refund .pn-refund__meta { justify-content:space-between; }
.pn-refund .pn-refund__rule { margin:0; font-size:13px; }
</style>
