/**
 * staffApi —— PetNest 管理端统一请求层（员工端 STAFF）
 *
 * 取代业务页裸 fetch + 手写 Bearer 的写法。所有 PetNest 员工侧接口统一经此模块发出：
 * - 自动携带 `Authorization: Bearer <token>`（token 取自登录态 Cookie，业务页无需再传）
 * - 401：清空会话并跳转登录页（防止 token 过期只弹"请求失败"）
 * - 403：统一"当前操作没有权限"提示
 * - 请求超时 / 断网：中文兜底文案
 * - 后端错误码 → 中文文案映射；未命中走兜底，原始错误码上报 console（不把英文常量直出给用户）
 *
 * 保留既有并发与一致性模式（在业务页侧使用，请求层只提供钩子）：
 * - 幂等键：写操作可通过 `idempotencyKey` 或 `staffApi.idempotencyKey()` 生成，写入 `Idempotency-Key` 头
 * - 乐观锁冲突：业务体继续携带 `version`；409 / 版本类错误码由映射表给出中文提示，前端据此刷新重试
 * - 竞态防护：可传 `signal`（AbortSignal），或在页面内用"请求序号"丢弃过期响应（示例见 docs/foundation-api.md）
 *
 * 说明：本模块基于 axios 独立封装，与原模板的 utils/request.js 解耦，专注承载 PetNest 员工侧统一鉴权、幂等与错误映射。
 */
import axios from 'axios'
import { ElMessage } from 'element-plus'
import { getToken, removeToken } from '@/utils/auth'
import useUserStore from '@/store/modules/user'

/** 接口前缀，与现有业务页 `/api/v1/...` 保持一致 */
export const API_PREFIX = '/api/v1'

/** 默认请求超时（毫秒） */
export const DEFAULT_TIMEOUT = 15000

/** 管理端列表默认页大小（统一标准，分页组件与列表查询都以此为准） */
export const DEFAULT_PAGE_SIZE = 20

/**
 * 业务错误码 → 中文文案。
 * 与现有业务页 messages 保持对齐；新增错误码应先在此登记，避免英文常量直出。
 * 未命中的错误码走 FALLBACK_MESSAGE，原始码通过 console.warn 上报。
 */
export const CODE_MESSAGES = {
  // ---- 认证 / 权限 ----
  UNAUTHORIZED: '登录状态已失效，请重新登录',
  TOKEN_EXPIRED: '登录状态已失效，请重新登录',
  FORBIDDEN: '当前操作没有权限',
  // ---- 订单 / 预订 ----
  ORDER_NOT_FOUND: '订单不存在或已被取消',
  INCIDENT_ALREADY_LINKED: '此告警与订单已有待处理的异常工单',
  ALERT_ORDER_MISMATCH: '此订单不在告警影响范围内，请刷新后核对',
  ORDER_STATE_CHANGED: '订单状态已变化，请刷新核对',
  VERSION_CONFLICT: '订单已变化，请刷新核对',
  STALE_CLEANING: '清洁交接已变化，请刷新核对',
  CLEANING_REQUIRED: '请先完成上一单清洁消毒',
  SLOT_OCCUPIED: '上一只宠物仍在住，请先办理离店',
  OUTSIDE_STAY_DATES: '今天不在预约入住区间内',
  INVALID_DATE_RANGE: '离店日期必须晚于门店今天',
  // ---- 价格 / 库存 ----
  PRICE_NOT_CONFIGURED: '房型尚未配置价格或日期规则',
  INVALID_PRICE: '价格必须大于 0',
  INVALID_PRICE_RULE: '价格规则参数无效',
  INVALID_SERVICE_FEE: '服务费项目信息不符合要求，请核对后重试',
  FEE_CODE_CONFLICT: '服务费项目编码已存在，请更换编码',
  FUTURE_BOOKINGS: '该房位已有尚未结束的预订，不能停用，请先核对订单',
  INVENTORY_BUSY: '当前有库存操作正在进行，请稍后重试',
  // ---- 续住 / 房位冲突 ----
  PET_CONFLICT: '宠物在新增日期已有其他订单，无法续住',
  SLOT_CONFLICT: '新增日期房位已被占用，无法续住',
  SLOT_UNAVAILABLE: '房位或房型已停用，无法续住',
  // ---- 通用校验 ----
  VALIDATION_FAILED: '请检查填写的内容',
  VALIDATION_ERROR: '请检查填写的内容'
}

/** 未映射错误码的兜底文案（禁止把英文错误码直出给用户） */
export const FALLBACK_MESSAGE = '操作失败，请稍后重试'

const instance = axios.create({
  baseURL: API_PREFIX,
  timeout: DEFAULT_TIMEOUT,
  headers: { 'Content-Type': 'application/json;charset=utf-8' }
})

// ---- 请求拦截：自动带 Bearer ----
instance.interceptors.request.use(config => {
  const token = getToken()
  const skipAuth = config.headers?.isToken === false
  if (token && !skipAuth) {
    config.headers.Authorization = 'Bearer ' + token
  }
  return config
})

/** 401：清空登录态并回登录页（重复触发时只跳转一次） */
let handlingUnauthorized = false
function handleUnauthorized() {
  try {
    useUserStore().clearSession()
  } catch {
    removeToken()
  }
  if (handlingUnauthorized) return
  handlingUnauthorized = true
  // 延迟复位，避免连续 401 重复跳转；跳转后会话已清空
  setTimeout(() => { handlingUnauthorized = false }, 1000)
  if (typeof location !== 'undefined' && location.pathname !== '/login') {
    location.assign('/login')
  }
}

/**
 * 把 axios / 网络错误归一化为 staffApi 错误对象。
 * @property {number|null} status  HTTP 状态码
 * @property {string|null} code   后端业务错误码（原始码，不上屏）
 * @property {string}  message    面向用户的中文文案
 * @property {object|null} raw    后端原始响应体
 * @property {boolean} isNormalized 标记已由 staffApi 归一化
 */
function normalizeError(error) {
  if (axios.isCancel(error)) return error

  const status = error.response?.status ?? null
  const body = error.response?.data ?? null
  const rawCode = body?.code || (typeof body === 'string' && body ? body : '')
  const mapped = rawCode ? CODE_MESSAGES[rawCode] : undefined

  let message
  if (status === 401) {
    message = CODE_MESSAGES.UNAUTHORIZED
    handleUnauthorized()
  } else if (status === 403) {
    message = CODE_MESSAGES.FORBIDDEN
    ElMessage.warning(message)
  } else if (status === 409) {
    message = mapped || '信息已变化或存在冲突，请刷新后核对'
  } else if (error.code === 'ECONNABORTED' || /timeout\s*of\s*|超时/i.test(error.message || '')) {
    message = '请求超时，请检查网络后重试'
  } else if (!error.response) {
    message = '无法连接服务，请稍后重试'
  } else {
    message = mapped || FALLBACK_MESSAGE
  }

  // 未登记的原始错误码上报 console，便于排查；不写入面向用户的 message
  if (!mapped) {
    // eslint-disable-next-line no-console
    console.warn('[staffApi] 未映射错误码:', rawCode || '(无)', body?.message || body || error.message)
  }

  const normalized = new Error(message)
  normalized.status = status
  normalized.code = rawCode || null
  normalized.raw = body
  normalized.isNormalized = true
  return normalized
}

/** 解包成功响应：204 返回 null，其余返回响应体 JSON */
function unwrap(response) {
  if (response.status === 204 || response.data == null) return null
  return response.data
}

/**
 * 生成幂等键（UUID v4）。
 * 同一写操作重试 / 防双击时复用同一签名对应的键，避免服务端重复入账。
 */
export function idempotencyKey() {
  return typeof crypto !== 'undefined' && crypto.randomUUID ? crypto.randomUUID() : String(Date.now()) + '-' + Math.random().toString(16).slice(2)
}

/**
 * 底层请求方法。
 * @param {object} config axios 配置，额外支持：
 * @param {string} [config.idempotencyKey] 写入 `Idempotency-Key` 头（写操作建议携带）
 * @param {AbortSignal} [config.signal]  中止信号（页面切走 / 竞态丢弃时使用）
 * @returns {Promise<any>} 响应体；失败 reject 归一化错误
 */
function request(config = {}) {
  const { idempotencyKey: key, ...rest } = config
  const headers = { ...(rest.headers || {}) }
  if (key) headers['Idempotency-Key'] = key
  return instance.request({ ...rest, headers }).then(unwrap).catch(error => {
    if (axios.isCancel(error)) throw error
    throw normalizeError(error)
  })
}

/**
 * staffApi 对外方法集。方法签名保持对齐 REST 动词：
 *   staffApi.get(url, { params, signal, headers, timeout })
 *   staffApi.post(url, body, { idempotencyKey, signal, headers, timeout })
 *   staffApi.put(url, body, { idempotencyKey, signal, headers, timeout })
 *   staffApi.patch(url, body, { idempotencyKey, signal, headers, timeout })
 *   staffApi.delete(url, { params, signal, headers, timeout })
 */
export const staffApi = {
  request,
  get(url, options = {}) {
    return request({ method: 'GET', url, ...options })
  },
  post(url, body, options = {}) {
    return request({ method: 'POST', url, data: body, ...options })
  },
  put(url, body, options = {}) {
    return request({ method: 'PUT', url, data: body, ...options })
  },
  patch(url, body, options = {}) {
    return request({ method: 'PATCH', url, data: body, ...options })
  },
  delete(url, options = {}) {
    return request({ method: 'DELETE', url, ...options })
  }
}

export default staffApi
