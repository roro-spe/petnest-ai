/**
 * 轻量全局状态（Vue reactive，未引入 pinia）。
 * 管理：登录会话、宠物/订单共享缓存、版本号广播、未读数、近期订单、跨 tab 路由参数。
 *
 * 说明：业务组件直接 import 本 store 并 watch petsVersion / ordersVersion（见 Care / Chat / Booking），
 * 页面不再通过 props 传递版本号；bumpPets() / bumpOrders() 自增后由组件内部触发刷新。
 */
import { reactive } from 'vue'

const TOKEN_KEY = 'pn:owner:token'
const IDENTITY_KEY = 'pn:owner:identity'

export const store = reactive({
  /** App 启动会话检查是否完成（页面据此决定是否放行） */
  authReady: false,
  /** 当前登录主人身份对象（/auth/me 返回），未登录为 null */
  owner: null,
  /** 当前访问令牌（与本地持久化同步） */
  token: '',
  /** 共享宠物缓存（预留；业务组件内部列表仍各自维护） */
  pets: [],
  /** 共享订单缓存 */
  orders: [],
  /** 宠物数据版本号：变更后自增，替代旧的 prop 钻透广播 */
  petsVersion: 0,
  /** 订单数据版本号：变更后自增 */
  ordersVersion: 0,
  /** 未读通知数 */
  unread: 0,
  /** 近期待入住 / 在住订单（首页卡片） */
  recentOrder: null,
  /** 预订 tab 待展示模式：reserve 预约 / orders 订单 */
  bookingMode: 'reserve',
  /** 跨 tab 跳转时携带的订单 id（订单聚焦 / 照护定位） */
  pendingCareId: '',
  pendingOrderId: ''
})

export function setOwner(owner) {
  store.owner = owner || null
}

/** 清空会话状态（不清除本地存储；登出 / 401 时配合 clearLocal 使用） */
export function clearSession() {
  store.owner = null
  store.token = ''
  store.unread = 0
  store.recentOrder = null
  store.pendingOrderId = ''
  store.pendingCareId = ''
  store.bookingMode = 'reserve'
}

export function bumpPets() {
  store.petsVersion += 1
}

export function bumpOrders() {
  store.ordersVersion += 1
}

export function setUnread(count) {
  store.unread = Number.isFinite(count) && count > 0 ? count : 0
}

export function setRecentOrder(order) {
  store.recentOrder = order || null
}

/* ---------------- 本地持久化（uni.storage） ---------------- */

function safeGet(key) {
  try {
    return uni.getStorageSync(key) || ''
  } catch {
    return ''
  }
}

function safeSet(key, value) {
  try {
    if (value === '' || value === null || value === undefined) uni.removeStorageSync(key)
    else uni.setStorageSync(key, value)
  } catch {
    /* 存储不可用时静默失败，不阻断流程 */
  }
}

/** 读取本地令牌与身份；返回 { token, owner }，无会话时为空串/null。 */
export function readLocal() {
  const token = safeGet(TOKEN_KEY)
  let owner = null
  const rawOwner = safeGet(IDENTITY_KEY)
  if (rawOwner) {
    try {
      owner = typeof rawOwner === 'string' ? JSON.parse(rawOwner) : rawOwner
    } catch {
      owner = null
    }
  }
  return { token, owner }
}

/** 持久化令牌与身份，并同步到内存 store。 */
export function persistLocal(token, owner) {
  safeSet(TOKEN_KEY, token || '')
  safeSet(IDENTITY_KEY, owner ? JSON.stringify(owner) : '')
  store.token = token || ''
  store.owner = owner || null
}

/** 清除本地会话存储与内存状态。 */
export function clearLocal() {
  safeSet(TOKEN_KEY, '')
  safeSet(IDENTITY_KEY, '')
  clearSession()
}
