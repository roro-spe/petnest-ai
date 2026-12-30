<script setup>
import { petAvatar } from '@/utils/petAvatar'
import { money, payLabel, orderStatusLabel, speciesText } from './common'
import { formatShanghai } from '@/utils/shanghaiTime'
import PnPagination from '@/components/petnest/PnPagination.vue'

const props = defineProps({
  orders: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  busy: { type: Boolean, default: false },
  writable: { type: Boolean, default: true },
  total: { type: Number, default: 0 },
  page: { type: Number, default: 1 },
  pageSize: { type: Number, default: 20 },
  queryNo: { type: String, default: '' },
  queryStatus: { type: String, default: '' }
})

const emit = defineEmits([
  'update:queryNo',
  'update:queryStatus',
  'apply-filters',
  'refresh',
  'change-page',
  'stay',
  'extend',
  'bill',
  'cancel'
])

const STATUS_OPTIONS = Object.entries({
  RESERVED: '待入住',
  CHECKED_IN: '寄养中',
  CHECKED_OUT: '已离店',
  CANCELLED: '已取消'
})

function statusTone(status) {
  switch (status) {
    case 'CHECKED_IN': return 'success'
    case 'RESERVED': return 'warning'
    case 'CHECKED_OUT':
    case 'CANCELLED': return 'info'
    default: return ''
  }
}

function ownerLabel(order) {
  return order.ownerName || '主人'
}

/**
 * 主人行文案：姓名（缺失回退「主人」）+ 联系电话。
 * ownerPhone 为员工联系主人所需，按原号码展示不脱敏；缺失时不拼接分隔符。
 */
function ownerLine(order) {
  const name = ownerLabel(order)
  const phone = String(order.ownerPhone || '').trim()
  return phone ? `${name} · ${phone}` : name
}

function fmtTime(instant) {
  return instant ? formatShanghai(instant) : ''
}
</script>

<template>
  <div class="order-table">
    <div class="pn-card order-filters-card">
      <form class="pn-toolbar" @submit.prevent="emit('apply-filters', false)">
        <label class="pn-field field-order-no">订单号
          <el-input
            :model-value="queryNo"
            maxlength="64"
            placeholder="搜索订单号"
            clearable
            @update:model-value="emit('update:queryNo', $event)"
          />
        </label>
        <label class="pn-field field-status">订单状态
          <el-select
            :model-value="queryStatus"
            placeholder="全部状态"
            clearable
            @update:model-value="emit('update:queryStatus', $event)"
          >
            <el-option v-for="[code, label] in STATUS_OPTIONS" :key="code" :value="code" :label="label" />
          </el-select>
        </label>
        <div class="filter-actions">
          <el-button type="primary" native-type="submit">查询订单</el-button>
          <el-button @click="emit('apply-filters', true)">重置</el-button>
          <el-button link @click="emit('refresh')">刷新</el-button>
        </div>
      </form>
    </div>

    <p v-if="error" role="alert" class="pn-alert" data-tone="danger">{{ error }}</p>

    <div class="pn-card orders-card">
      <div class="pn-card-head">
        <div class="heading-group">
          <h3 class="pn-card-title">寄养订单</h3>
          <span class="count-pill">共 {{ total }} 笔</span>
        </div>
      </div>

      <el-table :data="orders" v-loading="loading" stripe>
        <el-table-column label="订单号 / 状态" min-width="150">
          <template #default="{ row }">
            <strong>{{ row.orderNo }}</strong>
            <span class="pn-tag order-status" :data-tone="statusTone(row.status)">{{ orderStatusLabel(row.status) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="宠物 / 主人" min-width="190">
          <template #default="{ row }">
            <div class="pet-line">
              <img v-if="petAvatar(row)" :src="petAvatar(row)" class="order-avatar" alt="">
              <strong>{{ row.petName }}</strong>
              <span v-if="speciesText(row.species)" class="pet-species">{{ speciesText(row.species) }}</span>
            </div>
            <small class="row-sub">{{ ownerLine(row) }}</small>
          </template>
        </el-table-column>
        <el-table-column label="房位" min-width="100">
          <template #default="{ row }">{{ row.slotCode }}</template>
        </el-table-column>
        <el-table-column label="预约日期" min-width="140">
          <template #default="{ row }">
            <div>入住 {{ row.arrival }}</div>
            <div>离店 {{ row.departure }}</div>
            <small v-if="row.checkInAt" class="row-sub">入住 {{ fmtTime(row.checkInAt) }}</small>
            <small v-if="row.checkOutAt" class="row-sub">离店 {{ fmtTime(row.checkOutAt) }}</small>
          </template>
        </el-table-column>
        <el-table-column label="费用 / 支付" min-width="190">
          <template #default="{ row }">
            <strong>{{ row.priced ? money(row.totalCents) : '未计价' }}</strong>
            <small class="row-sub">
              {{ payLabel(row.paymentStatus) }} · 已付 {{ money(row.paidCents) }}
              <span v-if="row.refundedCents"> · 退款 {{ money(row.refundedCents) }}</span>
              <span v-if="row.outstandingCents != null" class="row-balance">待收 {{ money(row.outstandingCents) }}</span>
            </small>
          </template>
        </el-table-column>
        <el-table-column label="操作" min-width="166">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button v-if="writable && row.status === 'RESERVED'" size="small" type="primary" :disabled="busy" @click="emit('stay', row, 'check-in')">办理入住</el-button>
              <el-button v-if="writable && row.status === 'CHECKED_IN'" size="small" type="primary" :disabled="busy" @click="emit('stay', row, 'check-out')">办理离店</el-button>
              <el-button size="small" link @click="emit('bill', row)">账单</el-button>
              <el-dropdown v-if="writable && (row.status === 'RESERVED' || row.status === 'CHECKED_IN')" trigger="click" @command="command => emit(command, row)">
                <el-button size="small" link aria-label="更多订单操作">更多</el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item command="extend">续住</el-dropdown-item>
                    <el-dropdown-item v-if="row.status === 'RESERVED'" command="cancel">取消预订</el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
            </div>
          </template>
        </el-table-column>
        <template #empty>
          <div class="pn-empty">{{ loading ? '正在读取订单' : '没有符合条件的订单' }}</div>
        </template>
      </el-table>

      <PnPagination
        :page="page"
        :page-size="pageSize"
        :total="total"
        @change="emit('change-page', $event)"
      />
    </div>
  </div>
</template>

<style scoped>
.order-table { display: grid; grid-template-columns: minmax(0, 1fr); gap: 16px; min-width: 0; }
.order-filters-card { padding: 18px 20px; }
.order-filters-card .pn-toolbar { flex-wrap: wrap; align-items: flex-end; gap: 12px 16px; }
.field-order-no { width: 220px; }
.field-status { width: 180px; }
.filter-actions { display: flex; align-items: center; gap: 8px; }
.orders-card { min-width: 0; padding: 20px 24px 22px; }
.heading-group { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 10px; }
.count-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border: 1px solid var(--pn-line-soft);
  border-radius: 999px;
  background: var(--pn-surface-soft);
  color: var(--pn-ink-600);
  font-size: 13px;
  line-height: 20px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.row-sub { display: block; margin-top: 2px; color: var(--pn-ink-500); font-size: 13px; line-height: 18px; font-variant-numeric: tabular-nums; }
.order-avatar { width:30px; height:30px; border-radius:50%; object-fit:cover; }
.pet-line { display: flex; align-items: center; flex-wrap: wrap; gap: 2px 6px; min-width: 0; }
.pet-species {
  display: inline-flex;
  align-items: center;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--pn-accent-soft);
  color: var(--pn-warning);
  font-size: 12px;
  line-height: 18px;
  font-weight: 600;
  white-space: nowrap;
}
.order-status { display: table; margin-top: 5px; }
.row-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 6px; }
.row-actions :deep(.el-button + .el-button) { margin-left: 0; }
.row-balance { display: block; }
.orders-card :deep(.el-table__body-wrapper) { overflow-x: auto; }
@media (max-width: 1440px) {
  .orders-card { padding-left: 14px; padding-right: 14px; }
}
</style>
