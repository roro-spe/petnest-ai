<script setup>
/**
 * CareCheckinDialog —— 照护打卡弹窗
 *
 * 弹窗内备注 / 待传照片 / 已传媒体 ID 为本面板本地草稿；提交时把
 * { note, file, mediaId } 回传容器，由容器完成上传与 /staff/tasks/.../complete 请求。
 * 弹窗关闭约束（不可点遮罩关闭、忙碌态禁用关闭）与原实现保持一致。
 */
import { ref, watch } from 'vue'
import CheckinPhotoUpload from './CheckinPhotoUpload.vue'

const props = defineProps({
  petName: { type: String, default: '' },
  task: { type: Object, default: null },
  error: { type: String, default: '' },
  busy: { type: Boolean, default: false }
})

const emit = defineEmits(['close', 'complete'])

const note = ref('')
const pendingFile = ref(null)
const mediaId = ref('')

function onPhotoChange(payload) {
  pendingFile.value = payload ? payload.file : null
  if (!payload) mediaId.value = ''
}

function resetDraft() {
  note.value = ''
  pendingFile.value = null
  mediaId.value = ''
}

// 成功提交后由父级直接清空 task，也要丢弃上一条的照片和备注。
watch(() => props.task?.id, resetDraft)

function onClose() {
  resetDraft()
  emit('close')
}

function onSubmit() {
  if (!props.busy && (pendingFile.value || mediaId.value)) {
    emit('complete', { note: note.value, file: pendingFile.value, mediaId: mediaId.value })
  }
}
</script>

<template>
  <el-dialog
    :model-value="!!task"
    title="记录照护打卡"
    width="min(92vw, 520px)"
    destroy-on-close
    :close-on-click-modal="false"
    :close-on-press-escape="!busy"
    :show-close="!busy"
    @update:model-value="visible => { if (!visible) onClose() }"
  >
    <form v-if="task" id="care-check-in-form" class="care-form" @submit.prevent="onSubmit">
      <strong class="care-form-title">{{ petName ? petName + ' · ' : '' }}{{ task.label }}</strong>
      <p v-if="task.instruction" class="pn-muted">{{ task.instruction }}</p>
      <p v-if="task.pet_notes" class="care-form-note">宠物注意事项：{{ task.pet_notes }}</p>
      <p v-if="error" class="care-error pn-alert" data-tone="danger" role="alert">{{ error }}</p>
      <label class="pn-field">执行备注 <el-input v-model="note" type="textarea" :rows="3" maxlength="1000" :disabled="busy" /></label>
      <div class="pn-field care-file-field">
        <span class="pn-label">照护照片（必填）</span>
        <CheckinPhotoUpload :key="task.id" :disabled="busy" @photo-change="onPhotoChange" />
      </div>
    </form>
    <template #footer>
      <el-button :disabled="busy" @click="onClose">关闭</el-button>
      <el-button type="primary" native-type="submit" form="care-check-in-form" :loading="busy" :disabled="!pendingFile && !mediaId">完成打卡</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.care-form { display: grid; gap: 14px; }
.care-form-title { color: var(--pn-ink-900); font-size: 16px; line-height: 24px; font-weight: 600; }
.care-form p { margin: 0; }
.care-form-note { padding: 10px 12px; border-radius: var(--pn-radius-control); background: var(--pn-warning-bg); color: var(--pn-warning-icon); font-size: 14px; line-height: 20px; }
.care-error { margin: 0; }
</style>
