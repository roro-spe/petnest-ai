<script setup>
/**
 * CarePlanTemplatePanel —— 每日计划模板编辑区块
 *
 * 模板名称与项目条目为本面板本地草稿；点「保存新模板」时回传容器，
 * 由容器走 /staff/care-plans 请求（幂等键、校验规则不变）。
 */
import { ref } from 'vue'

defineProps({
  busy: { type: Boolean, default: false }
})

const emit = defineEmits(['save-plan'])

const planName = ref('')
const planItems = ref([
  { code: 'WATER', label: '加水', time: '08:00', instruction: '核对饮水', intervalDays: 1 },
  { code: 'WALK', label: '活动', time: '17:00', instruction: '按注意事项活动', intervalDays: 1 }
])

function removeItem(index) {
  planItems.value.splice(index, 1)
}

function addItem() {
  planItems.value.push({ code: '', label: '', time: '08:00', instruction: '', intervalDays: 1 })
}

function savePlan() {
  emit('save-plan', { name: planName.value, items: planItems.value.map(item => ({ ...item })) })
}
</script>

<template>
  <el-collapse class="care-plan">
    <el-collapse-item title="每日计划模板（另存为新版本）" name="plan">
      <div class="care-plan-body">
        <div class="pn-form-grid">
          <label class="pn-field">计划名称 <el-input v-model="planName" maxlength="100" /></label>
          <p class="pn-muted">从入住日开始，每隔指定天数执行。入住前已过的时段跳过。</p>
        </div>
        <div v-for="(item, index) in planItems" :key="index" class="plan-line">
          <label class="pn-field">项目编码<el-input v-model.trim="item.code" maxlength="32" /></label>
          <label class="pn-field">项目名称<el-input v-model.trim="item.label" maxlength="100" /></label>
          <label class="pn-field">执行时间<el-input v-model="item.time" type="time" step="1" /></label>
          <label class="pn-field">间隔天数<el-input-number v-model="item.intervalDays" :min="1" :max="30" /></label>
          <label class="pn-field">执行说明<el-input v-model="item.instruction" maxlength="500" /></label>
          <el-button :disabled="planItems.length===1" @click="removeItem(index)">移除</el-button>
        </div>
        <div class="care-plan-actions">
          <el-button :disabled="planItems.length>=12" @click="addItem">添加项目</el-button>
          <el-button :disabled="busy" @click="savePlan">保存新模板</el-button>
        </div>
      </div>
    </el-collapse-item>
  </el-collapse>
</template>

<style scoped>
.care-plan {
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface);
  box-shadow: var(--pn-shadow-card);
  overflow: hidden;
}
.plan-line { display: flex; flex-wrap: wrap; gap: 12px; align-items: end; }
.plan-line label { flex: 1 1 110px; min-width: 0; }
.plan-line input { width: 100%; }
.care-plan-body { display: grid; gap: 14px; padding: 18px 24px 20px; }
.care-plan-actions { display: flex; justify-content: flex-end; gap: 10px; }

@media (max-width: 760px) {
  .care-plan-body { padding: 14px 16px 16px; }
}
</style>
