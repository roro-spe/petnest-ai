import { randomUUID } from 'node:crypto'
import { interval, invalid, problem, readings } from './config.mjs'

const presets = {
  highTemperature: { temperature: 30.5, humidity: 55 },
  highHumidity: { temperature: 24, humidity: 85 },
  recovery: { temperature: 24, humidity: 55 }
}
const metrics = [['temperature', 'C'], ['humidity', '%']]
const confirmed = result => ['accepted', 'duplicate'].includes(result.status)

function random(device) {
  let seed = device.randomState
  seed ^= seed << 13
  seed ^= seed >>> 17
  seed ^= seed << 5
  device.randomState = seed >>> 0
  return device.randomState / 4294967296
}

function values(device) {
  if (device.scenario === 'fixed') return device.fixed
  if (Object.hasOwn(presets, device.scenario)) return presets[device.scenario]
  const { temperature, humidity } = device.normal
  const smooth = (value, center, step) => Math.round((value * 0.74 + center * 0.26 + (random(device) * 2 - 1) * step) * 100) / 100
  return (device.normal = { temperature: smooth(temperature, 24, 0.25), humidity: smooth(humidity, 55, 1.2) })
}

function summary(results) {
  if (results.every(confirmed)) return results.every(row => row.status === 'duplicate') ? 'duplicate' : 'accepted'
  if (results.some(confirmed)) return 'partial'
  if (results.some(row => row.status === 'unknown')) return 'unknown'
  return 'rejected'
}

export function createSimulator(config, adapter, { now = Date.now, schedule = setTimeout, cancel = clearTimeout } = {}) {
  const bootId = randomUUID()
  let sequence = 0, targetVersion = 0
  let targetDevices = new Set()
  let targetNote = null
  const devices = new Map(config.devices.map(settings => [settings.id, {
    settings, running: false, timer: null, inFlight: null, readings: [], latest: null,
    lastDelivery: null, scenario: 'normal', fixed: null, intervalMs: settings.intervalMs,
    randomState: settings.seed, normal: { temperature: 24, humidity: 55 }
  }]))
  function deviceFor(id) {
    const device = devices.get(id)
    if (!device) throw problem(404, 'DEVICE_NOT_FOUND', '找不到指定设备。')
    return device
  }
  function view(device) {
    return { ...device.settings, intervalMs: device.intervalMs, running: device.running,
      scenario: device.scenario, fixed: device.fixed, latest: device.latest, lastDelivery: device.lastDelivery,
      targetEnabled: targetDevices.has(device.settings.id) }
  }
  const target = () => ({
    id: 'petnest', configured: adapter.configured, origin: adapter.origin, enabled: targetDevices.size > 0,
    deviceIds: [...targetDevices], note: targetNote
  })
  const state = () => ({ mode: 'simulation', devices: [...devices.values()].map(view), target: target(), historyLimit: config.historyLimit })

  function disableTarget(note = null) {
    targetVersion++
    targetDevices = new Set()
    targetNote = note
  }
  function selected(ids) {
    if (!Array.isArray(ids) || !ids.length || new Set(ids).size !== ids.length) throw invalid('请指定一组不重复的设备。')
    return ids.map(deviceFor)
  }
  async function enableTarget(deviceIds) {
    const devicesToSend = selected(deviceIds)
    const version = ++targetVersion
    await adapter.check(devicesToSend.map(device => device.settings.externalId))
    if (targetVersion !== version) throw problem(409, 'TARGET_CHANGED', '连接设置已变化，请重新确认。')
    targetDevices = new Set(deviceIds)
    targetNote = null
    return target()
  }

  function emit(device, input, scenario = device.scenario) {
    const sample = { id: `${bootId}-${++sequence}`, deviceId: device.settings.id,
      sampleAt: new Date(now()).toISOString(), source: 'SIMULATED', scenario, ...input,
      delivery: { status: 'local', metrics: [] } }
    device.latest = sample
    device.readings.push(sample)
    if (device.readings.length > config.historyLimit) device.readings.shift()
    if (!targetDevices.has(device.settings.id)) return sample
    if (device.inFlight) {
      sample.delivery.status = 'busy'
      return sample
    }
    const reservation = {}
    const version = targetVersion
    device.inFlight = reservation
    const events = metrics.map(([metric, unit]) => ({
      source: 'SIMULATED', deviceId: device.settings.externalId, eventId: `${sample.id}-${metric}`,
      metric, value: sample[metric], unit, sampleAt: sample.sampleAt
    }))
    sample.delivery = { status: 'sending', metrics: events.map(event => ({ metric: event.metric, eventId: event.eventId, status: 'sending' })) }
    device.lastDelivery = { sampleAt: sample.sampleAt, ...sample.delivery }
    void Promise.all(events.map(async event => ({ metric: event.metric, eventId: event.eventId,
      ...await Promise.resolve().then(() => adapter.send(event)).catch(() => ({ status: 'unknown' })) }))
    ).then(results => {
      sample.delivery = { status: summary(results), metrics: results, completedAt: new Date(now()).toISOString() }
      if (device.inFlight === reservation) {
        device.inFlight = null
        if (version === targetVersion) {
          device.lastDelivery = { sampleAt: sample.sampleAt, ...sample.delivery }
          if (results.some(result => [401, 403].includes(result.http))) disableTarget('PetNest 会话失效或权限不足，已暂停外发。')
        }
      }
    })
    return sample
  }

  function scheduleTick(device) {
    device.timer = schedule(() => {
      device.timer = null
      if (!device.running) return
      emit(device, values(device))
      scheduleTick(device)
    }, device.intervalMs)
    device.timer?.unref?.()
  }
  function stopDevice(device) {
    device.running = false
    if (device.timer !== null) cancel(device.timer)
    device.timer = null
  }
  function startDevice(device) {
    if (device.running) return
    device.running = true
    emit(device, values(device))
    scheduleTick(device)
  }
  function reset() {
    disableTarget()
    for (const device of devices.values()) {
      stopDevice(device)
      Object.assign(device, { latest: null, lastDelivery: null, scenario: 'normal', fixed: null, readings: [],
        intervalMs: device.settings.intervalMs, randomState: device.settings.seed, normal: { temperature: 24, humidity: 55 } })
    }
    return state()
  }
  function control(ids, action) {
    if (!['start', 'stop'].includes(action)) throw invalid('操作须为 start 或 stop。')
    const group = selected(ids)
    group.forEach(action === 'start' ? startDevice : stopDevice)
    return group.map(view)
  }
  function scenario(id, input) {
    const device = deviceFor(id), mode = input.mode
    if (!['normal', 'fixed', ...Object.keys(presets)].includes(mode)) throw invalid('不支持该模拟场景。')
    device.fixed = mode === 'fixed' ? readings(input) : null
    device.scenario = mode
    return view(device)
  }
  function changeInterval(id, value) {
    const device = deviceFor(id)
    device.intervalMs = interval(value)
    if (device.running) {
      cancel(device.timer)
      scheduleTick(device)
    }
    return view(device)
  }
  return {
    state, target, reset, control, scenario, changeInterval, enableTarget,
    disableTarget: () => { disableTarget(); return target() },
    checkTarget: () => adapter.check(),
    readings: (id, limit) => deviceFor(id).readings.slice(-limit),
    inject: (id, input) => emit(deviceFor(id), readings(input), 'manual')
  }
}
