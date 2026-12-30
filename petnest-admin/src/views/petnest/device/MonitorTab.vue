<script setup>
/**
 * 实时监控 Tab：设备读数卡。
 * 正常 / 超阈值红（--pn-danger 系）/ 离线灰；展示最近上报时间与模拟/真实来源标识。
 * 设备来自父页轮询，趋势和告警跟随设备列表更新。
 */
import { computed, ref, watch } from 'vue'
import staffApi from '@/utils/staffApi'
import TrendChart from '@/components/petnest/TrendChart.vue'
import { formatShanghai } from '@/utils/shanghaiTime'
import {
  readingOf,
  readingText,
  bindingText,
  statusLabel,
  sourceLabel,
  scenarioLabel,
  ruleForMetric,
  hasValue
} from './deviceUtils'

const props = defineProps({
  filterText: { type: String, default: '' },
  devices: { type: Array, default: () => [] },
  rules: { type: Array, default: () => [] },
  mode: { type: String, default: '' },
  offlineAfterSeconds: { type: Number, default: 60 },
  loaded: { type: Boolean, default: false },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' }
})

const emit = defineEmits(['retry', 'alerts'])

function statusTone(status) {
  if (status === 'ONLINE') return 'success'
  if (status === 'OFFLINE') return 'info'
  return 'warning'
}

function isOffline(device) {
  return device.status === 'OFFLINE' || device.status === 'NO_DATA' || device.status === 'DISABLED'
}

function overThreshold(device, metric) {
  const item = readingOf(device, metric)
  const rule = ruleForMetric(props.rules, metric)
  if (!item || !rule || !hasValue(rule.threshold)) return false
  return Number(item.value) > Number(rule.threshold)
}

function readingClass(device, metric) {
  const item = readingOf(device, metric)
  if (!item) return 'missing'
  return overThreshold(device, metric) ? 'over' : ''
}

const days = ref(1)
const onlineCount = computed(() => props.devices.filter(d => d.status === 'ONLINE').length)
const samples = new Map()
function line(device, key) {
  const values = (device.history?.[key] || samples.get(device.id)?.[key] || []).slice(-18)
  const low = Math.min(...values)
  const scale = Math.max(.1, Math.max(...values) - low)
  return values.map((v,i) => [i * 96 / Math.max(1,values.length-1), 16 - 13 * (v-low)/scale].join(',')).join(' ')
}
const deviceCards = computed(() => props.devices.filter(d =>
  [d.name,d.externalId,bindingText(d.binding)].join(' ').toLowerCase().includes(props.filterText.trim().toLowerCase())
).map(device => ({
  device,
  offline: isOffline(device),
  tempOver: overThreshold(device, 'temperature'),
  humidityOver: overThreshold(device, 'humidity')
})))
const selected = ref('')
const metric = ref('temperature')
const TREND_LIMIT = 200
const trend = ref(null)
const trendError = ref('')
const trendPoints = computed(() => {
  const points = trend.value?.points
  if (!Array.isArray(points)) return []
  return points.filter(point => point?.sampleAt && Number.isFinite(Date.parse(point.sampleAt)) &&
    (typeof point.value === 'number' || (typeof point.value === 'string' && point.value.trim() !== '')) &&
    Number.isFinite(Number(point.value)))
    .sort((a, b) => Date.parse(a.sampleAt) - Date.parse(b.sampleAt))
})
const gapThresholdMs = computed(() => Number(trend.value?.gapThresholdMs) || 120000)
const missingGapCount = computed(() => trend.value?.missingGapCount ?? trend.value?.gaps?.length ?? 0)

function trendTime(value) {
  return value && Number.isFinite(Date.parse(value)) ? formatShanghai(value, true) : '—'
}
const openAlerts = ref(null)
const alertError = ref('')
const threshold = computed(() => {
  const value = ruleForMetric(props.rules, metric.value)?.threshold
  return hasValue(value) ? Number(value) : null
})

watch(() => props.devices, (devices, previous, cleanup) => {
  for (const id of samples.keys()) if (!devices.some(d => d.id === id)) samples.delete(id)
  for (const d of devices) {
    const history = samples.get(d.id) || { temperature: [], humidity: [] }
    if (d.lastReportAt && history.at !== d.lastReportAt) {
      for (const key of ['temperature','humidity']) {
        const value = readingOf(d,key)?.value
        if (hasValue(value)) history[key] = [...history[key], Number(value)].slice(-18)
      }
      history.at = d.lastReportAt
      samples.set(d.id,history)
    }
  }
  if (!devices.some(d => d.id === selected.value)) selected.value = devices[0]?.id ?? ''
  if (!props.loaded) return
  const controller = new AbortController()
  cleanup(() => controller.abort())
  staffApi.get('/staff/alerts', { params: { state: 'OPEN', page: 1, size: 3 }, signal: controller.signal })
    .then(data => {
      if (controller.signal.aborted) return
      openAlerts.value = data.items || []
      alertError.value = ''
    }).catch(error => {
      if (!controller.signal.aborted) alertError.value = error.message || '告警读取失败'
    })
}, { immediate: true })

// 跟随设备轮询更新，切换设备时立即撤下上一台设备的曲线。
watch([selected, metric, days, () => props.devices], async ([id, key, span], old, cleanup) => {
  if (id !== old[0] || key !== old[1] || span !== old[2]) {
    trend.value = null
    trendError.value = ''
  }
  if (id === '') return
  const controller = new AbortController()
  cleanup(() => controller.abort())
  const now = Date.now()
  const params = { metric: key, from: new Date(now - span * 86400000).toISOString(), to: new Date(now).toISOString(), limit: TREND_LIMIT }
  try {
    const data = await staffApi.get('/staff/devices/' + id + '/trend', { params, signal: controller.signal })
    if (controller.signal.aborted) return
    trend.value = { ...data, from: data?.from || params.from, to: data?.to || params.to }
    trendError.value = ''
  } catch (error) {
    if (!controller.signal.aborted) trendError.value = error.message || '趋势读取失败'
  }
}, { immediate: true })
</script>

<template>
  <section aria-label="设备与当前读数">
    <p v-if="error" class="pn-alert error" role="alert" data-tone="danger">
      <span>{{ error }}</span>
      <button type="button" class="secondary" :disabled="loading" @click="emit('retry')">重试</button>
    </p>
    <p v-else-if="loading && !loaded" class="pn-empty" role="status"><span>正在加载设备数据…</span></p>
    <p v-else-if="loaded && !devices.length && !error" class="pn-empty" role="status">
      <span>暂无设备，请先到“设备管理”注册设备。</span>
    </p>

    <p v-if="devices.length && !deviceCards.length" class="pn-empty">没有匹配的设备</p>
    <div v-if="deviceCards.length" class="device-list">
      <article
        v-for="card in deviceCards"
        :key="card.device.id"
        class="device-card pn-card"
        :data-selected="selected === card.device.id"
        :class="{ 'is-offline': card.offline, 'has-over': card.tempOver || card.humidityOver }"
        :data-device-id="card.device.id"
        :data-device-status="card.device.status"
      >
        <div class="card-head">
          <button class="pick" @click="selected = card.device.id"><span>♨</span> {{ card.device.name || '未命名设备' }}</button>
          <span class="pn-tag" :data-tone="statusTone(card.device.status)">{{ statusLabel(card.device.status) }}</span>
        </div>

        <dl class="readings">
          <div v-for="key in ['temperature','humidity']" :key="key" class="fact">
            <dd class="reading" :class="readingClass(card.device, key)">{{ readingText(card.device,key) }}</dd>
            <dt>{{ key === 'temperature' ? '温度' : '湿度' }}
              <svg viewBox="0 0 96 20" aria-hidden="true"><polyline :points="line(card.device,key)" fill="none" stroke="currentColor" stroke-width="2"/></svg>
            </dt>
          </div>
        </dl>

        <details><summary>{{ bindingText(card.device.binding) }} · {{ card.device.lastReportAt ? formatShanghai(card.device.lastReportAt, true).slice(-8) : '暂无上报' }}</summary>
        <dl class="facts">
          <div class="fact"><dt>外部编号</dt><dd>{{ card.device.externalId || '—' }}</dd></div>
          <div class="fact"><dt>来源</dt><dd>{{ sourceLabel(card.device.source) }}</dd></div>
          <div class="fact"><dt>最后上报时间</dt><dd>{{ card.device.lastReportAt ? formatShanghai(card.device.lastReportAt, true) : '暂无上报' }}</dd></div>
          <div class="fact"><dt>绑定位置</dt><dd>{{ bindingText(card.device.binding) }}</dd></div>
        </dl>

        <p v-if="mode === 'demo' && card.device.source === 'SIMULATED'" class="scenario-line">
          当前模拟场景：<strong>{{ scenarioLabel(card.device.scenario) }}</strong>
        </p>
        </details>
      </article>
    </div>
  </section>
  <div class="monitor-detail" v-if="loaded">
    <section class="pn-card">
      <div class="pn-card-head">
        <h4 class="pn-card-title">{{ metric === 'temperature' ? '温度' : '湿度' }}趋势</h4>
        <el-select v-if="devices.length" v-model="selected" aria-label="趋势设备" style="width: 170px">
          <el-option v-for="d in devices" :key="d.id" :value="d.id" :label="d.name || d.externalId" />
        </el-select>
        <el-radio-group v-model="metric" aria-label="趋势指标">
          <el-radio-button label="temperature">温度</el-radio-button>
          <el-radio-button label="humidity">湿度</el-radio-button>
        </el-radio-group>
        <el-radio-group size="small" v-model="days" aria-label="时间范围">
          <el-radio-button :label="1">24 小时</el-radio-button><el-radio-button :label="7">7 天</el-radio-button>
        </el-radio-group>
      </div>
      <p v-if="!devices.length" class="pn-empty">暂无设备</p>
      <p v-else-if="trendError" role="alert" class="pn-alert" data-tone="danger">{{ trendError }}</p>
      <p v-else-if="!trend" class="pn-muted">正在读取趋势…</p>
      <template v-else>
        <dl class="trend-meta pn-muted" data-testid="trend-coverage">
          <div><dt>查询范围（北京时间）</dt><dd>近 {{ days === 1 ? '24 小时' : '7 天' }}：{{ trendTime(trend.from) }} 至 {{ trendTime(trend.to) }}</dd></div>
          <div><dt>实际样本起止</dt><dd>{{ trendPoints.length ? `${trendTime(trendPoints[0].sampleAt)} 至 ${trendTime(trendPoints[trendPoints.length - 1].sampleAt)}` : '该区间暂无样本' }}</dd></div>
          <div><dt>样本数</dt><dd>{{ trendPoints.length }} 条</dd></div>
          <div v-if="trendPoints.length"><dt>缺测</dt><dd>已展示样本之间有 {{ missingGapCount }} 段间隔超过 {{ Math.round(gapThresholdMs / 60000 * 100) / 100 }} 分钟；缺测处不连线</dd></div>
        </dl>
        <p v-if="trend.truncated" class="pn-alert" data-tone="warning" role="status">样本已截断：此查询最多返回 {{ TREND_LIMIT }} 条，仅展示最早的返回样本及其统计；其余时间未展示，不代表缺测。</p>
        <TrendChart :key="String(!!trendPoints.length)" :points="trendPoints" :gaps="trend.gaps || []" :metric="metric"
          :from="trend.from" :to="trend.to" :upper-threshold="threshold" :gap-threshold-ms="gapThresholdMs" />
        <div class="metric-summary">
          <div v-for="(label,key) in {avg:'平均值',max:'最高值',min:'最低值'}" :key="key">{{ label }}<b>{{ trendPoints.length && hasValue(trend[key]) ? `${trend[key]} ${metric === 'temperature' ? '℃' : '%'}` : '—' }}</b></div>
        </div>
      </template>
    </section>
    <section class="pn-card">
      <div class="pn-card-head">
        <h4 class="pn-card-title">门店告警</h4>
        <el-button link type="primary" @click="emit('alerts')">查看全部 ›</el-button>
      </div>
      <p v-if="alertError" role="alert" class="pn-alert" data-tone="danger">{{ alertError }}</p>
      <p v-else-if="!openAlerts" class="pn-muted">正在读取告警…</p>
      <p v-else-if="!openAlerts.length" class="pn-empty">暂无未关闭告警</p>
      <template v-else>
        <div class="alert-item" :class="{ acknowledged:item.acknowledged }" v-for="item in openAlerts" :key="item.id">
          <el-button size="small" round @click="emit('alerts')">查看详情</el-button>
          <strong>{{ item.ruleName || item.ruleCode }} · {{ item.acknowledged ? '已确认' : '待确认' }}</strong>
          <div>{{ item.deviceName || item.externalId }} · {{ item.openedAt ? formatShanghai(item.openedAt, true) : '—' }}</div>
        </div>
      </template>
    </section>
  </div>
  <div v-if="devices.length" class="metric-summary pn-card">
    <div>设备在线率<b>{{ Math.round(onlineCount / devices.length * 100) }}%</b></div>
    <div>在线设备<b>{{ onlineCount }} / {{ devices.length }}</b></div>
    <div>读数超标设备<b>{{ devices.filter(d => overThreshold(d,'temperature') || overThreshold(d,'humidity')).length }} 台</b></div>
    <div>离线判定<b>{{ offlineAfterSeconds }} 秒</b></div>
  </div>
</template>

<style scoped>
.device-list { display:grid; gap:13px; grid-template-columns:repeat(auto-fit,minmax(min(237px,100%),1fr)); }
.device-card.pn-card,.monitor-detail .pn-card { padding:15px; min-width:0; background:#fffcf8; }
.device-card[data-selected="true"] { border-color:#cd8654; }
.card-head,.readings,.metric-summary,.fact dt { display:flex; gap:8px; align-items:center; justify-content:space-between; }
.card-head .pick { padding:0; border:0; background:none; font-family:inherit; color:#492d1c; text-align:left; cursor:pointer; font-size:15px; font-weight:600; }
.pick span { color:#a44e1b; background:#ffead2; border-radius:9px; padding:4px; }
.card-head .pn-tag { flex-shrink:0; font-size:12px; }
.readings { margin:13px 0 9px; }
.fact { flex:1; min-width:0; font-size:12px; color:#70594c; }
.fact dd { margin:0; color:#482c1c; }
.fact .reading { font-size:21px; font-weight:700; }
.fact .over,.over + dt svg { color:#c82b29; }
.fact .missing { color:#897d72; }
.fact svg { width:62%; color:#599659; }
.fact:last-child svg { color:#d79a20; }
.is-offline .fact svg { color:#aa9d90; }
details { font-size:12px; border-top:1px solid #ebdfd4; padding-top:9px; color:#745d51; }
summary { cursor:pointer; }
.facts .fact { display:flex; gap:8px; }
.monitor-detail { display:grid; grid-template-columns:minmax(0,1.95fr) minmax(310px,1fr); gap:16px; }
.monitor-detail .pn-card-head { flex-wrap:wrap; gap:8px; margin-bottom:8px; }
.monitor-detail :deep(.trend-chart) { padding:0; background:none; border:0; }
.monitor-detail :deep(.trend-chart-head) { display:none; }
.monitor-detail :deep(.trend-chart-canvas) { height:212px; }
.trend-meta { display:grid; gap:4px; margin:0 0 10px; font-size:13px; }
.trend-meta > div { display:flex; flex-wrap:wrap; gap:2px 8px; }
.trend-meta dt { font-weight:600; }
.trend-meta dd { margin:0; min-width:0; }
.alert-item { padding:14px 12px; margin:8px 0; border-radius:12px; border-left:4px solid #c44335; background:#fff2e9; font-size:14px; }
.alert-item div { margin-top:10px; font-size:13px; color:#745341; }
.alert-item button { float:right; border-radius:24px; min-height:26px; font-size:12px; background:#ffedba; border-color:#efca87; color:#853f13; }
.alert-item.acknowledged { border-left-color:#95a39c; background:#f3f3ef; }
.alert-item.acknowledged button { background:#e4eedf; border-color:#bbd7bd; color:#2e6144; }
.metric-summary { padding:8px; border-radius:16px; }
.metric-summary div { flex:1; padding:9px 15px; border-radius:12px; background:#fbf5ed; font-size:13px; color:#745341; }
.metric-summary div:nth-child(2) { background:#fdf0e9; }
.metric-summary div:nth-child(3) { background:#f0f4f4; }
.metric-summary b { display:block; color:#492d1c; font-size:18px; }
@media(max-width:1150px){.monitor-detail {grid-template-columns:minmax(0,1fr)} .metric-summary {display:grid; grid-template-columns:repeat(2,1fr)}}
</style>
