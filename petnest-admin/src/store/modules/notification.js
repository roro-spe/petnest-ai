import { getToken } from '@/utils/auth'

// 员工站内通知未读数：顶部入口、通知页与工作台共用，请求失败时保留上一次数值。
const useStaffNotificationStore = defineStore('staffNotification', {
  state: () => ({ unread: 0 }),
  actions: {
    setUnread(count) {
      const value = Number(count)
      this.unread = Number.isFinite(value) && value > 0 ? value : 0
    },
    async refresh(token) {
      const auth = token || getToken()
      if (!auth) {
        this.unread = 0
        return 0
      }
      try {
        const response = await fetch('/api/v1/staff/notifications/unread-count', {
          headers: { Authorization: 'Bearer ' + auth },
          cache: 'no-store'
        })
        if (!response.ok) return this.unread
        const data = await response.json()
        this.setUnread(data && data.unread)
      } catch {
        // 轮询失败静默保留旧值。
      }
      return this.unread
    }
  }
})

export default useStaffNotificationStore
