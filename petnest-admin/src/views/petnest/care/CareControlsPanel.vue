<script setup>
/**
 * CareControlsPanel —— 照护订单 / 日期选择控台
 *
 * 订单与日期值通过 update 事件回传容器；查询、刷新动作也由容器编排，
 * 本面板不直接发起请求。订单下拉选项文案与原实现保持一致。
 */
defineProps({
  orders: { type: Array, default: () => [] },
  orderId: { type: String, default: '' },
  date: { type: String, default: '' },
  busy: { type: Boolean, default: false },
  loading: { type: Boolean, default: false }
})

const emit = defineEmits(['update:orderId', 'update:date', 'refresh', 'submit'])

const orderStatus = { RESERVED: '待入住', CHECKED_IN: '寄养中', CHECKED_OUT: '已离店', CANCELLED: '已取消' }
</script>

<template>
  <form class="care-controls pn-card" @submit.prevent="emit('submit')">
    <label class="order-control pn-field">照护订单
      <el-select
        :model-value="orderId"
        :disabled="busy"
        filterable
        placeholder="选择订单，或输入本页订单号、宠物名"
        aria-label="照护订单"
        @update:model-value="emit('update:orderId', $event)"
      >
        <el-option v-for="order in orders" :key="order.id" :value="order.id" :label="`${order.orderNo} · ${order.petName || '未命名宠物'} · ${orderStatus[order.status]}`" />
      </el-select>
    </label>
    <label class="pn-field care-date-field">照护日期
      <el-date-picker
        :model-value="date"
        type="date"
        value-format="YYYY-MM-DD"
        :disabled="busy"
        aria-label="照护日期"
        @update:model-value="emit('update:date', $event)"
      />
    </label>
    <div class="care-actions">
      <el-button type="primary" native-type="submit" :disabled="busy || loading || !orderId || !date">查询照护</el-button>
      <el-button :disabled="busy" @click="emit('refresh')">刷新照护订单</el-button>
    </div>
    <p v-if="!orderId || !date" class="pn-muted care-hint">请先选择照护订单和日期，再查询照护任务与日报。</p>
  </form>
</template>

<style scoped>
.care-controls { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 14px 16px; }
.care-controls.pn-card { padding: 20px 24px; }
.order-control { flex: 1 1 340px; max-width: 480px; }
.care-date-field { flex: 0 1 190px; }
.care-date-field :deep(.el-date-editor), .order-control :deep(.el-select) { width: 100%; min-width: 0; }
.care-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.care-actions :deep(.el-button) { min-height: 44px; padding: 8px 18px; }
.care-hint { flex: 1 1 100%; margin: 0; color: var(--pn-ink-600); font-size: 14px; line-height: 20px; }

@media (max-width: 760px) {
  .care-controls.pn-card { padding: 16px; }
  .order-control,
  .care-date-field { flex: 1 1 100%; max-width: none; }
  .care-actions { width: 100%; }
}
</style>
