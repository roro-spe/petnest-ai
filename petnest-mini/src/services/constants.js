/**
 * PetNest AI 主人端 · 共享常量与错误码中文映射。
 * 收敛此前散落在 Booking / Care / Chat / Notifications / Pets 等组件内的手抄映射。
 * 业务组件后续可直接引用本文件；旧组件暂不改动，沿用其本地副本。
 */

/** 订单状态 → 中文文案 */
export const ORDER_STATUS_MAP = {
  RESERVED: '待入住',
  CHECKED_IN: '寄养中',
  CHECKED_OUT: '已离店',
  CANCELLED: '已取消'
}

/** 支付状态 → 中文文案 */
export const PAYMENT_STATUS_MAP = {
  UNPAID: '未支付',
  PAID: '已支付',
  PARTIALLY_PAID: '待补款',
  PARTIAL_REFUND: '部分退款',
  REFUNDED: '已退款'
}

/** 通知类型 → 中文文案 */
export const NOTIFICATION_KIND_MAP = {
  BOOKING: '预约',
  STAY: '入住',
  REPORT: '日报',
  CARE: '照护',
  DEPARTURE: '离店',
  ALERT: '告警',
  CARE_DUE: '照护到期',
  INCIDENT_DUE: '异常跟进',
  HEALTH: '健康档案'
}

/** 健康档案状态 → 中文文案 */
export const HEALTH_STATUS_MAP = {
  VALID: '有效',
  EXPIRED: '已过期',
  MISSING: '未填写'
}

/**
 * 物种枚举码 → 中文文案（唯一映射来源）。
 * 仅登记常见物种；未知码不得英文直出，展示处按 speciesLabel 返回空串处理。
 */
export const SPECIES_MAP = {
  DOG: '狗狗',
  CAT: '猫咪',
  RABBIT: '兔子',
  BIRD: '鸟类',
  HAMSTER: '仓鼠',
  REPTILE: '爬宠',
  OTHER: '其他'
}

/**
 * 按物种枚举码取中文文案；未知 / 空码返回空串。
 * @param {string|null|undefined} code 后端返回的物种枚举码（如 DOG / CAT）
 * @returns {string}
 */
export function speciesLabel(code) {
  if (!code) return ''
  return SPECIES_MAP[String(code).trim().toUpperCase()] || ''
}

/** 客服回复来源 → 中文文案 */
export const CHAT_SOURCE_MAP = {
  LOCAL_RULES: '本地规则演示',
  NO_EVIDENCE: '缺少可核实依据',
  NEEDS_INPUT: '请补充查询条件',
  SPRING_AI: '自建 AI 客服',
  BACKEND: '自建数据查询'
}

/** 预订 / 支付 / 续住 / 取消等账单相关业务码 → 中文文案 */
export const BILLING_ERROR_MAP = {
  PRICE_NOT_CONFIGURED: '门店尚未配置该日期价格，请联系门店',
  AMOUNT_MISMATCH: '支付金额与待付金额不一致，请刷新订单',
  ALREADY_PAID: '订单已结清，无需重复支付',
  IDEMPOTENCY_MISMATCH: '重复提交内容不一致，请刷新后重试',
  VERSION_CONFLICT: '订单已变化，请刷新后重试',
  PET_CONFLICT: '续住日期与宠物其他订单冲突',
  SLOT_CONFLICT: '续住日期房位已被占用',
  ORDER_STATE_CHANGED: '订单状态已变化，请刷新',
  ALREADY_REVIEWED: '该订单已评价',
  NOT_FOUND: '未找到对应数据',
  INVALID_DATE_RANGE: '日期无效，请检查离店日期',
  INVALID_REQUEST: '请求参数无效',
  INVALID_KEY: '请求标识无效，请重试'
}

/** 客服 AI 相关业务码 → 中文文案 */
export const CHAT_ERROR_MAP = {
  PROVIDER_AUTH_FAILED: 'AI 服务鉴权失败，请联系店员',
  PROVIDER_RATE_LIMITED: 'AI 服务繁忙，请稍后重试',
  PROVIDER_UNAVAILABLE: 'AI 服务暂时不可用，请稍后重试',
  AI_STREAM_FAILED: '客服回复中断，请重试',
  TOOL_ROUTING_FAILED: '客服暂时无法理解查询，请换种说法',
  INVALID_AI_OUTPUT: '客服回复格式异常，请重试',
  PROVIDER_NOT_CONFIGURED: 'AI 服务未配置，请联系店员',
  NOT_FOUND: '未找到对应数据'
}

/**
 * 全局错误码 → 中文文案。
 * 合并账单码、客服码与通用会话/资源/参数码；未命中时走兜底文案。
 */
export const ERROR_CODE_MAP = {
  ...BILLING_ERROR_MAP,
  ...CHAT_ERROR_MAP,
  UNAUTHORIZED: '登录状态已失效，请重新登录',
  UNAUTHENTICATED: '登录状态已失效，请重新登录',
  TOKEN_EXPIRED: '登录状态已失效，请重新登录',
  FORBIDDEN: '无权查看该数据',
  ORDER_NOT_FOUND: '订单不存在或无权访问，请重新选择订单',
  INVALID_METRIC: '查询指标无效',
  INVALID_DATE_RANGE: '日期无效，请检查离店日期'
}

/** 请求失败兜底文案 */
export const FALLBACK_REQUEST_MESSAGE = '请求失败，请稍后重试'

/**
 * 按后端业务码取中文文案；未命中返回 fallback。
 * @param {string|number|null|undefined} code 后端返回的错误码（如 r.data.code）
 * @param {string} fallback 兜底文案
 * @returns {string}
 */
export function messageForCode(code, fallback = FALLBACK_REQUEST_MESSAGE) {
  if (!code) return fallback
  return ERROR_CODE_MAP[code] || fallback
}

/** 反馈条语义 tone 枚举（与 PnFeedback 组件对齐） */
export const FEEDBACK_TONE = {
  SUCCESS: 'success',
  WARNING: 'warning',
  ERROR: 'error',
  INFO: 'info'
}
