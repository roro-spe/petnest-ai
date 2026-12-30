import { reactive } from 'vue'
import useUserStore from '@/store/modules/user'
import { getToken } from '@/utils/auth'

// 侧栏待办徽标：单例响应式状态，仅在侧栏内使用，失败静默为 0。
const navBadges = reactive({ booking: 0, devices: 0 })

const THROTTLE_MS = 60000
let lastRefreshAt = 0
let inflight = null

async function fetchTotal(path, token) {
  if (!token) return 0
  try {
    const response = await fetch(path, {
      headers: { Authorization: `Bearer ${token}` },
      cache: 'no-store'
    })
    if (!response.ok) return 0
    const data = await response.json()
    const total = Number(data && data.total)
    return Number.isFinite(total) && total > 0 ? total : 0
  } catch (error) {
    return 0
  }
}

function refreshNavBadges(options = {}) {
  const { force = false } = options || {}
  const userStore = useUserStore()
  const token = userStore.token || getToken()
  const permissions = Array.isArray(userStore.permissions) ? userStore.permissions : []
  if (!token) {
    navBadges.booking = 0
    navBadges.devices = 0
    return Promise.resolve(navBadges)
  }
  const now = Date.now()
  if (!force && now - lastRefreshAt < THROTTLE_MS) return Promise.resolve(navBadges)
  if (inflight) return inflight

  lastRefreshAt = now
  const canOrders = permissions.includes('staff:order:manage')
  const canAlerts = permissions.includes('staff:iot:manage')

  inflight = Promise.all([
    canOrders ? fetchTotal('/api/v1/staff/orders?status=RESERVED&page=1&size=1', token) : Promise.resolve(0),
    canAlerts ? fetchTotal('/api/v1/staff/alerts?state=OPEN&page=1&size=1', token) : Promise.resolve(0)
  ])
    .then(([booking, devices]) => {
      navBadges.booking = booking
      navBadges.devices = devices
      return navBadges
    })
    .catch(() => {
      navBadges.booking = 0
      navBadges.devices = 0
      return navBadges
    })
    .finally(() => {
      inflight = null
    })

  return inflight
}

function useNavBadges() {
  return { navBadges, refreshNavBadges }
}

export { navBadges, refreshNavBadges, THROTTLE_MS, useNavBadges }
export default useNavBadges
