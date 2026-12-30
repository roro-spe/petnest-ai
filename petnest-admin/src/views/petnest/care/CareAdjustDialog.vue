<script setup>
/**
 * CareAdjustDialog —— 调整照护任务弹窗
 *
 * 待调整任务对象由容器持有（同一引用）；本面板回传确认调整与关闭动作。
 * 调整请求（幂等键、乐观锁 version）仍由容器 saveChange 完成。
 */
defineProps({
  change: { type: Object, default: null },
  busy: { type: Boolean, default: false },
  error: { type: String, default: '' }
})

const emit = defineEmits(['save', 'close'])
</script>

<template>
  <el-dialog :model-value="!!change" title="调整照护任务" width="min(440px,95vw)" @close="emit('close')" append-to-body>
    <div v-if="change" class="care-plan-body">
      <el-checkbox v-model="change.cancel">取消本次任务</el-checkbox>
      <label v-if="!change.cancel" class="pn-field">当日新时间（须晚于当前时间）<el-input type="time" v-model="change.time" /></label>
      <el-input v-model="change.reason" maxlength="300" placeholder="填写调整原因" />
      <p v-if="error" role="alert">{{error}}</p>
      <el-button type="primary" :disabled="busy||!change.reason.trim()||(!change.cancel&&!change.time)" @click="emit('save')">确认调整</el-button>
    </div>
  </el-dialog>
</template>

<style scoped>
.care-plan-body { display: grid; gap: 14px; padding: 18px 24px 20px; }
</style>
