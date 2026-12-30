/**
 * 跨页面导航封装。
 * tabBar 页面无法通过 URL query 传参，统一经 store 暂存待展示模式与订单 id。
 */
import { store } from './store.js'

/** 跳转寄养 tab（mode: reserve 预约 / orders 订单；orderId 聚焦订单） */
export function goTabBooking(mode = 'reserve', orderId = '') {
  store.bookingMode = mode
  store.pendingOrderId = orderId
  uni.switchTab({ url: '/pages/booking/booking' })
}

/** 跳转照护 tab（orderId 定位照护订单） */
export function goTabCare(orderId = '') {
  store.pendingCareId = orderId
  uni.switchTab({ url: '/pages/care/care' })
}

/** 跳转二级页（chat / notifications / pets） */
export function goPage(url) {
  uni.navigateTo({ url })
}
