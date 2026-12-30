<script setup>
/**
 * 页面内日期选择器（基于原生 picker mode="date" 封装）。
 * 支持 min / max 约束，v-model 绑定 'YYYY-MM-DD' 文本。
 */
const props = defineProps({
  /** 当前选中日期 'YYYY-MM-DD' */
  value: { type: String, default: '' },
  /** 可选最早日期 'YYYY-MM-DD' */
  min: { type: String, default: '' },
  /** 可选最晚日期 'YYYY-MM-DD' */
  max: { type: String, default: '' },
  /** 前置标签（如“离店日期”） */
  label: { type: String, default: '' },
  placeholder: { type: String, default: '请选择日期' },
  disabled: { type: Boolean, default: false }
})
const emit = defineEmits(['update:value', 'change'])

function onChange(event) {
  const v = event.detail.value
  emit('update:value', v)
  emit('change', v)
}
</script>

<template>
  <picker mode="date" :start="min" :end="max" :value="value" :disabled="disabled" @change="onChange">
    <view class="pn-date-field" :class="{ 'is-placeholder': !value }">
      <text v-if="label" class="pn-date-label">{{ label }}：</text>{{ value || placeholder }}
    </view>
  </picker>
</template>

<style scoped>
.pn-date-field {
  display: flex;
  align-items: center;
  min-height: 48px;
  padding: 16rpx 22rpx;
  border: 1px solid var(--pn-line-control);
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface);
  color: var(--pn-ink-900);
  font-size: 15px;
  line-height: 22px;
  overflow-wrap: anywhere;
}
.pn-date-field.is-placeholder { color: var(--pn-ink-500); }
.pn-date-label { color: var(--pn-ink-600); font-weight: 600; }
</style>
