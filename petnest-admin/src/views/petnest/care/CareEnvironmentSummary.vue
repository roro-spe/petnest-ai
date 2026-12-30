<script setup>
import { hasValue, metricValueText } from '../device/deviceUtils'

defineProps({ summary: Object })
</script>

<template>
  <aside class="care-environment" aria-label="当日房位环境">
    <strong>当日房位环境</strong>
    <span v-if="!summary">环境摘要暂不可用</span>
    <span v-else-if="!summary.hasData || summary.status === 'NO_DATA'">今日暂无环境上报</span>
    <template v-else>
      <span class="pn-tag" :data-tone="summary.status === 'ALERTED' ? 'danger' : 'success'">
        {{ summary.status === 'ALERTED' ? '有环境告警' : '环境正常' }}
      </span>
      <span>平均温度 {{ metricValueText(summary.avgTemperature, 'temperature') }}</span>
      <span v-if="hasValue(summary.minTemperature) && hasValue(summary.maxTemperature)">
        温度范围 {{ metricValueText(summary.minTemperature, 'temperature') }} – {{ metricValueText(summary.maxTemperature, 'temperature') }}
      </span>
      <span>平均湿度 {{ metricValueText(summary.avgHumidity, 'humidity') }}</span>
      <span>{{ summary.sampleCount }} 条读数 · {{ summary.alertCount }} 次告警</span>
    </template>
  </aside>
</template>

<style scoped>
.care-environment { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; padding: 8px; margin-top: 8px; border-radius: 6px; background: var(--pn-surface-soft); font-size: 13px; }
</style>
