<script setup>
/**
 * 多行原因弹层（底部抽屉）。
 * 用于取消预订、续住说明等需要多行文本的场景，替代单行 editable modal。
 * v-model:visible 控制显隐；confirm 回传去除首尾空白后的原因文本。
 */
import { ref, watch } from 'vue'

const props = defineProps({
  visible: { type: Boolean, default: false },
  title: { type: String, default: '请填写原因' },
  placeholder: { type: String, default: '请填写补充说明' },
  required: { type: Boolean, default: true },
  maxlength: { type: Number, default: 200 }
})
const emit = defineEmits(['update:visible', 'confirm', 'cancel'])

const reason = ref('')

watch(() => props.visible, open => {
  if (open) reason.value = ''
})

function close() {
  emit('update:visible', false)
}

function onCancel() {
  emit('cancel')
  close()
}

function onConfirm() {
  const text = reason.value.trim()
  if (props.required && !text) return
  emit('confirm', text)
  close()
}
</script>

<template>
  <view v-if="visible" class="reason-mask" @tap="onCancel">
    <view class="reason-sheet" @tap.stop>
      <view class="reason-title">{{ title }}</view>
      <textarea
        v-model="reason"
        class="reason-input"
        :placeholder="placeholder"
        :maxlength="maxlength"
        auto-height
        :cursor-spacing="100"
      />
      <view class="reason-actions">
        <button class="app-action" @click="onCancel">取消</button>
        <button class="app-action primary-action" :disabled="required && !reason.trim()" @click="onConfirm">确认</button>
      </view>
    </view>
  </view>
</template>

<style scoped>
.reason-mask {
  position: fixed;
  inset: 0;
  z-index: 40;
  display: flex;
  align-items: flex-end;
  background: rgba(21, 26, 45, 0.42);
}
.reason-sheet {
  width: 100%;
  padding: 28rpx 28rpx calc(28rpx + env(safe-area-inset-bottom));
  border-radius: 24rpx 24rpx 0 0;
  background: var(--pn-surface);
  box-shadow: var(--pn-shadow-pop);
}
.reason-title {
  color: var(--pn-ink-900);
  font-size: 17px;
  font-weight: 700;
  line-height: 24px;
  margin-bottom: 18rpx;
}
.reason-input {
  width: 100%;
  min-height: 120rpx;
  padding: 20rpx 22rpx;
  box-sizing: border-box;
  border: 1px solid var(--pn-line-control);
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface-soft);
  color: var(--pn-ink-900);
  font-size: 15px;
  line-height: 1.5;
}
.reason-actions {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16rpx;
  margin-top: 20rpx;
}
.reason-actions .app-action { width: 100%; }
</style>
