/**
 * 预订工作台共享常量与格式化工具。
 * 状态中文映射集中在本文件；错误码中文文案由 staffApi CODE_MESSAGES 统一兜底，页面不再散装维护。
 */

export const ORDER_STATUS = {
  RESERVED: '待入住',
  CHECKED_IN: '寄养中',
  CHECKED_OUT: '已离店',
  CANCELLED: '已取消'
}

export const LIVE_STATUS = {
  READY: '已就绪',
  OCCUPIED: '在住',
  CLEANING: '待清洁'
}

export const PAYMENT_STATUS = {
  UNPAID: '未支付',
  PAID: '已支付',
  PARTIALLY_PAID: '待补款',
  PARTIAL_REFUND: '部分退款',
  REFUNDED: '已退款'
}

/** 宠物物种枚举 → 中文展示（后端返回 DOG/CAT，禁止直出英文枚举） */
export const SPECIES_LABEL = {
  DOG: '犬',
  CAT: '猫'
}

/** 金额（分）→ ¥xx.xx */
export const money = cents => '¥' + (Number(cents || 0) / 100).toFixed(2)

export const payLabel = code => PAYMENT_STATUS[code] || code || '未支付'

export const speciesLabel = code => SPECIES_LABEL[code] || code || ''

/**
 * 订单 / 宠物物种的安全展示文案：仅返回已登记的中文映射；
 * 字段缺失或未知枚举返回空串（speciesLabel 对未知码会原样返回英文码，展示前必须先过本函数）。
 */
export const speciesText = code => (code && SPECIES_LABEL[code]) || ''

/** 订单状态标签（兜底原样返回，避免英文枚举上屏） */
export const orderStatusLabel = code => ORDER_STATUS[code] || code || '未知状态'

/** 房位现场状态标签 */
export const liveStatusLabel = code => LIVE_STATUS[code] || code || '—'
