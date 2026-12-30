<script setup>
/**
 * 结构化反馈条。
 * 用 tone 语义决定配色，彻底替代“消息文本全等判断样式”的旧做法。
 * tone: success 成功（绿）/ warning 警告（黄）/ error 错误（红）/ info 提示（靛蓝）
 */
const props = defineProps({
  tone: {
    type: String,
    default: 'info',
    validator: value => ['success', 'warning', 'error', 'info'].includes(value)
  },
  text: { type: String, default: '' }
})
</script>

<template>
  <view v-if="text" class="pn-feedback" :data-tone="props.tone" role="alert">
    <text class="pn-feedback__text">{{ text }}</text>
    <slot />
  </view>
</template>

<style scoped>
.pn-feedback {
  margin: 18rpx 0;
  padding: 18rpx 22rpx;
  border: 1px solid var(--pn-line-soft);
  border-left: 4px solid var(--pn-info);
  border-radius: var(--pn-radius-control);
  background: var(--pn-info-bg);
  color: var(--pn-info);
  font-size: 14px;
  line-height: 21px;
  overflow-wrap: anywhere;
}
.pn-feedback__text { overflow-wrap: anywhere; }

.pn-feedback[data-tone='success'] {
  border-left-color: var(--pn-success);
  background: var(--pn-success-bg);
  color: var(--pn-success);
}
.pn-feedback[data-tone='warning'] {
  border-left-color: var(--pn-warning-icon);
  background: var(--pn-warning-bg);
  color: var(--pn-warning);
}
.pn-feedback[data-tone='error'] {
  border-left-color: var(--pn-danger-fill);
  background: var(--pn-danger-bg);
  color: var(--pn-danger);
}
.pn-feedback[data-tone='info'] {
  border-left-color: var(--pn-info);
  background: var(--pn-info-bg);
  color: var(--pn-info);
}
</style>
