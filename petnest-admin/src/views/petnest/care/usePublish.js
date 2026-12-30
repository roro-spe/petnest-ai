/**
 * usePublish —— 日报发布确认编排
 *
 * 从 Care.vue 原样搬移：发布目标、摘要与忙碌态集中在此；发布请求仍走
 * staffApi（/staff/reports/:id/publish），幂等键与乐观锁 version 逻辑不变。
 */
import { computed, ref } from 'vue'
import { staffApi, idempotencyKey } from '@/utils/staffApi'

export function usePublish({ load }) {
  const publishTarget = ref(null)
  const publishSummary = ref('')
  const publishBusy = ref(false)
  const publishError = ref('')
  const publishDialogVisible = computed({
    get: () => !!publishTarget.value,
    set: v => { if (!v) { publishTarget.value = null; publishSummary.value = '' } }
  })

  function onOpenPublish(report, summary) {
    publishError.value = ''
    publishTarget.value = report
    publishSummary.value = summary
  }

  async function confirmPublish() {
    const report = publishTarget.value
    if (!report || publishBusy.value) return
    publishError.value = ''
    publishBusy.value = true
    try {
      await staffApi.post('/staff/reports/' + report.id + '/publish', { version: report.version, summary: publishSummary.value }, { idempotencyKey: idempotencyKey() })
      publishTarget.value = null
      publishSummary.value = ''
      await load()
    } catch (err) {
      publishError.value = err.status === 409 ? '日报状态已变化，请关闭并重新查询后核对。' : (err.message || '发布未确认，请重新查询日报状态。')
    } finally {
      publishBusy.value = false
    }
  }

  return { publishTarget, publishSummary, publishBusy, publishError, publishDialogVisible, onOpenPublish, confirmPublish }
}
