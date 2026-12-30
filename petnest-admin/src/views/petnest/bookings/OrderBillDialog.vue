<script setup>
import { money, payLabel } from './common'
import { formatShanghai } from '@/utils/shanghaiTime'

defineProps({
  modelValue: { type: Boolean, default: false },
  bill: { type: Object, default: null },
  billError: { type: String, default: '' },
  billExporting: { type: Boolean, default: false }
})

const emit = defineEmits(['update:modelValue', 'print', 'export'])

function fmtTime(instant) {
  return instant ? formatShanghai(instant, true) : ''
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    title="订单账单"
    width="720px"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <p v-if="billError" role="alert" class="pn-alert" data-tone="danger">{{ billError }}</p>
    <p v-else-if="!bill" class="pn-muted">正在加载账单…</p>

    <template v-else>
      <div class="bill-summary">
        <div>
          <strong>{{ bill.orderNo }}</strong>
          <p>{{ bill.arrival }} 至 {{ bill.departure }} · {{ bill.nights }} 晚</p>
        </div>
        <div class="bill-total">
          <span>{{ bill.pricingStatus === 'PRICED' ? '合计' : '历史订单未计价' }}</span>
          <strong>{{ money(bill.totalCents) }}</strong>
        </div>
        <div v-if="bill.originalTotalCents!=null">取消前应付 {{ money(bill.originalTotalCents) }} · 取消后保留 {{ money(bill.totalCents) }} · 下方为原费用快照</div>
        <div v-else>寄养费 {{ money(bill.roomFeeCents) }} · 服务费 {{ money(bill.serviceFeeCents) }}</div>
      </div>
      <div class="bill-payment">
        <strong>{{ payLabel(bill.paymentStatus) }}</strong>
        <span>已付 {{ money(bill.paidCents) }}</span>
        <span>退款 {{ money(bill.refundedCents) }}</span>
        <span>待收 {{ money(bill.outstandingCents) }}</span>
      </div>

      <div v-if="bill.serviceItems && bill.serviceItems.length" class="bill-service-items">
        <p class="pn-muted">服务费项目：</p>
        <ul>
          <li v-for="fee in bill.serviceItems" :key="fee.id ?? fee.code">
            {{ fee.name }}<template v-if="fee.code">（{{ fee.code }}）</template><template v-if="fee.quantity>1"> × {{ fee.quantity }}</template> {{ money(fee.priceCents) }}
          </li>
        </ul>
      </div>

      <div v-if="bill.nightly && bill.nightly.length" class="table-scroll">
        <el-table :data="bill.nightly" size="small">
          <el-table-column label="住宿夜" prop="night" min-width="100" />
          <el-table-column label="基础价" min-width="100">
            <template #default="{ row }">{{ money(row.basePriceCents) }}</template>
          </el-table-column>
          <el-table-column label="规则" min-width="140">
            <template #default="{ row }">{{ row.ruleNote || '基础价' }}</template>
          </el-table-column>
          <el-table-column label="本夜价格" min-width="100">
            <template #default="{ row }">{{ money(row.priceCents) }}</template>
          </el-table-column>
        </el-table>
      </div>

      <div v-if="bill.transactions && bill.transactions.length" class="table-scroll">
        <el-table :data="bill.transactions" size="small">
          <el-table-column label="流水时间" min-width="170">
            <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="类型" min-width="80">
            <template #default="{ row }">{{ row.type === 'PAYMENT' ? '支付' : '退款' }}</template>
          </el-table-column>
          <el-table-column label="金额" min-width="100">
            <template #default="{ row }">{{ money(row.amountCents) }}</template>
          </el-table-column>
          <el-table-column label="说明" min-width="160">
            <template #default="{ row }">{{ row.reason || '—' }}</template>
          </el-table-column>
        </el-table>
      </div>

      <div v-if="bill.changes && bill.changes.length" class="bill-changes">
        <p v-for="c in bill.changes" :key="c.createdAt + c.newDeparture">
          续住：{{ c.oldDeparture }} → {{ c.newDeparture }}，补款 {{ money(c.amountDeltaCents) }}，{{ c.note || '—' }}
        </p>
      </div>
      <p v-if="bill.review">评价：{{ bill.review.rating }} 星 · {{ bill.review.comment || bill.review.content || '无文字' }}</p>
    </template>

    <template #footer>
      <div class="bill-footer">
        <el-button @click="emit('update:modelValue', false)">关闭</el-button>
        <el-button :disabled="!bill" @click="emit('print')">打印账单</el-button>
        <el-button type="primary" :loading="billExporting" :disabled="!bill" @click="emit('export')">导出 CSV</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.bill-summary, .bill-payment { display: flex; flex-wrap: wrap; align-items: center; gap: 10px 20px; }
.bill-summary { background: #fff4e8; padding: 18px; border-radius: 16px; color: #70462d; }
.bill-summary p { margin: 5px 0 0; }
.bill-summary > :last-child { width: 100%; }
.bill-total { margin-left: auto; text-align: right; }
.bill-total strong { display: block; font-size: 25px; color: #94401e; }
.bill-payment { margin: 16px 0; font-variant-numeric: tabular-nums; }
.bill-payment strong { color: #804020; }
.bill-service-items { margin: 10px 0; padding: 10px 12px; border-radius: 8px; background: var(--pn-surface-soft); font-size: 14px; }
.bill-service-items p { margin: 0; }
.bill-service-items ul { margin: 4px 0 0; padding-left: 20px; }
.bill-changes { margin-top: 10px; }
.bill-changes p { margin: 4px 0; font-size: 13px; color: var(--pn-ink-600); }
.bill-footer { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 10px; }
</style>
