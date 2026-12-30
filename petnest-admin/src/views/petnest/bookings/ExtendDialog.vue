<script setup>
import { computed } from 'vue'
import { addShanghaiDays } from '@/utils/shanghaiTime'
import { money } from './common'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  order: { type: Object, default: null },
  form: { type: Object, default: () => ({ newDeparture: '', note: '' }) },
  error: { type: String, default: '' },
  quote: { type: Object, default: null },
  quoteError: { type: String, default: '' },
  busy: { type: Boolean, default: false },
  canSubmit: { type: Boolean, default: false }
})

const emit = defineEmits(['update:modelValue', 'update:form', 'submit', 'refresh-quote'])

const minDeparture = computed(() =>
  props.order ? addShanghaiDays(props.order.departure, 1) : ''
)

function disableDate(date) {
  if (!minDeparture.value) return false
  return date < new Date(minDeparture.value + 'T00:00:00')
}

function setForm(patch) {
  emit('update:form', { ...props.form, ...patch })
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    title="办理续住"
    width="520px"
    :close-on-click-modal="!busy"
    :show-close="!busy"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <p v-if="error" role="alert" class="pn-alert" data-tone="danger">{{ error }}</p>

    <template v-if="order">
      <p class="pn-muted">订单 {{ order.orderNo }} · {{ order.petName }} · 房位 {{ order.slotCode }}</p>
      <p class="pn-muted">当前入住 {{ order.arrival }} 至 {{ order.departure }}</p>

      <div class="booking-fields pn-form-grid">
        <label class="pn-field">新的离店日期
          <el-date-picker
            :model-value="form.newDeparture"
            type="date"
            placeholder="选择新的离店日期"
            value-format="YYYY-MM-DD"
            :disabled-date="disableDate"
            class="full-width"
            @update:model-value="setForm({ newDeparture: $event })"
            @change="emit('refresh-quote')"
          />
        </label>
        <label class="pn-field">续住说明
          <el-input
            :model-value="form.note"
            maxlength="300"
            placeholder="例如 主人申请续住"
            @update:model-value="setForm({ note: $event })"
          />
        </label>
      </div>

      <p v-if="quoteError" role="alert" class="pn-alert" data-tone="danger">{{ quoteError }}</p>
      <p v-else-if="quote" class="pn-muted drawer-quote">
        新增 {{ quote.nights }} 晚，预估新增房费 <strong>{{ money(quote.totalCents) }}</strong>
        （续住不重复计收服务费项目；待补差额将计入账单待收）
      </p>
      <p v-else-if="form.newDeparture > order.departure" class="pn-muted drawer-quote">正在计算新增房费…</p>
      <p v-else class="pn-muted drawer-quote">请选择晚于当前离店日期 {{ order.departure }} 的新离店日期。</p>
    </template>

    <template #footer>
      <div class="bill-footer">
        <el-button :disabled="busy" @click="emit('update:modelValue', false)">取消</el-button>
        <el-button type="primary" :loading="busy" :disabled="!canSubmit || busy" @click="emit('submit')">确认续住</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.booking-fields { margin: 16px 0; gap: 14px 16px; }
.full-width { width: 100%; }
.drawer-quote { margin: 10px 0 0; }
.bill-footer { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 10px; }
</style>
