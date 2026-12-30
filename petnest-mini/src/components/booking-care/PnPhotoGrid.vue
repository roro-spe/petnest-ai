<script setup>
/**
 * 照护照片 3 列缩略图网格。
 * - 可见性懒加载：进入视口的格子才通过 requestPhoto 向父组件请求照片；
 * - 缩略图优先：列表渲染压缩后的小图，点击才经 requestBig 取大图并交 uni.previewImage；
 * - 内存回收：release() 断开观察器并清空已请求集合；父组件在 onHide/onUnload / 切换订单日期时调用；
 * - 未加载 / 失败的格子显示骨架占位，避免全量大图常驻。
 */
import { computed, ref, watch, onMounted, onBeforeUnmount, getCurrentInstance } from 'vue'
import { formatClock } from '../../services/time.js'

const props = defineProps({
  /** 照护记录：{ task_id, label, performed_at, note, media_id } */
  records: { type: Array, default: () => [] },
  /** media_id → { thumb, big, src, mime }（H5 缩略图 data URL / MP 本地文件路径） */
  photos: { type: Object, default: () => ({}) },
  loading: { type: Boolean, default: false },
  emptyText: { type: String, default: '暂无照片' },
  /** 懒加载请求某张照片：(mediaId) => Promise<void>，父组件确保 photos[mediaId] 就绪 */
  requestPhoto: { type: Function, default: null },
  /** 点击预览前请求大图：(mediaId) => Promise<void>，父组件确保 photos[mediaId].big 就绪 */
  requestBig: { type: Function, default: null }
})

const instance = getCurrentInstance()

const mediaRecords = computed(() => props.records.filter(record => record.media_id))

function photoUrl(mediaId) {
  const entry = props.photos[mediaId]
  if (!entry) return ''
  return entry.big || entry.thumb || entry.src || ''
}

const loadedRecords = computed(() =>
  mediaRecords.value.filter(record => photoUrl(record.media_id))
)

/* ---------------- 可见性懒加载 ---------------- */

let observer = null
const requested = ref(new Set())

function ensureRequested(mediaId) {
  if (!mediaId || requested.value.has(mediaId)) return
  requested.value.add(mediaId)
  if (typeof props.requestPhoto === 'function') props.requestPhoto(mediaId)
}

function observeCells() {
  if (observer) { observer.disconnect(); observer = null }
  observer = uni.createIntersectionObserver(instance, { observeAll: true, thresholds: [0] })
  observer.observe('.photo-cell', res => {
    const id = res && res.dataset && res.dataset.mediaId
    if (id) ensureRequested(id)
  })
}

onMounted(observeCells)
watch(mediaRecords, observeCells)

onBeforeUnmount(() => {
  if (observer) { observer.disconnect(); observer = null }
})

/** 释放观察器与已请求集合；父组件离开页面 / 切换订单日期时调用。 */
function release() {
  if (observer) { observer.disconnect(); observer = null }
  requested.value = new Set()
}

/** 重新挂载观察器；页面再次显示时调用，让可见格子重新懒加载。 */
function resume() {
  observeCells()
}

/* ---------------- 大图预览 ---------------- */

async function preview(record) {
  const list = loadedRecords.value
  if (!list.length) return
  const current = list.find(item => item.media_id === record.media_id)
  if (!current) return
  // 点击才取大图；大图失败时回退缩略图，仍可左右滑动浏览
  if (typeof props.requestBig === 'function') {
    try { await props.requestBig(current.media_id) } catch { /* 回退缩略图 */ }
  }
  const urls = list.map(record => photoUrl(record.media_id))
  uni.previewImage({ urls, current: photoUrl(current.media_id) })
}

defineExpose({ release, resume })
</script>

<template>
  <view class="photo-grid">
    <view v-if="loading" class="photo-row">
      <view v-for="n in 6" :key="n" class="photo-cell">
        <view class="photo-skeleton" />
      </view>
    </view>
    <template v-else-if="mediaRecords.length">
      <view class="photo-row">
        <view
          v-for="record in mediaRecords"
          :key="record.task_id || record.media_id"
          class="photo-cell"
          :data-media-id="record.media_id"
          @tap="preview(record)"
        >
          <image
            v-if="photoUrl(record.media_id)"
            class="photo-img"
            :src="photoUrl(record.media_id)"
            mode="aspectFill"
            :aria-label="record.label"
          />
          <view v-else class="photo-skeleton" />
          <text v-if="photoUrl(record.media_id)" class="photo-time">{{ formatClock(record.performed_at).slice(-5) }}</text>
        </view>
      </view>
    </template>
    <view v-else class="photo-empty">{{ emptyText }}</view>
  </view>
</template>

<style scoped>
.photo-grid { display: flex; flex-direction: column; gap: 7rpx; }
.photo-row {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 7rpx;
}
.photo-cell {
  position: relative;
  aspect-ratio: 16 / 9;
  border-radius: 14rpx;
  overflow: hidden;
  background: var(--pn-brand-50);
}
.photo-img {
  display: block;
  width: 100%;
  height: 100%;
}
.photo-skeleton {
  width: 100%;
  height: 100%;
  border-radius: 14rpx;
  background: linear-gradient(100deg, var(--pn-brand-100) 20%, var(--pn-brand-50) 40%, var(--pn-brand-100) 60%);
  background-size: 200% 100%;
}
.photo-time {
  position: absolute;
  left: 8rpx;
  bottom: 8rpx;
  max-width: calc(100% - 16rpx);
  padding: 0 8rpx;
  border-radius: 8rpx;
  background: #fffaf2dc;
  color: #482c1a;
  font-size: 11px;
  line-height: 16px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.photo-empty {
  padding: 32rpx 16rpx;
  color: var(--pn-ink-500);
  font-size: 14px;
  line-height: 21px;
  text-align: center;
}
@media (prefers-reduced-motion: reduce) {
  .photo-skeleton { animation: none; background: var(--pn-brand-100); }
}
</style>
