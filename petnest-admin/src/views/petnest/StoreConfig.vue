<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { staffApi, idempotencyKey } from '@/utils/staffApi'
import PnConfirmDialog from '@/components/petnest/PnConfirmDialog.vue'
import { money } from './bookings/common'

// 保留与其它 section 一致的 token 入参；登录态由 staffApi 自动携带。
defineProps({ token: { type: String, default: '' } })

const route = useRoute()
const router = useRouter()
const tabs = [
  { id: 'base', label: '基础价' },
  { id: 'rules', label: '日期规则' },
  { id: 'fees', label: '服务费' }
]
const tab = computed(() => tabs.some(item => item.id === route.query.tab) ? route.query.tab : 'base')

function selectTab(id) {
  if (route.query.tab === id) return
  return router.push({ path: route.path, query: { ...route.query, tab: id }, hash: route.hash })
}

const pricing = ref({ roomTypes: [], rules: [], serviceFees: [] })
const pricingError = ref('')
const pricingMessage = ref('')
const priceEdits = reactive({})

// ---------- 日期规则 ----------
const emptyRuleForm = () => ({ roomTypeId: '', startDate: '', endDate: '', priceYuan: '', priority: 0, note: '' })
const ruleForm = ref(emptyRuleForm())
const editingRuleId = ref('')
const ruleBusy = ref(false)

const ruleRange = computed({
  get: () => (ruleForm.value.startDate && ruleForm.value.endDate ? [ruleForm.value.startDate, ruleForm.value.endDate] : []),
  set: val => {
    ruleForm.value.startDate = val?.[0] || ''
    ruleForm.value.endDate = val?.[1] || ''
  }
})

// ---------- 服务费 ----------
const emptyServiceFeeForm = () => ({ code: '', name: '', priceYuan: '', active: true, note: '' })
const serviceFeeForm = ref(emptyServiceFeeForm())
const editingServiceFeeId = ref('')
const serviceFeeBusy = ref(false)

// ---------- 删除确认 ----------
const ruleDialog = ref(false)
const ruleToDelete = ref(null)
const feeDialog = ref(false)
const feeToDelete = ref(null)
const deleting = ref(false)

async function loadPricing() {
  pricingError.value = ''
  try {
    const data = await staffApi.get('/staff/inventory/pricing')
    pricing.value = {
      roomTypes: Array.isArray(data?.roomTypes) ? data.roomTypes : [],
      rules: Array.isArray(data?.rules) ? data.rules : [],
      serviceFees: Array.isArray(data?.serviceFees) ? data.serviceFees : []
    }
    for (const type of pricing.value.roomTypes) {
      if (!(type.id in priceEdits)) {
        priceEdits[type.id] = type.basePriceCents == null ? '' : (Number(type.basePriceCents) / 100).toFixed(2)
      }
    }
  } catch (e) {
    if (e.name === 'CanceledError') return
    pricingError.value = e.status === 403 ? '当前账号无房型价格配置权限' : e.message
  }
}

function yuanToCents(text) {
  const value = Number(text)
  if (!Number.isFinite(value) || value <= 0) return null
  return Math.round(value * 100)
}

async function saveBasePrice(type) {
  pricingError.value = ''
  pricingMessage.value = ''
  const cents = yuanToCents(priceEdits[type.id])
  if (cents == null) { pricingError.value = '基础价必须为大于 0 的数字'; return }
  try {
    await staffApi.put('/staff/inventory/pricing/room-types/' + type.id, { basePriceCents: cents })
    pricingMessage.value = '已保存基础价：' + type.name
    await loadPricing()
  } catch (e) {
    if (e.name === 'CanceledError') return
    pricingError.value = e.message
  }
}

function resetRuleForm() {
  editingRuleId.value = ''
  ruleForm.value = emptyRuleForm()
}

function editRule(rule) {
  editingRuleId.value = rule.id
  ruleForm.value = {
    roomTypeId: String(rule.roomTypeId),
    startDate: rule.startDate,
    endDate: rule.endDate,
    priceYuan: (Number(rule.priceCents) / 100).toFixed(2),
    priority: rule.priority ?? 0,
    note: rule.note || ''
  }
  pricingError.value = ''
  pricingMessage.value = ''
}

async function saveRule() {
  if (ruleBusy.value) return
  pricingError.value = ''
  pricingMessage.value = ''
  const form = ruleForm.value
  const cents = yuanToCents(form.priceYuan)
  if (!form.roomTypeId || !form.startDate || !form.endDate || cents == null) {
    pricingError.value = '请填写房型、起止日期和有效价格'
    return
  }
  if (form.endDate < form.startDate) { pricingError.value = '结束日期不能早于开始日期'; return }
  ruleBusy.value = true
  try {
    const body = {
      roomTypeId: Number(form.roomTypeId),
      startDate: form.startDate,
      endDate: form.endDate,
      priceCents: cents,
      priority: Number(form.priority) || 0,
      note: form.note
    }
    if (editingRuleId.value) {
      await staffApi.put('/staff/inventory/pricing/rules/' + editingRuleId.value, body)
      pricingMessage.value = '已保存日期价格规则修改'
    } else {
      await staffApi.post('/staff/inventory/pricing/rules', body, { idempotencyKey: idempotencyKey() })
      pricingMessage.value = '已新增日期价格规则'
    }
    resetRuleForm()
    await loadPricing()
  } catch (e) {
    if (e.name === 'CanceledError') return
    pricingError.value = e.message
  } finally {
    ruleBusy.value = false
  }
}

function askDeleteRule(rule) {
  ruleToDelete.value = rule
  ruleDialog.value = true
}

async function confirmDeleteRule() {
  const rule = ruleToDelete.value
  if (!rule || deleting.value) return
  deleting.value = true
  pricingError.value = ''
  pricingMessage.value = ''
  try {
    await staffApi.delete('/staff/inventory/pricing/rules/' + rule.id)
    pricingMessage.value = '已删除日期价格规则'
    if (editingRuleId.value === rule.id) resetRuleForm()
    ruleDialog.value = false
    await loadPricing()
  } catch (e) {
    if (e.name === 'CanceledError') return
    pricingError.value = e.message
  } finally {
    deleting.value = false
  }
}

function resetServiceFeeForm() {
  editingServiceFeeId.value = ''
  serviceFeeForm.value = emptyServiceFeeForm()
}

function editServiceFee(item) {
  editingServiceFeeId.value = item.id
  serviceFeeForm.value = {
    code: item.code,
    name: item.name,
    priceYuan: (Number(item.priceCents) / 100).toFixed(2),
    active: item.active !== false,
    note: item.note || ''
  }
  pricingError.value = ''
  pricingMessage.value = ''
}

async function saveServiceFee() {
  if (serviceFeeBusy.value) return
  pricingError.value = ''
  pricingMessage.value = ''
  const form = serviceFeeForm.value
  const code = String(form.code || '').trim()
  const name = String(form.name || '').trim()
  const cents = yuanToCents(form.priceYuan)
  if (!code || !name || cents == null) {
    pricingError.value = '请填写服务费项目编码、名称和大于 0 的金额'
    return
  }
  serviceFeeBusy.value = true
  try {
    const body = {
      code,
      name,
      priceCents: cents,
      active: !!form.active,
      note: String(form.note || '').trim() || null
    }
    if (editingServiceFeeId.value) {
      await staffApi.put('/staff/inventory/pricing/service-fees/' + editingServiceFeeId.value, body)
      pricingMessage.value = '已保存服务费项目修改'
    } else {
      await staffApi.post('/staff/inventory/pricing/service-fees', body, { idempotencyKey: idempotencyKey() })
      pricingMessage.value = '已新增服务费项目'
    }
    resetServiceFeeForm()
    await loadPricing()
  } catch (e) {
    if (e.name === 'CanceledError') return
    pricingError.value = e.message
  } finally {
    serviceFeeBusy.value = false
  }
}

function askDeleteServiceFee(item) {
  feeToDelete.value = item
  feeDialog.value = true
}

async function confirmDeleteServiceFee() {
  const item = feeToDelete.value
  if (!item || deleting.value) return
  deleting.value = true
  pricingError.value = ''
  pricingMessage.value = ''
  try {
    await staffApi.delete('/staff/inventory/pricing/service-fees/' + item.id)
    pricingMessage.value = '已删除服务费项目'
    if (editingServiceFeeId.value === item.id) resetServiceFeeForm()
    feeDialog.value = false
    await loadPricing()
  } catch (e) {
    if (e.name === 'CanceledError') return
    pricingError.value = e.message
  } finally {
    deleting.value = false
  }
}

onMounted(loadPricing)
</script>

<template>
  <section class="store-config">
    <header class="pn-page-head">
      <div>
        <h3 class="pn-page-title">门店配置</h3>
        <p class="pn-page-desc">维护每晚房价、特殊日期价格和服务费。变更不影响历史订单。</p>
      </div>
    </header>

    <div class="pn-tabs config-tabs" role="tablist" aria-label="价格配置">
      <button v-for="item in tabs" :key="item.id" type="button" class="pn-tab" :class="{ 'is-active': tab === item.id }"
        role="tab" :aria-selected="tab === item.id" @click="selectTab(item.id)">{{ item.label }}</button>
    </div>

    <p v-if="pricingError" role="alert" class="pn-alert" data-tone="danger">{{ pricingError }}</p>
    <p v-if="pricingMessage" role="status" class="pn-alert">{{ pricingMessage }}</p>

    <!-- 基础价 -->
    <div v-if="tab === 'base'" class="pn-card">
      <div class="pn-card-head">
        <div class="heading-group">
          <h3 class="pn-card-title">房型基础价</h3>
          <span class="pn-muted">按夜计费；日期规则按优先级高者生效</span>
        </div>
        <el-button link @click="loadPricing">刷新价格</el-button>
      </div>
      <el-table :data="pricing.roomTypes" stripe>
        <el-table-column label="房型" min-width="160">
          <template #default="{ row }"><strong>{{ row.name }}</strong></template>
        </el-table-column>
        <el-table-column label="编码" min-width="120">
          <template #default="{ row }">{{ row.code }}</template>
        </el-table-column>
        <el-table-column label="基础价（元/晚）" min-width="200">
          <template #default="{ row }">
            <el-input v-model="priceEdits[row.id]" type="number" min="0.01" step="0.01" class="price-input" />
          </template>
        </el-table-column>
        <el-table-column label="操作" min-width="140">
          <template #default="{ row }">
            <el-button size="small" type="primary" @click="saveBasePrice(row)">保存基础价</el-button>
          </template>
        </el-table-column>
        <template #empty><div class="pn-empty">暂无房型</div></template>
      </el-table>
    </div>

    <!-- 日期规则 -->
    <div v-else-if="tab === 'rules'" class="pn-card">
      <div class="pn-card-head">
        <h3 class="pn-card-title">日期覆盖规则</h3>
      </div>
      <form class="rule-form" @submit.prevent="saveRule">
        <label class="pn-field">房型
          <el-select v-model="ruleForm.roomTypeId" placeholder="请选择">
            <el-option v-for="type in pricing.roomTypes" :key="type.id" :value="String(type.id)" :label="`${type.name} · ${type.code}`" />
          </el-select>
        </label>
        <label class="pn-field date-field">日期范围
          <el-date-picker v-model="ruleRange" type="daterange" range-separator="至" start-placeholder="开始日期" end-placeholder="结束日期" value-format="YYYY-MM-DD" />
        </label>
        <label class="pn-field">覆盖价（元/晚）
          <el-input v-model="ruleForm.priceYuan" type="number" min="0.01" step="0.01" />
        </label>
        <label class="pn-field">优先级
          <el-input-number v-model="ruleForm.priority" :min="0" :max="999" />
        </label>
        <label class="pn-field">说明
          <el-input v-model="ruleForm.note" maxlength="200" />
        </label>
        <div class="rule-actions">
          <el-button type="primary" native-type="submit" :loading="ruleBusy">{{ editingRuleId ? '保存规则修改' : '新增日期规则' }}</el-button>
          <el-button v-if="editingRuleId" @click="resetRuleForm">取消编辑</el-button>
        </div>
      </form>

      <el-table :data="pricing.rules" stripe>
        <el-table-column label="房型" min-width="145">
          <template #default="{ row }">{{ row.roomTypeName }}（{{ row.roomTypeCode }}）</template>
        </el-table-column>
        <el-table-column label="日期范围" min-width="190">
          <template #default="{ row }">{{ row.startDate }} 至 {{ row.endDate }}</template>
        </el-table-column>
        <el-table-column label="价格" min-width="90">
          <template #default="{ row }">{{ money(row.priceCents) }}</template>
        </el-table-column>
        <el-table-column label="优先级" min-width="75">
          <template #default="{ row }">{{ row.priority }}</template>
        </el-table-column>
        <el-table-column label="说明" min-width="135">
          <template #default="{ row }">{{ row.note || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" min-width="120">
          <template #default="{ row }">
            <el-button size="small" link @click="editRule(row)">编辑</el-button>
            <el-button size="small" link @click="askDeleteRule(row)">删除</el-button>
          </template>
        </el-table-column>
        <template #empty><div class="pn-empty">暂无日期覆盖规则</div></template>
      </el-table>
    </div>

    <!-- 服务费 -->
    <div v-else class="pn-card">
      <div class="pn-card-head">
        <div class="heading-group">
          <h3 class="pn-card-title">服务费项目配置</h3>
          <span class="pn-muted">启用的服务费项目在新建预订时一次性计入账单并保存快照</span>
        </div>
      </div>

      <el-table :data="pricing.serviceFees" stripe>
        <el-table-column label="编码" min-width="130">
          <template #default="{ row }">{{ row.code }}</template>
        </el-table-column>
        <el-table-column label="名称" min-width="150">
          <template #default="{ row }"><strong>{{ row.name }}</strong></template>
        </el-table-column>
        <el-table-column label="金额（元/单）" min-width="130">
          <template #default="{ row }">{{ money(row.priceCents) }}</template>
        </el-table-column>
        <el-table-column label="状态" min-width="100">
          <template #default="{ row }">
            <span class="pn-tag" :data-tone="row.active ? 'success' : 'info'">{{ row.active ? '启用' : '停用' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="备注" min-width="160">
          <template #default="{ row }">{{ row.note || '—' }}</template>
        </el-table-column>
        <el-table-column label="操作" min-width="140">
          <template #default="{ row }">
            <el-button size="small" link @click="editServiceFee(row)">编辑</el-button>
            <el-button size="small" link @click="askDeleteServiceFee(row)">删除</el-button>
          </template>
        </el-table-column>
        <template #empty><div class="pn-empty">暂无服务费项目，可在下方新增</div></template>
      </el-table>

      <form class="rule-form service-fee-form" @submit.prevent="saveServiceFee">
        <label class="pn-field">编码
          <el-input v-model="serviceFeeForm.code" maxlength="32" placeholder="例如 FEE-BASIC" />
        </label>
        <label class="pn-field">名称
          <el-input v-model="serviceFeeForm.name" maxlength="64" placeholder="例如 基础服务费" />
        </label>
        <label class="pn-field">金额（元/单）
          <el-input v-model="serviceFeeForm.priceYuan" type="number" min="0.01" step="0.01" />
        </label>
        <label class="pn-field">备注
          <el-input v-model="serviceFeeForm.note" maxlength="200" />
        </label>
        <label class="fee-check">
          <el-checkbox v-model="serviceFeeForm.active" /> 启用
        </label>
        <div class="rule-actions">
          <el-button type="primary" native-type="submit" :loading="serviceFeeBusy">{{ editingServiceFeeId ? '保存项目修改' : '新增服务费项目' }}</el-button>
          <el-button v-if="editingServiceFeeId" @click="resetServiceFeeForm">取消编辑</el-button>
        </div>
      </form>
    </div>

    <PnConfirmDialog
      v-model="ruleDialog"
      title="删除日期规则"
      :description="ruleToDelete ? `确定删除 ${ruleToDelete.roomTypeName} ${ruleToDelete.startDate} ~ ${ruleToDelete.endDate}（${money(ruleToDelete.priceCents)}）吗？` : ''"
      confirm-text="删除"
      danger
      :loading="deleting"
      @confirm="confirmDeleteRule"
    />

    <PnConfirmDialog
      v-model="feeDialog"
      title="删除服务费项目"
      :description="feeToDelete ? `确定删除服务费项目 ${feeToDelete.name}（${money(feeToDelete.priceCents)}/单）吗？修改或停用不影响历史订单。` : ''"
      confirm-text="删除"
      danger
      :loading="deleting"
      @confirm="confirmDeleteServiceFee"
    />
  </section>
</template>

<style scoped>
.store-config { display: grid; grid-template-columns: minmax(0, 1fr); gap: 16px; min-width: 0; }
.config-tabs { flex-wrap: wrap; margin-bottom: 16px; }
.pn-card { min-width: 0; padding: 20px clamp(12px, 2vw, 24px) 22px; }
.pn-card > :deep(.el-table) { width: 100%; min-width: 0; }
.heading-group { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 10px; }

.rule-form { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 10px 12px; margin: 14px 0; }
.rule-form .pn-field {
  flex: 1 1 144px;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 4px;
  min-width: 0;
  font-size: 13px;
  color: var(--pn-ink-600);
}
.rule-form .date-field { flex-basis: 280px; }
.rule-form .pn-field > :deep(.el-input),
.rule-form .pn-field > :deep(.el-select),
.rule-form .pn-field > :deep(.el-input-number),
.rule-form .pn-field > :deep(.el-range-editor.el-input__wrapper) { width: 100%; min-width: 0; }
.price-input { width: 140px; max-width: 100%; }
.rule-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.rule-actions > :deep(.el-button + .el-button) { margin-left: 0; }
.fee-check { display: inline-flex; align-items: center; gap: 6px; min-height: 32px; color: var(--pn-ink-600); font-size: 13px; }
.service-fee-form { margin-top: 20px; padding-top: 18px; border-top: 1px solid var(--pn-line-soft); }
</style>
