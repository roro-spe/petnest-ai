/**
 * useCareLoader —— 照护任务 / 记录 / 日报 / 照片加载编排
 *
 * 从 Care.vue 原样搬移：任务、原始记录、日报版本与照片（含 Blob 预览、
 * 失败态映射）集中在此；请求仍走 staffApi，AbortController 竞态防护、
 * 并发请求数与原实现一致。异常列表由 useIncidents 持有，加载时同步回填。
 */
import { ref } from 'vue'
import { staffApi, DEFAULT_PAGE_SIZE } from '@/utils/staffApi'

export function useCareLoader({ orderId, date, error, incidents, resetIncidentNotes }) {
  const tasks = ref([])
  const records = ref([])
  const reports = ref([])
  const photos = ref({})
  const failedPhotos = ref({})
  const loading = ref(false)
  let currentLoad

  function clearPhotos() {
    Object.values(photos.value).forEach(URL.revokeObjectURL)
    photos.value = {}
    failedPhotos.value = {}
  }

  async function loadPhoto(id, signal) {
    try {
      const blob = await staffApi.request({ method: 'GET', url: '/staff/media/' + id, responseType: 'blob', signal })
      if (!signal.aborted) photos.value[id] = URL.createObjectURL(blob)
    } catch (err) {
      if (err.name === 'CanceledError') return
      if (!signal.aborted) failedPhotos.value[id] = true
    }
  }

  async function load() {
    currentLoad?.abort()
    clearPhotos()
    if (!orderId.value || !date.value) return
    const { signal } = currentLoad = new AbortController()
    const orderPath = '/staff/orders/' + orderId.value
    error.value = ''
    loading.value = true
    try {
      const [taskList, recordList, reportList, incidentList] = await Promise.all([
        staffApi.get('/staff/tasks', { params: { date: date.value, orderId: orderId.value }, signal }),
        staffApi.get(orderPath + '/care', { params: { date: date.value }, signal }),
        staffApi.get(orderPath + '/reports', { params: { date: date.value }, signal }),
        staffApi.get('/staff/care/incidents', { params: { orderId: orderId.value, size: DEFAULT_PAGE_SIZE }, signal })
      ])
      if (signal.aborted) return
      tasks.value = taskList
      records.value = recordList
      reports.value = reportList
      incidents.value = incidentList.items || incidentList
      resetIncidentNotes()
      for (const id of new Set(recordList.map(record => record.media_id).filter(Boolean))) loadPhoto(id, signal)
    } catch (err) {
      if (err.name === 'CanceledError') return
      if (!signal.aborted) error.value = err.message
    } finally {
      if (!signal.aborted) loading.value = false
    }
  }

  function reset() {
    tasks.value = []
    records.value = []
    reports.value = []
    clearPhotos()
    loading.value = false
    error.value = ''
  }

  function abort() {
    currentLoad?.abort()
    clearPhotos()
  }

  return { tasks, records, reports, photos, failedPhotos, loading, load, reset, abort, clearPhotos }
}
