/**
 * useIncidents —— 异常照护状态与写操作编排
 *
 * 从 Care.vue 原样搬移：异常列表、跟进说明草稿、本地表单与忙碌态集中在此，
 * 请求仍走 staffApi（/staff/care/incidents），幂等键与乐观锁 version 逻辑不变。
 * 容器只负责把本组合式状态传给 CareIncidentsPanel。
 */
import { ref } from 'vue'
import { staffApi, idempotencyKey } from '@/utils/staffApi'

export function useIncidents({ orderId, error }) {
  const incidents = ref([])
  const incidentNotes = ref({})
  const incidentForm = ref({ category: 'REFUSAL', description: '' })
  const incidentBusy = ref(false)

  function reset() {
    incidents.value = []
    incidentNotes.value = {}
  }

  function resetNotes() {
    incidentNotes.value = {}
  }

  function setIncidentNote(id, note) {
    incidentNotes.value = { ...incidentNotes.value, [id]: note }
  }

  async function createIncident(payload) {
    if (incidentBusy.value || !orderId.value) return
    const description = (payload.description || '').trim()
    error.value = ''
    if (!description) { error.value = '请填写异常情况描述'; return }
    incidentBusy.value = true
    try {
      const created = await staffApi.post('/staff/care/incidents', { orderId: orderId.value, category: payload.category, description }, { idempotencyKey: idempotencyKey() })
      incidents.value = [created, ...incidents.value]
      incidentForm.value = { category: 'REFUSAL', description: '' }
    } catch (e) {
      error.value = e.message
    } finally {
      incidentBusy.value = false
    }
  }

  async function updateIncident(incident, status, note) {
    if (incidentBusy.value) return
    const handlingNote = (note || '').trim()
    error.value = ''
    if (!handlingNote) { error.value = '请先填写处理/跟进说明'; return }
    incidentBusy.value = true
    try {
      const updated = await staffApi.patch('/staff/care/incidents/' + incident.id, { version: incident.version, status, handlingNote }, { idempotencyKey: idempotencyKey() })
      const idx = incidents.value.findIndex(item => item.id === incident.id)
      if (idx >= 0) incidents.value[idx] = updated
      incidentNotes.value = { ...incidentNotes.value, [incident.id]: '' }
    } catch (e) {
      error.value = e.message
    } finally {
      incidentBusy.value = false
    }
  }

  return {
    incidents,
    incidentNotes,
    incidentForm,
    incidentBusy,
    reset,
    resetNotes,
    setIncidentNote,
    createIncident,
    updateIncident
  }
}
