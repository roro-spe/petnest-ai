/**
 * 统一请求层。
 * - 自动携带 Bearer 令牌（store.token，可被 options.token 覆盖）
 * - 超时控制（普通请求 10s，流式客服 90s）
 * - 401 统一清除本地会话并跳转登录页（登录 / 登出等请求可用 skipAuthRedirect 跳过）
 * - 网络错误 / 超时中文兜底；业务码中文映射见 constants.messageForCode
 * - 保留既有能力：Idempotency-Key 由调用方经 headers 透传；乐观锁 version 由调用方数据携带；
 *   请求序列号防竞态在各组件内部保留，本层不干预。
 */
import { store, clearLocal } from './store.js'
import { messageForCode, FALLBACK_REQUEST_MESSAGE } from './constants.js'

let base = (import.meta.env.VITE_PUBLIC_API_BASE || '').trim().replace(/\/+$/, '')
// #ifdef MP-WEIXIN
// 微信开发者工具没有 H5 的 Vite 代理，默认直连本机演示服务。
if (!base) base = 'http://127.0.0.1:8080'
// #endif
const DEFAULT_TIMEOUT = 10000
const STREAM_TIMEOUT = 90000

function resolveToken(options) {
  return options.token || store.token || ''
}

function buildHeader(options, token) {
  return {
    ...(options.headers || {}),
    ...(token ? { Authorization: 'Bearer ' + token } : {})
  }
}

function handleUnauthorized() {
  clearLocal()
  uni.reLaunch({ url: '/pages/login/login' })
}

/** 网络失败兜底文案（uni.request fail 的 errMsg 区分超时与断网） */
function networkError(errMsg) {
  const msg = String(errMsg || '')
  if (msg.includes('timeout')) return new Error('请求超时，请稍后重试')
  return new Error('无法连接服务，请检查网络后重试')
}

/* ---------------- SSE / 分块读取（既有实现保留） ---------------- */

// Decode complete SSE frames only. A UTF-8 character may span network chunks.
function events(onDelta) {
  let pending = [], result
  return {
    push(buffer) {
      for (const byte of new Uint8Array(buffer)) {
        if (byte !== 10) { pending.push(byte); continue }
        const line = decodeURIComponent(pending.map(n => '%' + n.toString(16).padStart(2, '0')).join(''))
        pending = []
        if (!line.startsWith('data:')) continue
        const event = JSON.parse(line.slice(5))
        if (event.error) throw Error(event.error)
        if (event.delta) onDelta(event.delta)
        if (event.done) result = event.done
      }
    },
    finish() {
      if (!result) throw Error('客服连接中断，请重试')
      return { statusCode: 200, data: result }
    }
  }
}

// #ifdef H5
async function readStream(url, headers, data, onDelta, onTask) {
  const controller = new AbortController()
  // 向后兼容：onTask 可选；调用方持有句柄后可随时 abort() 中止底层 fetch 流。
  if (typeof onTask === 'function') onTask({ abort: () => controller.abort() })
  const res = await fetch(url, {
    method: 'POST',
    headers: { ...headers, 'Content-Type': 'application/json' },
    body: JSON.stringify(data),
    signal: controller.signal
  })
  if (!res.ok) return { statusCode: res.status }
  const reader = res.body.getReader(), stream = events(onDelta)
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) return stream.finish()
      stream.push(value)
    }
  } finally { reader.releaseLock() }
}
// #endif

// #ifdef MP-WEIXIN
function readChunks(url, header, data, onDelta, onTask) {
  return new Promise((resolve, reject) => {
    const stream = events(onDelta)
    const task = wx.request({
      url, header, data, method: 'POST', enableChunked: true, timeout: STREAM_TIMEOUT,
      success: r => { try { resolve(r.statusCode === 200 ? stream.finish() : r) } catch (e) { reject(e) } },
      fail: () => reject(Error('无法连接客服'))
    })
    // requestTask 自带 abort()，直接透传给调用方中止分块请求。
    if (typeof onTask === 'function') onTask(task)
    task.onChunkReceived(({ data }) => { try { stream.push(data) } catch (e) { reject(e); task.abort() } })
  })
}
// #endif

/* ---------------- 统一入口 ---------------- */

/**
 * 发起请求。
 * @param {string} path 以 / 开头的业务路径（自动拼接 /api/v1 前缀）
 * @param {object} options
 * @param {string} [options.token] 覆盖默认令牌
 * @param {string} [options.method] GET/POST/PATCH/...
 * @param {object} [options.data] 请求体
 * @param {object} [options.headers] 自定义请求头（Idempotency-Key 在此透传）
 * @param {Function} [options.onDelta] 流式回复回调（客服 SSE）
 * @param {Function} [options.onTask] 流式句柄回调：收到带 abort() 的任务句柄，用于中止生成（仅 onDelta 流式通道生效）
 * @param {string} [options.responseType] arraybuffer 等
 * @param {boolean} [options.skipAuthRedirect] 401 时不跳转登录（登录/登出请求）
 * @param {number} [options.timeout] 自定义超时毫秒
 * @returns {Promise<{statusCode:number, data?:any}>} 与既有调用方分支约定一致
 */
export function request(path, options = {}) {
  const { onDelta, responseType, skipAuthRedirect = false, method = 'GET', data, onTask } = options
  const token = resolveToken(options)
  const header = buildHeader(options, token)

  if (onDelta) {
    const url = base + '/api/v1/owner/chat/stream'
    // #ifdef H5
    return readStream(url, header, data, onDelta, onTask).then(res => {
      if (res.statusCode === 401 && !skipAuthRedirect) handleUnauthorized()
      return res
    })
    // #endif
    // #ifdef MP-WEIXIN
    if (wx.canIUse('request.object.enableChunked')) {
      return readChunks(url, header, data, onDelta, onTask).then(res => {
        if (res.statusCode === 401 && !skipAuthRedirect) handleUnauthorized()
        return res
      })
    }
    // #endif
  }

  return new Promise((resolve, reject) => {
    uni.request({
      url: base + '/api/v1' + path,
      method,
      responseType,
      data,
      timeout: options.timeout || (onDelta ? STREAM_TIMEOUT : DEFAULT_TIMEOUT),
      header,
      success: res => {
        if (res.statusCode === 401 && !skipAuthRedirect) handleUnauthorized()
        resolve(res)
      },
      fail: err => reject(networkError(err && err.errMsg))
    })
  })
}

/**
 * 按业务码取中文文案（透传 constants.messageForCode）。
 * @param {string} code 后端错误码
 * @param {string} fallback 兜底文案
 */
export function resolveMessage(code, fallback = FALLBACK_REQUEST_MESSAGE) {
  return messageForCode(code, fallback)
}
