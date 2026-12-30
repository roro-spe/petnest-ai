<script setup>
/**
 * CheckinPhotoUpload —— 照护打卡照片上传控件
 *
 * 替代原生 input[file]：
 * - 选择后缩略图预览确认，可移除重选
 * - 类型预校验：仅 PNG / JPEG
 * - 大小预校验：默认 ≤ 10MB
 * - 可选压缩：canvas 等比缩放到最长边 1600，导出 JPEG 0.85
 *
 * 上传动作由父级完成（staffApi.post('/staff/media', FormData)），本控件只负责选图 / 校验 / 压缩 / 预览。
 */
import { onBeforeUnmount, ref } from 'vue'
import { Camera } from '@element-plus/icons-vue'

const props = defineProps({
  disabled: { type: Boolean, default: false },
  maxSizeMB: { type: Number, default: 10 }
})
const emit = defineEmits(['photo-change'])

const MAX_DIMENSION = 1600
const ACCEPTED_TYPES = ['image/png', 'image/jpeg']

const previewUrl = ref('')
const compressedFile = ref(null)
const validateError = ref('')

function revokePreview() {
  if (previewUrl.value) URL.revokeObjectURL(previewUrl.value)
  previewUrl.value = ''
  compressedFile.value = null
}

function compressImage(file) {
  return new Promise((resolve, reject) => {
    const img = new Image()
    const source = URL.createObjectURL(file)
    img.onload = () => {
      URL.revokeObjectURL(source)
      try {
        let { width, height } = img
        if (width > MAX_DIMENSION || height > MAX_DIMENSION) {
          const ratio = Math.min(MAX_DIMENSION / width, MAX_DIMENSION / height)
          width = Math.round(width * ratio)
          height = Math.round(height * ratio)
        }
        const canvas = document.createElement('canvas')
        canvas.width = width
        canvas.height = height
        const ctx = canvas.getContext('2d')
        ctx.drawImage(img, 0, 0, width, height)
        canvas.toBlob(blob => {
          if (!blob) {
            reject(new Error('图片压缩失败，请换一张照片重试'))
            return
          }
          const name = file.name.replace(/\.[^.]+$/, '') + '.jpg'
          resolve(new File([blob], name, { type: 'image/jpeg', lastModified: Date.now() }))
        }, 'image/jpeg', 0.85)
      } catch (err) {
        reject(err)
      }
    }
    img.onerror = () => {
      URL.revokeObjectURL(source)
      reject(new Error('图片读取失败，请换一张照片重试'))
    }
    img.src = source
  })
}

const processing = ref(false)
let selection = 0
async function onChange(raw) {
  if (!raw || props.disabled) return
  onRemove()
  const current = selection
  if (!ACCEPTED_TYPES.includes(raw.type)) {
    validateError.value = '仅支持 PNG / JPEG 格式照片'
    return
  }
  if (raw.size > props.maxSizeMB * 1024 * 1024) {
    validateError.value = `照片不能超过 ${props.maxSizeMB}MB`
    return
  }
  processing.value = true
  try {
    const file = await compressImage(raw)
    if (current !== selection) return
    compressedFile.value = file
    previewUrl.value = URL.createObjectURL(file)
    emit('photo-change', { file, previewUrl: previewUrl.value })
  } catch (err) {
    if (current === selection) validateError.value = err.message || '图片处理失败，请重试'
  } finally {
    if (current === selection) processing.value = false
  }
}

function onRemove() {
  selection++
  processing.value = false
  revokePreview()
  validateError.value = ''
  emit('photo-change', null)
}

onBeforeUnmount(() => {
  selection++
  revokePreview()
})

defineExpose({ onRemove })
</script>

<template>
  <div class="checkin-upload">
    <label class="checkin-upload__picker" :class="{ 'is-disabled': disabled }"
      @dragover.prevent @drop.prevent="onChange($event.dataTransfer.files[0])">
      <input type="file" aria-label="照护照片" accept="image/png,image/jpeg" :disabled="disabled"
        @change="onChange($event.target.files[0]); $event.target.value = ''" />
      <Camera aria-hidden="true" />
      <strong role="status">{{ processing ? '正在处理照片…' : previewUrl ? '点击或拖入新照片替换' : '选择照护照片，或拖到这里' }}</strong>
    </label>
    <p v-if="validateError" class="checkin-upload__error" role="alert">{{ validateError }}</p>
    <div v-if="previewUrl" class="checkin-upload__preview">
      <el-image :src="previewUrl" :preview-src-list="[previewUrl]" preview-teleported fit="cover" alt="照护照片预览" />
      <el-button size="small" :disabled="disabled" @click="onRemove">移除重选</el-button>
    </div>
    <p v-else class="checkin-upload__hint pn-muted">支持 PNG / JPEG，单张不超过 {{ maxSizeMB }}MB，上传前可预览确认。</p>
  </div>
</template>

<style scoped>
.checkin-upload { display: grid; gap: 8px; }
.checkin-upload__picker {
  position: relative;
  display: grid;
  justify-items: center;
  gap: 6px;
  padding: 18px 12px;
  text-align: center;
  border: 1px dashed var(--pn-line-control);
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface-soft);
  color: var(--pn-brand-700);
  cursor: pointer;
}
.checkin-upload__picker svg { width: 28px; height: 28px; }
.checkin-upload__picker input { position: absolute; width: 1px; height: 1px; opacity: 0; }
.checkin-upload__picker:not(.is-disabled):hover, .checkin-upload__picker:focus-within { border-color: var(--pn-brand-600); background: var(--pn-brand-50); outline: 2px solid var(--pn-brand-600); }
.checkin-upload__picker.is-disabled { opacity: .65; cursor: not-allowed; }
.checkin-upload__preview { display: flex; align-items: center; gap: 12px; }
.checkin-upload__preview :deep(.el-image) {
  width: 88px;
  height: 88px;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-control);
  overflow: hidden;
  background: var(--pn-brand-50);
}
.checkin-upload__preview :deep(.el-image__inner) { cursor: zoom-in; }
.checkin-upload__error { margin: 0; color: var(--pn-danger); font-size: 13px; line-height: 18px; }
.checkin-upload__hint { margin: 0; font-size: 13px; line-height: 18px; }
</style>
