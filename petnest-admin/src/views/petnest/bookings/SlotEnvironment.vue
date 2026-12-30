<script setup>
import { computed } from 'vue'
import { metricValueText } from '../device/deviceUtils'
import { formatShanghai } from '@/utils/shanghaiTime'

const props = defineProps({ environment: Object, compact: Boolean })
const status = computed(() => {
  const env = props.environment
  if (!env) return ['环境信息暂不可用', undefined]
  if (!env.deviceBound) return ['未绑定设备', undefined]
  if (env.hasOpenAlert) return [env.deviceOnline ? '环境告警 · 在线' : '环境告警 · 离线', 'danger']
  return env.deviceOnline ? ['设备在线', 'success'] : ['设备离线', 'warning']
})
</script>

<template>
  <div class="slot-environment">
    <span class="pn-tag" :data-tone="status[1]">{{ status[0] }}</span>
    <span v-if="environment?.deviceBound">
      温度 {{ metricValueText(environment.temperature, 'temperature') }} · 湿度 {{ metricValueText(environment.humidity, 'humidity') }}
    </span>
    <small v-if="!compact && environment?.sampleAt">最近上报 {{ formatShanghai(environment.sampleAt, true) }}</small>
  </div>
</template>

<style scoped>
.slot-environment { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 8px; font-size: 12px; }
.slot-environment small { flex-basis: 100%; color: var(--pn-ink-600); }
</style>
