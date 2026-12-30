<script setup>
/**
 * 设备管理 Tab：注册 / 绑定位置 / 模拟上报场景 / 告警规则。
 * 写操作携带幂等键；规则加载带请求序号 + AbortController 竞态防护。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { staffApi, idempotencyKey } from '@/utils/staffApi'
import {
  SCENARIOS,
  isBlank,
  formatThreshold,
  unitText,
  metricLabel
} from './deviceUtils'

const props = defineProps({
  devices: { type: Array, default: () => [] },
  rooms: { type: Array, default: () => [] },
  slots: { type: Array, default: () => [] },
  mode: { type: String, default: '' }
})

const emit = defineEmits(['refresh-devices'])

// ---- 告警规则 ----
const rules = ref([])
const rulesLoaded = ref(false)
const rulesLoading = ref(false)
const rulesLoadError = ref('')
let rulesSeq = 0
let rulesController = null

// ---- 模拟场景 ----
const scenarioDeviceId = ref('')
const scenarioBusy = ref('')
const scenarioError = ref('')
const scenarioMessage = ref('')

// ---- 注册设备 ----
const registerForm = ref({ externalId: '', name: '', source: 'SIMULATED' })
const registerBusy = ref(false)
const registerError = ref('')
const registerMessage = ref('')

// ---- 绑定位置 ----
const bindDeviceId = ref('')
const bindTargetType = ref('SLOT')
const bindTargetId = ref('')
const bindValidFrom = ref(localDateTimeInput())
const bindValidTo = ref('')
const bindNote = ref('')
const bindBusy = ref(false)
const bindError = ref('')
const bindMessage = ref('')

// ---- 新增规则 ----
const ruleForm = ref(emptyRuleForm())
const ruleBusy = ref(false)
const ruleError = ref('')
const ruleMessage = ref('')

const simulatedDevices = computed(() => props.devices.filter(device => device && device.source === 'SIMULATED'))
const currentScenario = computed(() => simulatedDevices.value.find(device => device.id === scenarioDeviceId.value)?.scenario)

const bindingTargetLabel = computed(() => (bindTargetType.value === 'ROOM' ? '房间' : '房位'))
const bindingTargets = computed(() => {
  if (bindTargetType.value === 'ROOM') {
    return props.rooms.map(room => {
      const name = room.name || room.code || '未命名房间'
      const code = room.code && room.code !== name ? room.code : ''
      return { id: room.id, label: name + (code ? ' · ' + code : '') + (room.active === false ? '（已停用）' : '') }
    })
  }
  return props.slots.map(slot => ({
    id: slot.id,
    label: [slot.code || slot.id, slot.roomName, slot.roomTypeName].filter(Boolean).join(' · ') + (slot.enabled === false ? '（已停用）' : '')
  }))
})

watch(simulatedDevices, list => {
  if (!list.some(device => device.id === scenarioDeviceId.value)) {
    scenarioDeviceId.value = list.length ? list[0].id : ''
  }
}, { immediate: true })

watch(props.devices, list => {
  if (!list.some(device => device.id === bindDeviceId.value)) {
    bindDeviceId.value = list.length ? list[0].id : ''
  }
}, { immediate: true })

watch(bindTargetType, () => { bindTargetId.value = '' })

function pad2(value) { return String(value).padStart(2, '0') }

function localDateTimeInput(value = new Date()) {
  const date = value instanceof Date ? value : new Date()
  return date.getFullYear() + '-' + pad2(date.getMonth() + 1) + '-' + pad2(date.getDate()) + 'T' + pad2(date.getHours()) + ':' + pad2(date.getMinutes())
}

function emptyRuleForm() {
  return { code: '', name: '', metric: 'temperature', threshold: '', consecutiveCount: '2', cooldownSeconds: '5' }
}

async function loadRules() {
  const currentSeq = ++rulesSeq
  rulesController?.abort()
  rulesController = new AbortController()
  rulesLoading.value = true
  try {
    const data = await staffApi.get('/staff/alert-rules', { signal: rulesController.signal })
    if (currentSeq !== rulesSeq) return
    rules.value = Array.isArray(data) ? data : (data && Array.isArray(data.items) ? data.items : [])
    rulesLoaded.value = true
    rulesLoadError.value = ''
  } catch (error) {
    if (error.name === 'CanceledError') return
    if (currentSeq !== rulesSeq) return
    rulesLoadError.value = error.message || '告警规则加载失败，请稍后重试'
  } finally {
    if (currentSeq === rulesSeq) rulesLoading.value = false
  }
}

async function runScenario(scenario) {
  if (scenarioBusy.value || props.mode !== 'demo') return
  scenarioError.value = ''
  scenarioMessage.value = ''
  const device = simulatedDevices.value.find(item => item.id === scenarioDeviceId.value)
  if (!device) {
    scenarioError.value = '请选择一台模拟设备后再切换场景'
    return
  }
  scenarioBusy.value = scenario
  try {
    const body = { scenario }
    if (device.id) body.deviceId = device.id
    const result = await staffApi.post('/staff/demo/scenarios', body, { idempotencyKey: idempotencyKey() })
    const applied = result && result.scenario ? result.scenario : scenario
    const label = { normal: '正常', highTemperature: '高温', recover: '恢复', stopReporting: '停止上报' }[applied] || applied
    scenarioMessage.value = '场景已切换为“' + label + '”（设备：' + device.name + '）。设备将按周期上报读数；告警需连续达到规则次数并等待告警任务生成，页面每 5 秒自动刷新。'
    emit('refresh-devices')
  } catch (error) {
    if (error.name === 'CanceledError') return
    scenarioError.value = error.message || '场景切换失败，请稍后重试'
  } finally {
    scenarioBusy.value = ''
  }
}

async function submitRegistration() {
  if (registerBusy.value) return
  registerError.value = ''
  registerMessage.value = ''
  const externalId = registerForm.value.externalId.trim()
  const name = registerForm.value.name.trim()
  const source = registerForm.value.source
  if (!externalId) { registerError.value = '请填写设备外部编号'; return }
  if (!name) { registerError.value = '请填写设备名称'; return }
  if (source !== 'SIMULATED' && source !== 'HUAWEI_IOT') { registerError.value = '请选择设备来源'; return }
  registerBusy.value = true
  try {
    await staffApi.post('/staff/devices', { externalId, name, source }, { idempotencyKey: idempotencyKey() })
    registerMessage.value = '设备注册成功：' + name + '（' + externalId + '）。'
    registerForm.value = { externalId: '', name: '', source: 'SIMULATED' }
    emit('refresh-devices')
  } catch (error) {
    if (error.name === 'CanceledError') return
    registerError.value = error.message || '设备注册失败，请稍后重试'
  } finally {
    registerBusy.value = false
  }
}

async function submitBinding() {
  if (bindBusy.value) return
  bindError.value = ''
  bindMessage.value = ''
  const device = props.devices.find(item => item.id === bindDeviceId.value)
  if (!device) { bindError.value = '请选择要绑定的设备'; return }
  if (bindTargetType.value !== 'SLOT' && bindTargetType.value !== 'ROOM') { bindError.value = '请选择目标类型'; return }
  if (!bindTargetId.value) { bindError.value = '请选择要绑定的' + bindingTargetLabel.value; return }
  if (!bindValidFrom.value) { bindError.value = '请选择生效时间'; return }
  const from = new Date(bindValidFrom.value)
  if (Number.isNaN(from.getTime())) { bindError.value = '生效时间格式无效，请重新选择'; return }
  let validToIso = null
  if (bindValidTo.value) {
    const to = new Date(bindValidTo.value)
    if (Number.isNaN(to.getTime())) { bindError.value = '失效时间格式无效，请重新选择'; return }
    if (to.getTime() <= from.getTime()) { bindError.value = '失效时间必须晚于生效时间'; return }
    validToIso = to.toISOString()
  }
  const targetLabel = bindingTargets.value.find(target => target.id === bindTargetId.value)?.label || bindingTargetLabel.value
  bindBusy.value = true
  try {
    await staffApi.post('/staff/devices/' + encodeURIComponent(device.id) + '/bindings', {
      targetType: bindTargetType.value,
      targetId: bindTargetId.value,
      validFrom: from.toISOString(),
      validTo: validToIso,
      note: bindNote.value.trim() || null
    }, { idempotencyKey: idempotencyKey() })
    bindMessage.value = '绑定成功：' + device.name + ' → ' + targetLabel + '。'
    bindTargetId.value = ''
    bindValidTo.value = ''
    bindNote.value = ''
    bindValidFrom.value = localDateTimeInput()
    emit('refresh-devices')
  } catch (error) {
    if (error.name === 'CanceledError') return
    bindError.value = error.message || '设备绑定失败，请稍后重试'
  } finally {
    bindBusy.value = false
  }
}

async function submitRule() {
  if (ruleBusy.value) return
  ruleError.value = ''
  ruleMessage.value = ''
  const form = ruleForm.value
  const code = form.code.trim()
  const name = form.name.trim()
  if (!code) { ruleError.value = '请填写规则编码'; return }
  if (!name) { ruleError.value = '请填写规则名称'; return }
  if (form.metric !== 'temperature' && form.metric !== 'humidity') { ruleError.value = '请选择告警指标'; return }
  if (isBlank(form.threshold) || !Number.isFinite(Number(form.threshold))) { ruleError.value = '请输入有效的阈值数字，例如 28 或 28.5'; return }
  const consecutiveCount = Number(form.consecutiveCount)
  if (isBlank(form.consecutiveCount) || !Number.isInteger(consecutiveCount) || consecutiveCount < 1) { ruleError.value = '连续次数必须为不小于 1 的整数'; return }
  const cooldownSeconds = Number(form.cooldownSeconds)
  if (isBlank(form.cooldownSeconds) || !Number.isInteger(cooldownSeconds) || cooldownSeconds < 0) { ruleError.value = '冷却秒数必须为不小于 0 的整数'; return }
  ruleBusy.value = true
  try {
    await staffApi.post('/staff/alert-rules', {
      code,
      name,
      metric: form.metric,
      threshold: Number(form.threshold),
      consecutiveCount,
      cooldownSeconds
    }, { idempotencyKey: idempotencyKey() })
    ruleMessage.value = '已新增规则：' + name + '（' + code + '）。'
    ruleForm.value = emptyRuleForm()
    await loadRules()
  } catch (error) {
    if (error.name === 'CanceledError') return
    ruleError.value = error.message || '告警规则保存失败，请稍后重试'
  } finally {
    ruleBusy.value = false
  }
}

onMounted(loadRules)

onBeforeUnmount(() => {
  rulesController?.abort()
  rulesController = null
})

defineExpose({ reload: loadRules })
</script>

<template>
  <div class="management-stack pn-stack">
    <!-- 模拟上报场景（仅演示环境） -->
    <section v-if="mode === 'demo'" class="pn-card" aria-labelledby="mgmt-scenario-title">
      <h4 id="mgmt-scenario-title" class="pn-card-title">模拟上报场景</h4>
      <p class="pn-muted">仅演示环境可用。切换后模拟设备会按周期上报读数；告警需连续达到规则次数并由告警任务生成，请稍候或等待自动刷新（每 5 秒）。</p>
      <p v-if="!simulatedDevices.length" class="pn-empty" role="status"><span>暂无模拟设备，请先注册来源为“模拟设备”的设备。</span></p>
      <div v-else class="scenario-controls">
        <div class="pn-field">
          <label for="mgmt-scenario-device">模拟设备</label>
          <el-select id="mgmt-scenario-device" :disabled="!!scenarioBusy" v-model="scenarioDeviceId" name="scenarioDevice">
            <el-option v-for="device in simulatedDevices" :key="device.id" :value="device.id" :label="device.name + ' · ' + device.externalId" />
          </el-select>
        </div>
        <div class="scenario-buttons" role="group" aria-label="模拟上报场景">
          <button
            v-for="item in SCENARIOS"
            :key="item.value"
            type="button"
            :data-scenario="item.value"
            :aria-pressed="currentScenario === item.value"
            :disabled="!!scenarioBusy || !scenarioDeviceId"
            :aria-busy="scenarioBusy === item.value"
            @click="runScenario(item.value)"
          >{{ item.label }}</button>
        </div>
      </div>
      <p v-if="scenarioError" class="pn-alert error" role="alert" data-tone="danger">{{ scenarioError }}</p>
      <p v-if="scenarioMessage" class="pn-alert success" role="status" data-tone="success">{{ scenarioMessage }}</p>
    </section>

    <div class="pn-grid-2 management-pair">
      <!-- 注册设备 -->
      <section class="pn-card" aria-labelledby="mgmt-register-title">
        <h4 id="mgmt-register-title" class="pn-card-title">注册设备</h4>
        <form class="iot-form" @submit.prevent="submitRegistration">
          <div class="pn-form-grid">
            <div class="pn-field">
              <label for="mgmt-register-external-id">外部编号</label>
              <el-input id="mgmt-register-external-id" v-model="registerForm.externalId" name="externalId" type="text" maxlength="64" placeholder="例如 p7-dev" autocomplete="off" />
            </div>
            <div class="pn-field">
              <label for="mgmt-register-name">设备名称</label>
              <el-input id="mgmt-register-name" v-model="registerForm.name" name="name" type="text" maxlength="100" placeholder="例如 测试设备" autocomplete="off" />
            </div>
            <div class="pn-field">
              <label for="mgmt-register-source">设备来源</label>
              <el-select id="mgmt-register-source" v-model="registerForm.source" name="source">
                <el-option value="SIMULATED" label="模拟设备" />
                <el-option value="HUAWEI_IOT" label="华为云真实设备" />
              </el-select>
            </div>
          </div>
          <div class="form-actions"><button type="submit" :disabled="registerBusy" :aria-busy="registerBusy">注册设备</button></div>
        </form>
        <p v-if="registerError" class="pn-alert error" role="alert" data-tone="danger">{{ registerError }}</p>
        <p v-if="registerMessage" class="pn-alert success" role="status" data-tone="success">{{ registerMessage }}</p>
      </section>

      <!-- 绑定位置 -->
      <section class="pn-card" aria-labelledby="mgmt-bind-title">
        <h4 id="mgmt-bind-title" class="pn-card-title">绑定位置</h4>
        <form class="iot-form" @submit.prevent="submitBinding">
          <div class="pn-form-grid">
            <div class="pn-field">
              <label for="mgmt-bind-device">绑定设备</label>
              <el-select id="mgmt-bind-device" v-model="bindDeviceId" name="deviceId">
                <el-option value="" label="请选择设备" />
                <el-option v-for="device in devices" :key="device.id" :value="device.id" :label="device.name + ' · ' + device.externalId" />
              </el-select>
            </div>
            <div class="pn-field">
              <label for="mgmt-bind-target-type">目标类型</label>
              <el-select id="mgmt-bind-target-type" v-model="bindTargetType" name="targetType">
                <el-option value="SLOT" label="房位" />
                <el-option value="ROOM" label="房间" />
              </el-select>
            </div>
            <div class="pn-field">
              <label for="mgmt-bind-target">绑定目标</label>
              <el-select id="mgmt-bind-target" v-model="bindTargetId" name="targetId">
                <el-option value="" :label="'请选择' + bindingTargetLabel" />
                <el-option v-for="target in bindingTargets" :key="target.id" :value="target.id" :label="target.label" />
              </el-select>
            </div>
            <div class="pn-field">
              <label for="mgmt-bind-valid-from">生效时间</label>
              <el-input id="mgmt-bind-valid-from" v-model="bindValidFrom" name="validFrom" type="datetime-local" />
            </div>
            <div class="pn-field">
              <label for="mgmt-bind-valid-to">失效时间（可选）</label>
              <el-input id="mgmt-bind-valid-to" v-model="bindValidTo" name="validTo" type="datetime-local" />
            </div>
            <div class="pn-field">
              <label for="mgmt-bind-note">备注（可选）</label>
              <el-input id="mgmt-bind-note" v-model="bindNote" name="note" type="text" maxlength="200" placeholder="可留空" autocomplete="off" />
            </div>
            <p class="pn-muted iot-span-2">生效时间必填，默认当前时间；失效时间留空表示长期有效。提交时转换为 ISO 时间，失效时间必须晚于生效时间。</p>
          </div>
          <div class="form-actions"><button type="submit" :disabled="bindBusy" :aria-busy="bindBusy">绑定位置</button></div>
        </form>
        <p v-if="bindError" class="pn-alert error" role="alert" data-tone="danger">{{ bindError }}</p>
        <p v-if="bindMessage" class="pn-alert success" role="status" data-tone="success">{{ bindMessage }}</p>
      </section>
    </div>

    <!-- 告警规则 -->
    <section class="pn-card" aria-labelledby="mgmt-rules-title">
      <div class="pn-card-head">
        <h4 id="mgmt-rules-title" class="pn-card-title">告警规则</h4>
        <span v-if="rulesLoaded" class="pn-muted">共 {{ rules.length }} 条规则</span>
      </div>
      <p v-if="rulesLoadError" class="pn-alert error" role="alert" data-tone="danger">
        <span>{{ rulesLoadError }}</span>
        <button type="button" class="secondary" :disabled="rulesLoading" @click="loadRules">重试</button>
      </p>
      <p v-if="rulesLoading && !rulesLoaded" class="pn-empty" role="status"><span>正在加载告警规则…</span></p>
      <p v-else-if="rulesLoaded && !rules.length && !rulesLoadError" class="pn-empty" role="status"><span>暂无告警规则。</span></p>
      <ul v-if="rules.length" class="rule-list">
        <li v-for="rule in rules" :key="rule.id" class="rule-item" :data-rule-id="rule.id">
          <div class="card-head">
            <strong class="rule-name">{{ rule.name }}</strong>
            <span class="pn-tag" :data-tone="rule.enabled === false ? 'warning' : 'success'">{{ rule.enabled === false ? '已停用' : '已启用' }}</span>
          </div>
          <p class="meta">编码 {{ rule.code }} · 指标 {{ metricLabel(rule.metric) }} · 阈值 {{ formatThreshold(rule.threshold) }} {{ unitText(null, rule.metric) }}</p>
          <p class="meta">连续 {{ rule.consecutiveCount }} 次超阈值触发 · 冷却 {{ rule.cooldownSeconds }} 秒</p>
        </li>
      </ul>
      <form class="iot-form rule-form" @submit.prevent="submitRule">
        <h5>新增告警规则</h5>
        <div class="pn-form-grid">
          <div class="pn-field">
            <label for="mgmt-rule-code">规则编码</label>
            <el-input id="mgmt-rule-code" v-model="ruleForm.code" name="code" type="text" maxlength="64" placeholder="例如 temperature-high" autocomplete="off" />
          </div>
          <div class="pn-field">
            <label for="mgmt-rule-name">规则名称</label>
            <el-input id="mgmt-rule-name" v-model="ruleForm.name" name="name" type="text" maxlength="100" placeholder="例如 温度持续偏高" autocomplete="off" />
          </div>
          <div class="pn-field">
            <label for="mgmt-rule-metric">告警指标</label>
            <el-select id="mgmt-rule-metric" v-model="ruleForm.metric" name="metric">
              <el-option value="temperature" label="温度" />
              <el-option value="humidity" label="湿度" />
            </el-select>
          </div>
          <div class="pn-field">
            <label for="mgmt-rule-threshold">阈值</label>
            <el-input id="mgmt-rule-threshold" v-model="ruleForm.threshold" name="threshold" type="number" step="0.1" inputmode="decimal" placeholder="例如 28.0" />
          </div>
          <div class="pn-field">
            <label for="mgmt-rule-count">连续次数</label>
            <el-input id="mgmt-rule-count" v-model="ruleForm.consecutiveCount" name="consecutiveCount" type="number" min="1" step="1" inputmode="numeric" />
          </div>
          <div class="pn-field">
            <label for="mgmt-rule-cooldown">冷却秒数</label>
            <el-input id="mgmt-rule-cooldown" v-model="ruleForm.cooldownSeconds" name="cooldownSeconds" type="number" min="0" step="1" inputmode="numeric" />
          </div>
          <p class="pn-muted iot-span-2">温度阈值单位为 °C，湿度阈值单位为 %；连续次数为触发前需连续超阈值的上报次数，冷却秒数为告警触发后的静默时长。</p>
        </div>
        <div class="form-actions"><button type="submit" :disabled="ruleBusy" :aria-busy="ruleBusy">新增规则</button></div>
      </form>
      <p v-if="ruleError" class="pn-alert error" role="alert" data-tone="danger">{{ ruleError }}</p>
      <p v-if="ruleMessage" class="pn-alert success" role="status" data-tone="success">{{ ruleMessage }}</p>
    </section>
  </div>
</template>

<style scoped lang="scss">
.management-pair { margin-bottom: 0; }
.rule-list { list-style: none; padding: 0; margin: 0 0 16px; }
.rule-item {
  min-width: 0;
  padding: 14px 16px;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface);
  .card-head { display: flex; align-items: center; gap: 8px; strong { margin-right: auto; font-size: 16px; } }
  .meta { margin-top: 6px; color: var(--pn-ink-600); font-size: 14px; line-height: 1.65; }
}
.rule-form { padding-top: 18px; border-top: 1px solid var(--pn-line-soft); }
.rule-form h5 { margin: 0 0 4px; font-size: 17px; }
.scenario-controls {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(390px, 3fr);
  gap: 12px 16px;
  align-items: end;
}
.scenario-buttons {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
}
.form-actions { margin-top: 16px; }
.form-actions button, .scenario-buttons button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 44px;
  padding: 8px 16px;
  border: 1px solid var(--pn-brand-600);
  border-radius: var(--pn-radius-control);
  background: var(--pn-brand-600);
  color: var(--pn-ink-invert);
  font: inherit;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
  &:enabled:hover { background: var(--pn-brand-700); }
  &:disabled {
    background: var(--pn-surface-muted);
    border-color: var(--pn-line-soft);
    color: var(--pn-ink-500);
    cursor: not-allowed;
  }
}
.iot-span-2 { grid-column: 1 / -1; }
.pn-alert.error {
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  font-size: 15px;
  color: var(--pn-danger-deep);
  border-left: 4px solid var(--pn-danger-fill);
}
.pn-alert.success { color: var(--pn-success-deep); }
@media (max-width: 760px) {
  .scenario-controls, .scenario-buttons { grid-template-columns: minmax(0, 1fr); }
}
</style>
