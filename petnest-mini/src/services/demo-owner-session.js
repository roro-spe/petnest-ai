/**
 * H5 演示账号会话。
 * 令牌与身份通过 uni.storage 持久化，App 启动时静默恢复；401 由统一请求层清除会话。
 */
import { request } from './api.js'
import { persistLocal, clearLocal, readLocal } from './store.js'

export function createDemoOwnerSession() {
  const local = readLocal()
  let token = local.token

  async function logout() {
    if (token) {
      try {
        await request('/auth/logout', { method: 'POST', skipAuthRedirect: true })
      } catch {
        /* 登出接口失败不阻断本地清理 */
      }
    }
    clearLocal()
    token = ''
  }

  async function login(username, password) {
    // 如果上一轮读取资料失败，先撤销残留会话再签发新会话。
    await logout()
    const result = await request('/auth/demo/owner', {
      method: 'POST',
      data: { username, password },
      skipAuthRedirect: true
    })
    if (result.statusCode !== 200) {
      throw new Error(result.statusCode === 401 ? '演示账号或密码错误' : '登录服务不可用')
    }
    token = result.data.token
    // 显式携带刚签发的新令牌；此时 store.token 尚未写入，不能经 store 中转。
    const identity = await request('/auth/me', { token: result.data.token, skipAuthRedirect: true })
    if (identity.statusCode !== 200) {
      clearLocal()
      throw new Error('无法读取账号资料')
    }
    persistLocal(token, identity.data)
    return identity.data
  }

  function authenticatedRequest(path, options = {}) {
    return request(path, { ...options, token })
  }

  return { login, logout, authenticatedRequest, getToken: () => token }
}
