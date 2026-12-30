/**
 * useRefund —— 取消预订 / 退款编排
 *
 * 从 Bookings.vue 原样搬移：退款预览、原因与忙碌态集中在此；
 * 请求仍走 staffApi（/staff/orders/:id/refund-preview、/cancel），
 * 幂等键、409 乐观锁冲突恢复逻辑不变。
 */
import { ref } from 'vue'
import { staffApi, idempotencyKey } from '@/utils/staffApi'

export function useRefund({ reload, reloadOrders, notify }) {
  const refundVisible = ref(false)
  const refundReason = ref('')
  const refunding = ref(false)
  const refundOrder = ref(null)
  const refundError = ref('')
  const refundDetail = ref(null)

  let previewSequence = 0
  async function openRefund(order) {
    const sequence = ++previewSequence
    refundOrder.value = order
    refundReason.value = ''
    refundError.value = ''
    refundDetail.value = null
    refundVisible.value = true
    try {
      const preview = await staffApi.get('/staff/orders/' + order.id + '/refund-preview')
      if (sequence !== previewSequence) return
      const paidCents = Number(preview.paidCents) || 0
      const refundableCents = Number(preview.refundCents) || 0
      refundDetail.value = {
        paidCents,
        refundableCents,
        retainedCents: Number(preview.retainedCents) || 0,
        ruleNote: preview.description ? '退款规则：' + preview.description : '应退金额与保留金额以本次退款预览为准。',
        channel: '原路退回',
        arrivalNote: '1–3 个工作日到账',
        reasonRequired: true,
        reasonLabel: '退款原因',
        reasonPlaceholder: '请填写取消 / 退款原因，将同步告知主人'
      }
    } catch (e) {
      if (sequence !== previewSequence || e.name === 'CanceledError') return
      refundError.value = e.message || '退款明细加载失败，请关闭后重试'
    }
  }

  async function confirmRefund({ reason }) {
    const order = refundOrder.value
    if (!order || !refundDetail.value || refunding.value || !reason?.trim()) return
    refundError.value = ''
    refunding.value = true
    try {
      await staffApi.post('/staff/orders/' + order.id + '/cancel', {
        version: order.version,
        reason
      }, { idempotencyKey: idempotencyKey() })
      refundVisible.value = false
      refundReason.value = ''
      notify(`已取消订单 ${order.orderNo}` +
        (refundDetail.value?.refundableCents ? `，退款 ¥${(refundDetail.value.refundableCents / 100).toFixed(2)}` : ''))
      await reload()
    } catch (e) {
      if (e.name === 'CanceledError') return
      refundError.value = e.message
      if (e.status === 409) await reloadOrders()
    } finally {
      refunding.value = false
    }
  }

  return {
    refundVisible,
    refundReason,
    refunding,
    refundOrder,
    refundError,
    refundDetail,
    openRefund,
    confirmRefund
  }
}
