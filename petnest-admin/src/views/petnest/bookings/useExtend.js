/**
 * useExtend —— 续住办理编排
 *
 * 从 Bookings.vue 原样搬移：续住订单 / 表单 / 报价 / 忙碌态集中在此；
 * 请求仍走 staffApi（/staff/orders/:id/extend、/staff/quote），幂等键、
 * 409 乐观锁冲突恢复与报价重算逻辑不变。
 */
import { computed, ref, watch } from 'vue'
import { staffApi, idempotencyKey } from '@/utils/staffApi'
import { addShanghaiDays, compareShanghaiDay } from '@/utils/shanghaiTime'

export function useExtend({ reload, reloadOrders, notify }) {
  const extendDialog = ref(false)
  const extendOrder = ref(null)
  const extendError = ref('')
  const extendForm = ref({ newDeparture: '', note: '店员办理续住' })
  const extendQuote = ref(null)
  const extendQuoteError = ref('')
  const extendBusy = ref(false)
  let extendKey = idempotencyKey()

  const canSubmitExtend = computed(() => {
    const order = extendOrder.value
    const next = extendForm.value.newDeparture
    return !!order && !!next && compareShanghaiDay(next, order.departure) > 0 && !extendQuoteError.value
  })

  async function loadExtendQuote() {
    extendQuote.value = null
    extendQuoteError.value = ''
    const order = extendOrder.value
    if (!order) return
    const next = extendForm.value.newDeparture
    if (!next || compareShanghaiDay(next, order.departure) <= 0) return
    try {
      extendQuote.value = await staffApi.get('/staff/quote', {
        params: { slotId: order.slotId, arrival: order.departure, departure: next, includeServiceFees: 'false' }
      })
    } catch (e) {
      if (e.name === 'CanceledError') return
      extendQuoteError.value = e.message
    }
  }

  function openExtend(order) {
    extendOrder.value = order
    extendError.value = ''
    notify('')
    extendQuote.value = null
    extendQuoteError.value = ''
    extendForm.value = { newDeparture: addShanghaiDays(order.departure, 1), note: '店员办理续住' }
    extendKey = idempotencyKey()
    extendDialog.value = true
    loadExtendQuote()
  }

  async function submitExtend() {
    if (extendBusy.value || !extendOrder.value) return
    extendError.value = ''
    const order = extendOrder.value
    const next = extendForm.value.newDeparture
    if (!next) { extendError.value = '请选择新的离店日期'; return }
    if (compareShanghaiDay(next, order.departure) <= 0) {
      extendError.value = '新的离店日期必须晚于当前离店日期 ' + order.departure
      return
    }
    if (extendQuoteError.value) { extendError.value = extendQuoteError.value; return }
    extendBusy.value = true
    try {
      await staffApi.post('/staff/orders/' + order.id + '/extend', {
        version: order.version,
        newDeparture: next,
        note: extendForm.value.note
      }, { idempotencyKey: extendKey })
      extendKey = idempotencyKey()
      extendDialog.value = false
      notify(`续住成功：${order.orderNo} 离店日期已更新为 ${next}` +
        (extendQuote.value ? `，新增房费 ¥${(Number(extendQuote.value.totalCents) / 100).toFixed(2)}` : ''))
      await reload()
    } catch (e) {
      if (e.name === 'CanceledError') return
      extendError.value = e.message
      if (e.status === 409) await reloadOrders()
      await loadExtendQuote()
    } finally {
      extendBusy.value = false
    }
  }

  watch(() => extendForm.value.newDeparture, () => {
    if (extendDialog.value) loadExtendQuote()
  })

  return {
    extendDialog,
    extendOrder,
    extendError,
    extendForm,
    extendQuote,
    extendQuoteError,
    extendBusy,
    canSubmitExtend,
    loadExtendQuote,
    openExtend,
    submitExtend
  }
}
