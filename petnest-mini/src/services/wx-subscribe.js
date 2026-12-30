/**
 * 微信订阅消息（配置门控，未配置时完全静默）。
 * - 模板 ID 只来自后端 `GET /api/v1/owner/notifications/subscribe-config`，前端不写死；
 * - 一次性订阅必须由用户手势触发（点击按钮），本模块不会自动弹窗；
 * - 配置未启用 / 无模板 ID / 平台不支持时一律静默返回未请求，不抛错、不提示；
 * - H5 端无订阅能力：不引用任何订阅授权 API，直接返回未请求。
 */

let cachedConfig = null
let pendingLoad = null

function emptyConfig() {
  return { enabled: false, templateIds: [] }
}

/** 校验并归一化后端返回的配置；形状不符返回 null（不缓存） */
function normalizeConfig(data) {
  if (!data || typeof data !== 'object' || Array.isArray(data)) return null
  if (typeof data.enabled !== 'boolean' || !Array.isArray(data.templateIds)) return null
  const templateIds = []
  for (const id of data.templateIds) {
    if (typeof id !== 'string') continue
    const trimmed = id.trim()
    if (trimmed && !templateIds.includes(trimmed)) templateIds.push(trimmed)
  }
  return { enabled: data.enabled === true, templateIds }
}

/**
 * 配置是否可用于订阅：已启用且存在至少一个模板 ID。
 * @param {{enabled?: boolean, templateIds?: string[]}|null} config
 * @returns {boolean}
 */
export function isSubscribeAvailable(config) {
  return !!config && config.enabled === true && Array.isArray(config.templateIds) && config.templateIds.length > 0
}

/**
 * 读取订阅消息配置（同一时刻只保留一个在途请求）。
 * 仅当 statusCode === 200 且 data 形状正确时缓存并返回；网络失败 / 非 200 / 异常返回
 * `{ enabled: false, templateIds: [] }`，不抛错、不弹提示。
 * @param {Function} api 请求函数（session.authenticatedRequest）
 * @returns {Promise<{enabled: boolean, templateIds: string[]}>}
 */
export function loadSubscribeConfig(api) {
  if (typeof api !== 'function') return Promise.resolve(emptyConfig())
  if (pendingLoad) return pendingLoad
  pendingLoad = Promise.resolve()
    .then(() => api('/owner/notifications/subscribe-config'))
    .then(result => {
      pendingLoad = null
      const normalized = result && result.statusCode === 200 ? normalizeConfig(result.data) : null
      if (!normalized) return emptyConfig()
      cachedConfig = normalized
      return normalized
    })
    .catch(() => {
      pendingLoad = null
      return emptyConfig()
    })
  return pendingLoad
}

/**
 * 由用户手势触发的订阅授权（一次性订阅）。
 * 配置未加载先加载；仅当配置可用且平台提供订阅授权能力时调用；
 * 用户拒绝 / 取消 / 平台异常不抛错。`requested` 表示本次是否实际发起了授权请求，
 * `accepted` 为用户同意接收的模板 ID 列表。
 * @param {Function} api 请求函数（session.authenticatedRequest）
 * @returns {Promise<{requested: boolean, accepted: string[]}>}
 */
export async function requestSubscribe(api) {
  // #ifdef H5
  // H5 端无微信订阅消息能力：不引用订阅授权 API，直接返回未请求。
  return { requested: false, accepted: [] }
  // #endif

  // #ifdef MP-WEIXIN
  const config = cachedConfig || await loadSubscribeConfig(api)
  if (!isSubscribeAvailable(config)) return { requested: false, accepted: [] }
  if (typeof uni === 'undefined' || typeof uni.requestSubscribeMessage !== 'function') {
    return { requested: false, accepted: [] }
  }
  const tmplIds = config.templateIds.slice()
  try {
    const result = await new Promise((resolve, reject) => {
      uni.requestSubscribeMessage({ tmplIds, success: resolve, fail: reject })
    })
    const accepted = tmplIds.filter(id => result && result[id] === 'accept')
    return { requested: true, accepted }
  } catch {
    // 用户取消 / 拒绝 / 平台异常：静默降级
    return { requested: true, accepted: [] }
  }
  // #endif
}
