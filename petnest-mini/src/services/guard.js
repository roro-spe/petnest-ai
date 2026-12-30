/**
 * 页面登录态守卫。
 * 各页面 onShow / onLoad 调用 ensureOwner()：会话未就绪时等待；未登录则跳转登录页。
 */
import { store } from './store.js'

/**
 * @returns {boolean} 当前是否已登录放行
 */
export function ensureOwner() {
  if (!store.authReady) return false
  if (!store.owner) {
    uni.reLaunch({ url: '/pages/login/login' })
    return false
  }
  return true
}
