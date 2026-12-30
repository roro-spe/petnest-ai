import { problem } from './config.mjs'

function targetOrigin(raw, composeMode) {
  let url
  try { url = new URL(raw) } catch { throw Error('PETNEST_DEMO_URL 须为合法的 HTTP 或 HTTPS 根地址。') }
  const loopback = ['localhost', '[::1]'].includes(url.hostname) || /^127\.\d+\.\d+\.\d+$/.test(url.hostname)
  const composeServer = composeMode && ['http://server:8080', 'http://server:8080/'].includes(raw)
  if (!(url.protocol === 'https:' || (url.protocol === 'http:' && loopback) || composeServer)
      || url.username || url.password || url.pathname !== '/' || url.search || url.hash) {
    throw Error('PetNest 目标须为根地址。非本机目标须使用 HTTPS，地址中不能包含凭据。')
  }
  return url.origin
}

export function createPetNest(env = process.env, fetcher = fetch) {
  const configured = Boolean(env.PETNEST_DEMO_URL && env.PETNEST_DEMO_TOKEN?.trim())
  const origin = env.PETNEST_DEMO_URL ? targetOrigin(env.PETNEST_DEMO_URL, env.ROOM_SIM_COMPOSE === 'true') : null
  const token = env.PETNEST_DEMO_TOKEN?.trim()

  async function request(path, body, authorize = true) {
    const headers = { Accept: 'application/json' }
    if (authorize) headers.Authorization = `Bearer ${token}`
    if (body) headers['Content-Type'] = 'application/json'
    const response = await fetcher(origin + '/api/v1' + path, {
      method: body ? 'POST' : 'GET', headers, body: body ? JSON.stringify(body) : undefined,
      redirect: 'error', signal: AbortSignal.timeout(2500)
    })
    if (!response.ok) {
      await response.body?.cancel().catch(() => {})
      return { http: response.status }
    }
    return { http: response.status, payload: await response.json() }
  }

  async function check(externalIds = []) {
    if (!configured) throw problem(409, 'TARGET_NOT_CONFIGURED', '请先配置 PetNest demo 地址和测试员工会话。')
    let health, listing
    try {
      health = await request('/health', undefined, false)
      if (health.payload?.service === 'petnest' && health.payload.demo === true && health.payload.status === 'UP') {
        listing = await request('/staff/devices')
      }
    } catch { throw problem(502, 'TARGET_UNREACHABLE', '无法确认 PetNest demo 连接，请检查地址、网络和服务。') }
    if (!listing) throw problem(409, 'TARGET_NOT_DEMO', '目标未确认是 PetNest demo，无法启用发送。')
    if ([401, 403].includes(listing.http)) throw problem(409, 'TARGET_AUTH', '测试会话无效或缺少设备管理权限。')
    if (listing.payload?.mode !== 'demo' || !Array.isArray(listing.payload.devices)) {
      throw problem(502, 'TARGET_RESPONSE', 'PetNest demo 未返回可核对的设备清单。')
    }
    for (const id of externalIds) {
      const device = listing.payload.devices.find(item => item.externalId === id)
      if (!device || device.source !== 'SIMULATED' || !device.enabled || !device.binding || device.scenario !== 'stopReporting') {
        throw problem(409, 'TARGET_DEVICE_NOT_READY', `设备 ${id} 须是已绑定、启用且内置停报的专用模拟设备。`)
      }
    }
    return { ready: true, checkedCount: externalIds.length }
  }

  async function send(event) {
    try {
      const { http, payload } = await request('/staff/demo/telemetry', event)
      if (http >= 500) return { status: 'unknown', http }
      if (http >= 400) return { status: 'rejected', http }
      if (payload?.accepted !== true || payload.eventId !== event.eventId
          || payload.externalId !== event.deviceId || payload.metric !== event.metric
          || typeof payload.duplicate !== 'boolean') return { status: 'unknown', http }
      return { status: payload.duplicate ? 'duplicate' : 'accepted', http }
    } catch { return { status: 'unknown' } }
  }

  return { configured, origin, check, send }
}
