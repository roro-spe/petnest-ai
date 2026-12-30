<script setup>
import { computed } from 'vue'
import { Picture } from '@element-plus/icons-vue'
import { formatShanghai } from '@/utils/shanghaiTime'

const props = defineProps({
  records: { type: Array, default: () => [] },
  photos: { type: Object, default: () => ({}) },
  failedPhotos: { type: Object, default: () => ({}) },
  loading: Boolean
})
const gallery = computed(() => props.records.map(r => props.photos[r.media_id]).filter(Boolean))
</script>

<template>
  <section class="care-card pn-card" aria-labelledby="care-records-heading">
    <div class="care-heading">
      <h2 id="care-records-heading" class="care-title"><Picture aria-hidden="true" />原始记录</h2>
      <span v-if="records.length" class="care-count">{{ records.length }} 条记录 · {{ gallery.length }} 张照片已加载</span>
    </div>
    <p v-if="!records.length" class="pn-empty">{{ loading ? '正在查询记录…' : '本日暂无照护记录' }}</p>
    <article v-for="record in records" :key="record.task_id" class="care-entry care-record">
      <el-image
        v-if="photos[record.media_id]"
        :src="photos[record.media_id]"
        :preview-src-list="gallery"
        :initial-index="gallery.indexOf(photos[record.media_id])"
        preview-teleported fit="cover" :alt="record.label + '的照护照片'"
      >
        <template #error><span class="photo-state">图片无法显示</span></template>
      </el-image>
      <span v-else class="photo-state">{{ !record.media_id ? '无照片' : failedPhotos[record.media_id] ? '加载失败' : '加载中…' }}</span>
      <div>
        <div class="record-head"><strong>{{ record.label }}</strong><time :datetime="record.performed_at">{{ record.performed_at ? formatShanghai(record.performed_at).slice(5) : '—' }}</time></div>
        <p class="record-note">{{ record.note || '无执行备注' }}</p>
        <small>任务 #{{ record.task_id }}</small>
        <p v-if="failedPhotos[record.media_id]" class="photo-error">照片加载失败，请重新查询照护。</p>
      </div>
    </article>
  </section>
</template>

<style scoped>
.care-heading, .record-head { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 6px; }
.care-heading { margin-bottom: 16px; }
.care-count, small, time, .photo-state { font-size: 13px; color: var(--pn-ink-600); }
.care-record { display: grid; grid-template-columns: clamp(72px, 8vw, 104px) minmax(0, 1fr); gap: 14px; padding: 12px; margin-top: 10px; border: 1px solid var(--pn-line-soft); border-radius: var(--pn-radius-card); background: var(--pn-surface-soft); overflow-wrap: anywhere; }
.record-note { margin: 5px 0; white-space: pre-wrap; font-size: 14px; }
.photo-state, .care-record :deep(.el-image) { display: grid; place-items: center; width: 100%; aspect-ratio: 1; align-self: start; background: var(--pn-brand-50); border-radius: var(--pn-radius-control); text-align: center; }
.care-record :deep(.el-image__inner) { cursor: zoom-in; }
.photo-error { margin: 4px 0 0; color: var(--pn-danger); font-size: 13px; }
</style>
