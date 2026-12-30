/**
 * 平台会话单例：H5 走演示账号，微信小程序支持演示账号和微信授权。
 * 页面与组件统一从这里取 session，保证令牌闭包全局唯一。
 */
// #ifdef H5
import { createDemoOwnerSession } from './demo-owner-session.js'
export const session = createDemoOwnerSession()
// #endif

// #ifdef MP-WEIXIN
import { createWechatOwnerSession } from './wechat-owner-session.js'
export const session = createWechatOwnerSession()
// #endif
