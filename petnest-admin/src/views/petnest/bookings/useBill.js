/**
 * useBill —— 订单账单查看 / 打印 / 导出编排
 *
 * 从 Bookings.vue 原样搬移：账单数据、错误态与导出忙碌态集中在此；
 * 请求仍走 staffApi（/staff/orders/:id/bill、/bill/export），竞态与取消处理不变。
 * 打印页 HTML 由 billPrint.js 纯函数构建。
 */
import { ref } from 'vue'
import { staffApi, idempotencyKey } from '@/utils/staffApi'
import { buildBillHtml } from './billPrint'

export function useBill() {
  const billDialog = ref(false)
  const bill = ref(null)
  const billOrder = ref(null)
  const billError = ref('')
  const billExporting = ref(false)

  let billSequence = 0
  async function openBill(order) {
    const sequence = ++billSequence
    billOrder.value = order
    bill.value = null
    billError.value = ''
    billDialog.value = true
    try {
      const result = await staffApi.get('/staff/orders/' + order.id + '/bill')
      if (sequence === billSequence) bill.value = result
    } catch (e) {
      if (e.name === 'CanceledError' || sequence !== billSequence) return
      billError.value = e.message
    }
  }

  function printBill() {
    const b = bill.value
    if (!b) return
    const html = buildBillHtml(b)
    const win = window.open('', '_blank', 'width=820,height=900')
    if (!win) { billError.value = '浏览器阻止了打印窗口，请允许弹窗后重试'; return }
    win.document.open()
    win.document.write(html)
    win.document.close()
    win.focus()
    setTimeout(() => { try { win.print() } catch { /* 忽略打印异常 */ } }, 200)
  }

  async function exportBill() {
    const b = bill.value
    if (!b || billExporting.value) return
    billExporting.value = true
    billError.value = ''
    try {
      const orderId = billOrder.value?.id || b.orderId
      const blob = await staffApi.request({
        method: 'GET',
        url: '/staff/orders/' + orderId + '/bill/export',
        responseType: 'blob'
      })
      const filename = 'petnest-bill-' + b.orderNo + '.csv'
      const url = URL.createObjectURL(blob)
      const link = document.createElement('a')
      link.href = url
      link.download = filename
      document.body.appendChild(link)
      link.click()
      link.remove()
      setTimeout(() => URL.revokeObjectURL(url), 1000)
    } catch (e) {
      if (e.name === 'CanceledError') return
      billError.value = e.message
    } finally {
      billExporting.value = false
    }
  }

  return { billDialog, bill, billOrder, billError, billExporting, openBill, printBill, exportBill }
}
