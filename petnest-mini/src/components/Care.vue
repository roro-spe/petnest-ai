<script setup>
import { petAvatar } from '../services/pet-avatar.js'
import { computed, nextTick, ref, onMounted, onBeforeUnmount, watch } from 'vue'
import { ORDER_STATUS_MAP, messageForCode, FEEDBACK_TONE, speciesLabel } from '../services/constants.js'
import { store } from '../services/store.js'
import { shanghaiDateText, shanghaiDayRange, formatClock } from '../services/time.js'
import PnFeedback from './shared/PnFeedback.vue'

import PnPhotoGrid from './booking-care/PnPhotoGrid.vue'
import PnTrendChart from './booking-care/PnTrendChart.vue'
// #ifdef H5
import { createThumbnail } from '../services/photo-thumb.js'
// #endif

const props = defineProps({ api: Function, initialOrder: [String, Number] })
const MAX_TREND_POINTS = 120
const PAGE_SIZE = 20
const metricOptions = [{ value: 'temperature', label: '温度' }, { value: 'humidity', label: '湿度' }]

const orders = ref([])
const orderId = ref('')
const date = ref(shanghaiDateText(0))
const records = ref([])
const reports = ref([])
const photos = ref({})
const photoGridRef = ref(null)
let photoSeq = 0
const feedback = ref({ tone: FEEDBACK_TONE.INFO, text: '' })
const page = ref(1)
const total = ref(0)

const envMetric = ref('temperature')
const envResult = ref(null)
const envError = ref('')
const envLoading = ref(false)
let envSeq = 0

async function api(path, options) {
  const r = await props.api(path, options)
  if (r.statusCode !== 200) {
    const error = new Error((r.data && r.data.code) || '读取失败，请重试')
    error.statusCode = r.statusCode
    error.code = r.data && r.data.code ? r.data.code : ''
    throw error
  }
  return r.data
}

const orderLoading = ref(false)
const orderError = ref(false)
const loading = ref(false)
const queried = ref(false)
const orderIndex = computed(() => orders.value.findIndex(o => String(o.id) === String(orderId.value)))
let requestId = 0
let orderSeq = 0

const orderOptions = computed(() => orders.value.map(o => {
  const petName = o.petName || '宠物编号 ' + o.petId
  const status = ORDER_STATUS_MAP[o.status] || o.status
  const base = `${petName} · ${o.arrival?.slice(5)} 至 ${o.departure?.slice(5)} · ${status}`
  // 物种仅作附加片段：后端未返回或码值无中文映射时与原输出完全一致
  const species = o.breed || speciesLabel(o.species)
  return species ? `${base} · ${species}` : base
}))

const orderPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)))
const hasMoreOrders = computed(() => page.value * PAGE_SIZE < total.value)

async function loadOrders(append = false, silent = false) {
  const seq = ++orderSeq
  // 静默刷新（下拉刷新）不翻整页加载占位，保留已有列表避免闪烁
  if (!silent) orderLoading.value = true
  orderError.value = false
  try {
    const r = await api('/owner/orders?page=' + page.value + '&size=' + PAGE_SIZE)
    if (seq !== orderSeq) return
    const items = r.items || []
    orders.value = append ? [...orders.value, ...items] : items
    total.value = r.total || 0
    // 默认订单：优先页面带入的 initialOrder，其次首页的近期订单，最后取列表第一笔；
    // 选中后由下方 watch([orderId, date]) 自动加载当天照护内容，与设计稿"默认展示一只在住宠物"一致。
    if (orderIndex.value < 0) {
      if (props.initialOrder) {
        orderId.value = String(props.initialOrder)
      } else {
        const recentId = store.recentOrder && store.recentOrder.id
        const picked = (recentId && orders.value.find(o => o.id === recentId)) || orders.value[0]
        orderId.value = picked ? picked.id : ''
      }
    }
  } catch { if (seq === orderSeq) { if (append) page.value -= 1; orderError.value = true } }
  finally { if (seq === orderSeq && !silent) orderLoading.value = false }
}

function loadMoreOrders() {
  if (orderLoading.value || orderError.value || !hasMoreOrders.value) return
  page.value += 1
  loadOrders(true)
}

function pickMime(header) {
  if (!header) return ''
  const raw = header['Content-Type'] || header['content-type'] || header['Contenttype'] || ''
  return String(raw).split(';')[0].trim().toLowerCase()
}

/**
 * 懒加载某张照片（由网格可见性回调触发）。
 * H5：离屏 canvas 压缩为缩略图 data URL，源二进制不常驻；MP：写临时文件沿用原图路径（受限降级）。
 */
async function ensurePhoto(mediaId) {
  const existing = photos.value[mediaId]
  if (existing && (existing.thumb || existing.src)) return
  const seq = photoSeq
  try {
    const response = await props.api('/owner/media/' + mediaId, { responseType: 'arraybuffer' })
    if (seq !== photoSeq) return
    if (response.statusCode !== 200 || !response.data) return
    const mime = pickMime(response.header) || 'image/png'
    // #ifdef H5
    const { thumb, mime: outMime } = await createThumbnail(response.data, mime)
    if (seq !== photoSeq) {
      if (thumb.startsWith('blob:')) URL.revokeObjectURL(thumb)
      return
    }
    photos.value[mediaId] = { thumb, big: null, mime: outMime }
    // #endif
    // #ifdef MP-WEIXIN
    const base64 = uni.arrayBufferToBase64(response.data)
    const path = uni.env.USER_DATA_PATH + '/' + mediaId
    uni.getFileSystemManager().writeFileSync(path, base64, 'base64')
    photos.value[mediaId] = { src: path, path, mime }
    // #endif
  } catch { /* 单张照片读取失败忽略，保留骨架占位 */ }
}

/** 点击预览时才取大图；H5 保留大图 blob URL 直到页面释放，MP 直接复用临时文件路径。 */
async function ensureBig(mediaId) {
  const seq = photoSeq
  const existing = photos.value[mediaId]
  // #ifdef H5
  if (existing && existing.big) return existing.big
  try {
    const response = await props.api('/owner/media/' + mediaId, { responseType: 'arraybuffer' })
    if (seq !== photoSeq || response.statusCode !== 200 || !response.data) return ''
    const mime = pickMime(response.header) || 'image/png'
    const bigUrl = URL.createObjectURL(new Blob([response.data], { type: mime }))
    if (photos.value[mediaId]) photos.value[mediaId].big = bigUrl
    else photos.value[mediaId] = { thumb: '', big: bigUrl, mime }
    return bigUrl
  } catch {
    return existing && existing.thumb ? existing.thumb : ''
  }
  // #endif
  // #ifdef MP-WEIXIN
  return existing && existing.src
  // #endif
}

function clearPhotos() {
  photoSeq++
  // #ifdef H5
  for (const entry of Object.values(photos.value)) {
    if (!entry) continue
    if (entry.thumb && entry.thumb.startsWith('blob:')) URL.revokeObjectURL(entry.thumb)
    if (entry.big && entry.big.startsWith('blob:')) URL.revokeObjectURL(entry.big)
  }
  // #endif
  // #ifdef MP-WEIXIN
  for (const entry of Object.values(photos.value)) {
    try { if (entry && entry.path) uni.getFileSystemManager().unlinkSync(entry.path) } catch { /* 临时文件清理失败可忽略 */ }
  }
  // #endif
  photos.value = {}
  photoGridRef.value?.release?.()
}

/** 页面 onHide / onUnload 调用：释放缩略图、大图引用与网格观察器。 */
function releasePhotos() {
  clearPhotos()
}

/** 页面 onShow 调用：重连网格观察器，让可见格子重新懒加载。 */
function resumePhotos() {
  photoGridRef.value?.resume?.()
}

onBeforeUnmount(() => {
  requestId++
  // 使在途的环境请求失效；本组件不创建任何定时器。
  envSeq += 1
  clearPhotos()
})

// 切换订单或日期均自动重查（行为统一）。
watch([orderId, date], () => {
  requestId++
  loading.value = false
  queried.value = false
  feedback.value = { tone: FEEDBACK_TONE.INFO, text: '' }
  clearPhotos()
  clock.value = formatClock(Date.now()).slice(-5)
  showAll.value = false
  records.value = []
  reports.value = []
  photos.value = {}
  if (orderId.value) load()
})

// 切换订单、日期或指标时，立即清空旧的房间环境结果并让在途旧响应失效。
watch([orderId, date, envMetric], () => {
  envSeq += 1
  envResult.value = null
  envError.value = ''
  envLoading.value = false
  if (orderId.value) viewEnvironment()
})

async function load(silent = false) {
  const seq = ++requestId
  // 静默刷新（下拉刷新）不翻整页加载占位，保留已有照护内容避免闪烁
  if (!silent) loading.value = true
  if (!silent) queried.value = false
  const scope = orderId.value + '|' + date.value
  feedback.value = { tone: FEEDBACK_TONE.INFO, text: '' }
  try {
    const [c, r] = await Promise.all([
      api('/owner/orders/' + orderId.value + '/care?date=' + date.value),
      api('/owner/orders/' + orderId.value + '/reports?date=' + date.value)
    ])
    if (seq !== requestId || scope !== orderId.value + '|' + date.value) return
    queried.value = true
    records.value = c
    reports.value = r
    // 照片不在这里全量预载：由 PnPhotoGrid 视口可见性懒加载，进入视口才调 ensurePhoto 取缩略图
    clearPhotos()
  } catch {
    if (seq === requestId) {
      feedback.value = queried.value
        ? { tone: FEEDBACK_TONE.WARNING, text: '部分照片读取失败，请重新查看' }
        : { tone: FEEDBACK_TONE.ERROR, text: '照护读取失败，请重新查看' }
    }
  } finally { if (seq === requestId) loading.value = false }
}

onMounted(loadOrders)
watch(() => store.ordersVersion, () => loadOrders(false))
watch(() => props.initialOrder, id => { if (id) orderId.value = String(id) })

/* ---------------- 房间环境 ---------------- */

function hasReadingValue(value) {
  return value !== null && value !== undefined && value !== '' && Number.isFinite(Number(value))
}

function formatReading(value) {
  if (!hasReadingValue(value)) return '暂无数据'
  const number = Number(value)
  return Number.isInteger(number) ? number.toFixed(1) : String(number)
}

function metricLabel(metric) {
  return metric === 'temperature' ? '温度' : metric === 'humidity' ? '湿度' : String(metric || '环境')
}

function unitText(unit, metric) {
  const normalized = String(unit || '').toUpperCase()
  if (normalized === 'C' || normalized === '°C' || normalized === '℃') return '°C'
  if (normalized === '%' || normalized === 'PERCENT') return '%'
  if (unit) return String(unit)
  return metric === 'temperature' ? '°C' : metric === 'humidity' ? '%' : ''
}

function normalizePoints(points) {
  const source = (Array.isArray(points) ? points : []).filter(point => point && hasReadingValue(point.value))
  const timed = source.map((point, index) => ({ point, index, time: Date.parse(point.sampleAt) }))
  if (timed.length > 1 && timed.every(item => Number.isFinite(item.time))) {
    timed.sort((a, b) => a.time - b.time || a.index - b.index)
  }
  return timed.map(item => item.point)
}

// 等距抽样到至多 max 个真实样本点（包含首尾），不对数值做平均或改写。
function downsample(points, max) {
  if (points.length <= max) return points
  if (max < 2) return [points[0]]
  const last = points.length - 1
  const result = []
  for (let i = 0; i < max; i += 1) result.push(points[Math.round((i * last) / (max - 1))])
  return result
}

function sourceText(sources) {
  const list = Array.isArray(sources) ? sources : []
  const hasSimulated = list.includes('SIMULATED')
  const hasHuawei = list.includes('HUAWEI_IOT')
  if (hasSimulated && hasHuawei) return '模拟与真实'
  const names = []
  if (hasSimulated) names.push('模拟设备')
  if (hasHuawei) names.push('真实设备')
  for (const source of list) {
    if (source !== 'SIMULATED' && source !== 'HUAWEI_IOT' && !names.includes(String(source))) names.push(String(source))
  }
  return names.length ? names.join('、') : '暂无'
}

function envErrorText(error) {
  const code = error && (error.code || error.message)
  return messageForCode(code, '环境数据加载失败，请稍后重试')
}

const envPoints = computed(() => normalizePoints(envResult.value && envResult.value.points))
// 告警阈值只用当前环境响应里的后端下发值；切换订单/日期/指标时 envResult 已清空，不沿用旧阈值
const envThreshold = computed(() => {
  const t = envResult.value && envResult.value.threshold
  return t === null || t === undefined || t === '' || !Number.isFinite(Number(t)) ? null : Number(t)
})
const latestPoint = computed(() => (envPoints.value.length ? envPoints.value[envPoints.value.length - 1] : null))
const envStatus = computed(() => {
  const result = envResult.value
  if (!result) return ''
  if (result.status === 'NOT_IN_STAY') return 'NOT_IN_STAY'
  if (result.status === 'NO_DATA') return 'NO_DATA'
  return envPoints.value.length ? 'OK' : 'NO_DATA'
})
const envSources = computed(() => {
  const result = envResult.value
  const listed = result && Array.isArray(result.sources) ? result.sources.filter(Boolean) : []
  if (listed.length) return listed
  const seen = []
  for (const point of envPoints.value) {
    if (point && point.source && !seen.includes(point.source)) seen.push(point.source)
  }
  return seen
})
const envSourceText = computed(() => sourceText(envSources.value))
const envDisplayMetric = computed(() => (envResult.value && envResult.value.metric) || envMetric.value)
const envUnit = computed(() => unitText(envResult.value && envResult.value.unit, envDisplayMetric.value))
const envLatestText = computed(() => (latestPoint.value ? formatReading(latestPoint.value.value) + ' ' + envUnit.value : '暂无数据'))

const chartSamples = computed(() => downsample(envPoints.value, MAX_TREND_POINTS))
const envMinText = computed(() => {
  if (!envPoints.value.length) return '暂无数据'
  const values = envPoints.value.map(p => Number(p.value))
  return formatReading(Math.min(...values)) + ' ' + envUnit.value
})
const envMaxText = computed(() => {
  if (!envPoints.value.length) return '暂无数据'
  const values = envPoints.value.map(p => Number(p.value))
  return formatReading(Math.max(...values)) + ' ' + envUnit.value
})

async function viewEnvironment() {
  if (envLoading.value) return
  if (!orderId.value) {
    envError.value = '请先选择订单，再查看房间环境'
    return
  }
  const target = { orderId: orderId.value, date: date.value, metric: envMetric.value }
  let range
  try { range = shanghaiDayRange(target.date) } catch { envError.value = '照护日期无效，请重新选择'; return }
  const seq = ++envSeq
  envError.value = ''
  envResult.value = null
  envLoading.value = true
  try {
    const path = '/owner/orders/' + encodeURIComponent(target.orderId) + '/environment?metric=' + encodeURIComponent(target.metric) + '&from=' + encodeURIComponent(range.from) + '&to=' + encodeURIComponent(range.to)
    const data = await api(path)
    if (seq !== envSeq || target.orderId !== orderId.value || target.date !== date.value || target.metric !== envMetric.value) return
    envResult.value = data && typeof data === 'object' ? data : {}
  } catch (error) {
    if (seq !== envSeq || target.orderId !== orderId.value || target.date !== date.value || target.metric !== envMetric.value) return
    envError.value = envErrorText(error)
  } finally {
    if (seq === envSeq) envLoading.value = false
  }
}

/* 快捷日期：今天 / 昨天 / 前天（上海时区） */
const showAll = ref(false)
const hasPhotos = computed(() => records.value.some(x => x.media_id))
const clock = ref(formatClock(Date.now()).slice(-5))
const quickDateOptions = [
  { key: 'today', label: '今天', offset: 0 },
  { key: 'yesterday', label: '昨天', offset: -1 },
  ...[-2,-3,-4].map(offset => ({ key:String(offset), label:shanghaiDateText(offset).slice(5).replace('-', '/'), offset }))
]
const recentDay = computed(() => quickDateOptions.some(item => isQuickDate(item.offset)))
function isQuickDate(offset) { return date.value === shanghaiDateText(offset) }

function reportSource(source) {
  return source === 'LOCAL_TEMPLATE' ? '本地模板' : source === 'MANUAL' ? '人工填写' : source === 'SPRING_AI' ? 'Spring AI' : source || '来源未注明'
}

function reportEnvironmentText(summary) {
  if (!summary) return '环境摘要暂不可用'
  if (!summary.hasData || summary.status === 'NO_DATA') return '今日暂无环境上报'
  const readings = []
  if (summary.minTemperature != null && summary.maxTemperature != null) {
    readings.push('温度 ' + formatReading(summary.minTemperature) + '–' + formatReading(summary.maxTemperature) + ' °C')
  } else if (summary.avgTemperature != null) {
    readings.push('平均温度 ' + formatReading(summary.avgTemperature) + ' °C')
  }
  if (summary.avgHumidity != null) readings.push('平均湿度 ' + formatReading(summary.avgHumidity) + '%')
  readings.push(summary.status === 'ALERTED' ? '环境告警 ' + summary.alertCount + ' 次' : '环境正常')
  return readings.join(' · ')
}

async function showReportEnvironment(report) {
  const day = String(report.business_date || date.value).slice(0, 10)
  if (/^\d{4}-\d{2}-\d{2}$/.test(day)) date.value = day
  const summary = report.environmentSummary
  envMetric.value = summary?.avgTemperature == null && summary?.avgHumidity != null ? 'humidity' : 'temperature'
  await nextTick()
  if (!envResult.value && !envLoading.value) viewEnvironment()
  uni.pageScrollTo({ selector: '#care-environment', duration: 250 })
}

// 下拉刷新：静默重拉照护订单首屏；当前已选订单则静默重拉当日照护记录与日报。
async function refresh() {
  clock.value = formatClock(Date.now()).slice(-5)
  await loadOrders(false, true)
  if (orderId.value) await load(true)
}

// 触底加载：供包装页 onReachBottom 调用。
defineExpose({ loadMoreOrders, refresh, releasePhotos, resumePhotos })
</script>

<template>
  <view class="care">
    <view class="identity"><text>❀ 宠栖智联</text><text>上海时间　{{ clock }}　☀</text></view>
    <view class="nest-heading"><text>照护实况</text></view>
    <view class="care-console">
      <view v-if="orderLoading">正在读取订单…</view>
      <view v-else-if="orderError" role="alert">订单读取失败，<text @click="loadOrders(false)">点击刷新</text></view>
      <view v-else-if="!orders.length" class="app-empty">暂无照护订单</view>
      <picker v-else aria-label="照护订单" :value="Math.max(0, orderIndex)" class="care-picker" :range="orderOptions" @change="orderId = orders[$event.detail.value].id">
        <view class="pet-line">
        <image v-if="petAvatar(orders[orderIndex])" mode="aspectFill" :src="petAvatar(orders[orderIndex])" />
        <view class="picker-value">{{ orderOptions[orderIndex] || (orderId ? '订单 #' + orderId : '请选择订单') }}</view><text>⌄</text></view>
      </picker>

      <view v-if="orderPages > 1" class="care-pager">
        <text class="pager-text">第 {{ page }} / {{ orderPages }} 页 · 共 {{ total }} 条</text>
        <button v-if="hasMoreOrders" class="app-action pager-more" :disabled="orderLoading" @click="loadMoreOrders">加载更多</button>
      </view>

      <view class="quick-dates">
        <button
          v-for="item in quickDateOptions"
          :key="item.key"
          class="quick-chip"
          :class="{ active: isQuickDate(item.offset) }"
          :aria-pressed="isQuickDate(item.offset)"
          @click="date = shanghaiDateText(item.offset)"
        >{{ item.label }}</button>
        <picker mode="date" :value="date" aria-label="更多日期" @change="date = $event.detail.value"><view class="more-day">{{ recentDay ? '···' : date.slice(5) }}</view></picker>
      </view>
      <PnFeedback :tone="feedback.tone" :text="feedback.text" />
    </view>

    <view v-if="loading" class="app-empty">正在读取照护与日报…</view>
    <view v-else-if="orderId && queried" class="care-body">
      <view class="care-section">
        <view class="section-head">
          <view class="app-subheading">▣　照护照片</view>
          <text class="section-count">{{ records.filter(x => x.media_id).length }} 张</text>
        </view>
        <PnPhotoGrid
          ref="photoGridRef"
          :records="records"
          :photos="photos"
          :loading="loading"
          empty-text="暂无照护照片"
          :request-photo="ensurePhoto"
          :request-big="ensureBig"
        />
        <view v-if="hasPhotos" class="photo-tip">❧　点击照片可放大查看　❧</view>
      </view>

      <view class="care-section timeline">
        <view class="section-head">
          <view class="app-subheading">◷　照护时间线</view>
          <button v-if="records.length > 4" class="more-records" @click="showAll = !showAll">{{ showAll ? '收起' : '查看更多' }} ›</button>
        </view>
        <view v-if="!records.length" class="app-empty">暂无照护记录</view>
        <view v-for="r in (showAll ? records : records.slice(0,4))" :key="r.task_id" class="record">
          <text class="mark-time">{{ formatClock(r.performed_at).slice(-5) }}</text>
          <view class="record-head">
            <text class="record-title">{{ r.label }}</text>
            <text class="record-state" data-tone="success">已完成</text><text v-if="r.staffName" class="carer"> · {{ r.staffName }}</text>
          </view>
          <view class="record-note">{{ r.note }}</view>
        </view>
      </view>

      <view v-if="reports.length || queried" class="care-section">
        <view class="section-head">
          <view class="app-subheading">已发布日报</view>
          <text class="section-count">{{ reports.length }} 篇</text>
        </view>
        <view v-if="!reports.length" class="app-empty">暂无已发布日报</view>
        <view v-for="r in reports" :key="r.id" class="record report-card">
          <view class="report-meta">
            <text class="report-source">{{ reportSource(r.source) }} · 修订 {{ r.revision }}</text>
            <text class="record-state" data-tone="success">已发布</text>
          </view>
          <view class="record-note report-summary">{{ r.summary }}</view>
          <view class="report-pending">未完成：{{ r.pending_items || '无' }}</view>
          <button class="report-environment" @click="showReportEnvironment(r)">
            <text class="report-environment-label">当日房位环境</text>
            <text>{{ reportEnvironmentText(r.environmentSummary) }}</text>
            <text class="report-environment-link">查看当日趋势 ›</text>
          </button>
        </view>
      </view>
    </view>

    <view id="care-environment" class="environment">
      <view class="section-head"><view class="app-subheading">⌂　环境监测</view>
        <view class="env-tabs">
          <button v-for="item in metricOptions" :key="item.value" class="quick-chip" :class="{ active:envMetric === item.value }" @click="envMetric = item.value">{{ item.label }}</button>
        </view>
        <button class="more-records" :disabled="envLoading || !orderId" @click="viewEnvironment">{{ envLoading ? '加载中' : '刷新数据 ↻' }}</button>
      </view>
      <view v-if="!orderId" class="env-help">请先选择订单，再查看房间环境。</view>
      <PnFeedback v-if="envError" tone="error" :text="envError" />
      <view v-if="envResult" class="env-result">

        <template v-if="envStatus === 'OK'">
          <view class="env-split"><view>
            <view class="env-value">{{ envLatestText }}</view>
            <view class="env-range">最低 {{ envMinText }}<view>最高 {{ envMaxText }}</view></view>
          </view>
          <PnTrendChart :height="70" :points="chartSamples" :unit="envUnit" :metric="envDisplayMetric" :threshold-high="envThreshold" /></view>
          <view class="env-source">数据来源：{{ envSourceText }}</view>
          <view v-if="envResult.truncated" class="env-help">趋势图抽样展示 {{ chartSamples.length }} / {{ envPoints.length }} 个样本点，样本数按全部有效点统计。</view>
        </template>
        <view v-else-if="envStatus === 'NO_DATA'" class="env-message">房间设备暂无上报数据</view>
        <view v-else-if="envStatus === 'NOT_IN_STAY'" class="env-message">尚未入住或所选日期不在实际在住时段，暂无环境数据</view>
        <view v-else class="env-message">暂无环境数据</view>
      </view>
    </view>
  </view>
</template>

<style scoped>
.care { display: block; padding-bottom: 8rpx; color: var(--pn-ink-900); font-size: 15px; }

.care-console { padding: 24rpx; border: 1px solid var(--pn-line-faint); border-radius: var(--pn-radius-card); background: var(--pn-surface-soft); }
.console-head { display: flex; align-items: center; justify-content: space-between; gap: 16rpx; min-height: 48px; margin-bottom: 12rpx; }
.console-refresh { flex: none; min-height: 48px; padding: 8rpx 24rpx; font-size: 14px; line-height: 21px; }
.care-picker { display: flex; align-items: center; width: 100%; min-width: 0; min-height: 48px; padding: 12rpx 22rpx; box-sizing: border-box; border: 1px solid var(--pn-line-control); border-radius: var(--pn-radius-control); background: var(--pn-surface); }
.picker-value { width: 100%; min-width: 0; color: var(--pn-ink-900); font-size: 15px; font-weight: 600; line-height: 22px; overflow-wrap: anywhere; }
.care-pager { display: flex; align-items: center; justify-content: space-between; gap: 14rpx; margin-top: 14rpx; flex-wrap: wrap; }
.pager-text { color: var(--pn-ink-600); font-size: 13px; line-height: 20px; }
.pager-more { flex: none; width: auto; min-height: 44px; padding: 0 28rpx; font-size: 14px; }
.care-row { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: 14rpx; align-items: stretch; margin-top: 14rpx; }
.care-query { min-height: 48px; padding: 12rpx 22rpx; white-space: nowrap; }
.quick-dates { display: flex; gap: 12rpx; margin-top: 14rpx; }
.quick-chip {
  flex: 1 1 0;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  margin: 0;
  padding: 0 12rpx;
  border: 1px solid var(--pn-line-soft);
  border-radius: 999rpx;
  background: var(--pn-surface);
  color: var(--pn-brand-600);
  font-size: 14px;
  font-weight: 600;
  line-height: 1.3;
}
.quick-chip.active {
  border-color: var(--pn-brand-600);
  background: var(--pn-brand-50);
  color: var(--pn-brand-700);
  font-weight: 700;
}
.care-console .app-feedback { margin: 14rpx 0 0; }

.care-body { margin-top: 28rpx; }
.care-section + .care-section { margin-top: 28rpx; }
.section-head { display: flex; align-items: center; justify-content: space-between; gap: 16rpx; margin: 0 0 14rpx; }
.section-head .app-subheading { margin: 0; color: var(--pn-ink-900); font-size: 16px; font-weight: 650; line-height: 23px; }
.section-count { color: var(--pn-ink-600); font-size: 14px; font-weight: 500; line-height: 21px; }

.record { padding: 22rpx 24rpx; border: 1px solid var(--pn-line-faint); border-radius: var(--pn-radius-card); background: var(--pn-surface); }
.record + .record { margin-top: 14rpx; }
.record-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16rpx; flex-wrap: wrap; }
.record-title { flex: 1; min-width: 0; color: var(--pn-ink-900); font-size: 15px; font-weight: 600; line-height: 22px; overflow-wrap: anywhere; }
.record-state { flex: none; display: inline-flex; align-items: center; gap: 8rpx; padding: 4rpx 18rpx; border-radius: 999rpx; background: var(--pn-success-bg); color: var(--pn-success); font-size: 14px; font-weight: 600; line-height: 21px; }
.record-state::before { content: ''; width: 10rpx; height: 10rpx; border-radius: 50%; background: currentColor; }
.record-note { margin-top: 10rpx; color: var(--pn-ink-900); font-size: 15px; line-height: 24px; overflow-wrap: anywhere; }
.report-meta { display: flex; align-items: center; justify-content: space-between; gap: 16rpx; flex-wrap: wrap; }
.report-source { flex: 1; min-width: 0; color: var(--pn-ink-600); font-size: 14px; font-weight: 600; line-height: 21px; }
.report-summary { margin-top: 12rpx; }
.report-pending { margin-top: 10rpx; color: var(--pn-ink-600); font-size: 14px; line-height: 21px; overflow-wrap: anywhere; }
.report-environment { display: flex; flex-direction: column; align-items: flex-start; width: 100%; gap: 6rpx; margin-top: 14rpx; padding: 12rpx 16rpx; text-align: left; background: var(--pn-surface-soft); color: var(--pn-ink-900); font-size: 14px; line-height: 1.45; }
.report-environment-label, .report-environment-link { font-weight: 600; }
.report-environment-link { color: var(--pn-brand-700); }

.environment { margin-top: 28rpx; padding: 24rpx; border: 1px solid var(--pn-line-faint); border-radius: var(--pn-radius-card); background: var(--pn-surface-soft); }
.environment .env-title { margin: 0 0 8rpx; color: var(--pn-ink-900); font-size: 16px; font-weight: 650; line-height: 23px; }
.env-help { margin: 8rpx 0; color: var(--pn-ink-600); font-size: 14px; line-height: 21px; }
.env-controls { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: 14rpx; align-items: end; margin: 16rpx 0 8rpx; }
.env-metric { min-width: 0; }
.env-picker { display: flex; align-items: center; min-height: 48px; padding: 12rpx 20rpx; box-sizing: border-box; border: 1px solid var(--pn-line-control); border-radius: var(--pn-radius-control); background: var(--pn-surface); color: var(--pn-ink-900); font-size: 15px; line-height: 22px; }
.env-query { min-height: 48px; padding: 12rpx 28rpx; white-space: nowrap; }
.env-result { margin-top: 16rpx; padding: 24rpx; border: 1px solid var(--pn-line-soft); border-radius: var(--pn-radius-card); background: var(--pn-surface); }
.env-source { margin-bottom: 8rpx; color: var(--pn-brand-600); font-size: 14px; font-weight: 600; line-height: 21px; }
.env-summary { margin-bottom: 6rpx; color: var(--pn-ink-600); font-size: 14px; line-height: 21px; }
.env-truncated { color: var(--pn-warning); }
.env-latest { margin: 10rpx 0 4rpx; color: var(--pn-ink-900); font-size: 15px; line-height: 23px; }
.env-value { color: var(--pn-brand-600); font-size: 19px; font-weight: 700; }
.env-range { margin-bottom: 12rpx; color: var(--pn-ink-600); font-size: 14px; line-height: 21px; }
.env-message { padding: 8rpx 0; color: var(--pn-ink-600); font-size: 15px; line-height: 23px; }

@media (max-width: 350px) { .env-controls, .care-pager { grid-template-columns: minmax(0, 1fr); } }
.identity,.pet-line,.env-tabs { display:flex; align-items:center; gap:10px; }
.identity { justify-content:space-between; font-size:12px; color:#805036; }
.identity text:first-child { color:#913e1b; font:700 18px KaiTi,serif; }
.care .care-console,.care-section,.care .environment {
  margin-top:14rpx; padding:14rpx 20rpx; background:#fffbf6; border:1px solid #fff;
  border-radius:16px; box-shadow:0 3px 9px #7f42181c,0 1px 2px #7642211f;
}
.care .care-picker { display:block; border:0; background:none; padding:0; min-height:0; }
.pet-line image { width:34px; height:34px; border-radius:50%; flex:none; }
.picker-value { flex:1; font-size:14px; }
.care .quick-dates { align-items:center; gap:7rpx; margin-top:10rpx; }
.care .quick-chip,.more-day { min-width:0; min-height:29px; line-height:27px; border:1px solid #eadacb; background:#fffaf5; color:#674631; font-size:12px; padding:0 4px; text-align:center; border-radius:24px; }
.care .quick-chip.active { color:white; background:#9b441c; }
.more-day { min-width:25px; }
.more-records { margin:0; border:0; background:none; padding:0; color:#87502d; font-size:12px; line-height:23px; }
.more-records::after,.quick-chip::after { border:0; }
.care .care-body { margin:0; }
.care .care-section + .care-section { margin-top:14rpx; }
.section-head { margin-bottom:8px; }
.section-head .app-subheading { color:#60351f; font-size:15px; }
.photo-tip { font-size:11px; text-align:center; color:#866a54; margin-top:6px; }
.timeline .record { position:relative; margin:0 0 0 53px; padding:0 0 6px 13px; border:0; border-left:1px dashed #d4b091; border-radius:0; background:transparent; }
.timeline .record::before { content:''; position:absolute; top:7px; left:-4px; width:7px; height:7px; border-radius:50%; background:var(--pn-brand-600); }
.timeline .record:last-child { padding-bottom:0; border-color:transparent; }
.mark-time { position:absolute; left:-52px; font-size:13px; line-height:21px; }
.timeline .record-head { justify-content:flex-start; align-items:center; gap:7px; }
.timeline .record-title { flex:none; font-size:14px; }
.timeline .record-note,.carer { font-size:12px; line-height:17px; margin:1px 0 0; color:#715b4b; }
.timeline .record-state { font-size:11px; line-height:16px; padding:0 6px; }
.env-split { display:grid; align-items:center; grid-template-columns:34% minmax(0,1fr); gap:6px; }
.care .env-value { font-size:21px; font-weight:700; color:#502d1b; }
.care .env-range,.care .env-source { font-size:11px; line-height:17px; }
.env-tabs .quick-chip { flex:none; padding:0 14px; margin:0; }
.care .env-result { padding:0; border:0; margin-top:6px; background:none; }
</style>
