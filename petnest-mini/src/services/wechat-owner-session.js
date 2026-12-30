/**
 * 微信小程序会话。
 * 令牌与身份通过 uni.storage 持久化，App 启动时静默恢复；401 由统一请求层清除会话。
 */
import { request } from './api.js'
import { createDemoOwnerSession } from './demo-owner-session.js'
import { persistLocal, clearLocal, readLocal } from './store.js'

export function createWechatOwnerSession() {
  const local = readLocal()
  let token = local.token

  function wxLogin() {
    return new Promise((resolve, reject) => uni.login({
      provider: 'weixin',
      success: result => result.code ? resolve(result.code) : reject(new Error('微信登录失败，请重试')),
      fail: () => reject(new Error('微信登录失败，请重试'))
    }))
  }

  async function loginDemo() {
    const demo = createDemoOwnerSession()
    const identity = await demo.login('user', 'user123')
    token = demo.getToken()
    return identity
  }

  async function login(phoneCode) {
    if (!phoneCode) throw new Error('请先同意手机号授权')
    const code = await wxLogin()
    const result = await request('/auth/owner/wechat', {
      method: 'POST',
      data: { code, phoneCode },
      skipAuthRedirect: true
    })
    if (result.statusCode !== 200) {
      throw new Error(result.statusCode === 401 ? '微信身份未注册，请联系门店' : '微信登录暂不可用，请稍后重试')
    }
    token = result.data.token
    // 显式携带刚签发的新令牌；此时 store.token 尚未写入，不能经 store 中转。
    const identity = await request('/auth/me', { token: result.data.token, skipAuthRedirect: true })
    if (identity.statusCode !== 200) {
      clearLocal()
      token = ''
      throw new Error('无法读取账号资料')
    }
    persistLocal(token, identity.data)
    return identity.data
  }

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

  function authenticatedRequest(path, options = {}) {
    return request(path, { ...options, token })
  }

  return { login, loginDemo, logout, authenticatedRequest, getToken: () => token }
}
