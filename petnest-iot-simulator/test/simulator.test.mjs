import { test } from 'node:test'
import assert from 'node:assert/strict'
import { setImmediate as settle } from 'node:timers/promises'
import { loadConfig, validateConfig } from '../src/config.mjs'
import { createSimulator } from '../src/simulator.mjs'

const original = await loadConfig({})
const config = { ...original, historyLimit: 20 }
const off = { configured: false, origin: null, send: () => { throw Error('unexpected delivery') } }
function harness(adapter = off) {
  let instant = Date.parse('2026-12-30T08:00:00Z'), lastId = 0
  const timers = new Map()
  const sim = createSimulator(config, adapter, {
    now: () => instant,
    schedule: (callback, delay) => { timers.set(++lastId, { callback, at: instant + delay }); return lastId },
    cancel: id => timers.delete(id)
  })
  return { sim, advance(ms) {
    const end = instant + ms
    for (;;) {
      const next = [...timers].sort((a, b) => a[1].at - b[1].at)[0]
      if (!next || next[1].at > end) break
      instant = next[1].at
      timers.delete(next[0])
      next[1].callback()
    }
    instant = end
  } }
}
const a = 'room-a', b = 'room-b'
const last = (sim, id = a) => sim.readings(id, 1)[0]

test('two rooms generate independent bounded readings, with no external sends by default', () => {
  let sent = 0
  const { sim, advance } = harness({ configured: true, check: async () => {}, send: () => sent++ })
  assert.equal(sim.state().target.enabled, false)
  sim.control([a, b], 'start')
  sim.control([a], 'start')
  advance(95_000)
  for (const id of [a, b]) {
    const points = sim.readings(id, 20)
    assert.equal(points.length, 20)
    assert(points.every(r => r.temperature >= 23 && r.temperature <= 25 && r.humidity >= 50 && r.humidity <= 60))
    assert(new Set(points.map(r => r.temperature)).size > 1)
    assert(new Set(points.map(r => r.humidity)).size > 1)
    assert(points.every(r => r.source === 'SIMULATED' && r.deviceId === id && r.delivery.status === 'local'))
  }
  advance(30000)
  assert.equal(sim.readings(a, 100).length, 20)
  assert.equal(sent, 0)
})

test('fixed, high, humid and recovery values take effect on the next tick', () => {
  const { sim, advance } = harness()
  sim.control([a,b], 'start')
  const previous = last(sim)
  for (const [mode, temperature, humidity] of [['fixed', 26.5, 62], ['highTemperature', 30.5, 55],
    ['highHumidity', 24, 85], ['recovery', 24, 55]]) {
    sim.scenario(a, { mode, temperature, humidity })
    if (mode === 'fixed') assert.equal(last(sim), previous)
    advance(15000)
    assert(sim.readings(a, 3).every(r => r.temperature === temperature && r.humidity === humidity))
    assert.equal(last(sim, b).scenario, 'normal')
  }
})

test('stop preserves last sample, other device continues and restart never backfills', () => {
  const { sim, advance } = harness()
  sim.control([a,b], 'start')
  const stopped = last(sim), other = last(sim, b)
  sim.control([a], 'stop')
  advance(15000)
  assert.equal(last(sim), stopped)
  assert.notEqual(last(sim, b), other)
  sim.control([a], 'start')
  assert.equal(sim.readings(a, 10).length, 2)
  assert.notEqual(last(sim).sampleAt, stopped.sampleAt)
})

test('interval, manual zero, input validation and reset', () => {
  const { sim, advance } = harness()
  assert.throws(() => sim.control([a,'missing'], 'start'), { code: 'DEVICE_NOT_FOUND' })
  assert.equal(sim.state().devices[0].running, false)
  assert.throws(() => sim.inject(a, { temperature: 24, humidity: 101 }), { code: 'INVALID_INPUT' })
  assert.throws(() => sim.changeInterval(a, 999), { code: 'INVALID_INPUT' })
  assert.throws(() => sim.scenario(a, { mode: 'constructor' }), { code: 'INVALID_INPUT' })
  const manual = sim.inject(a, { temperature: 0, humidity: 0 })
  assert.equal(manual.temperature, 0)
  assert.equal(manual.humidity, 0)
  sim.control([a], 'start')
  sim.changeInterval(a, 1000)
  advance(3000)
  assert.equal(sim.readings(a, 10).length, 5)
  sim.reset()
  advance(10000)
  assert.deepEqual(sim.readings(a, 10), [])
  assert.equal(sim.state().devices[0].intervalMs, 5000)
})

test('no pending queue on a slow target, matching per-metric results and auth failure stop sending', async () => {
  let failedAuth = false
  const pending = [], checked = [], sent = []
  const { sim, advance } = harness({ configured: true, origin: 'http://127.0.0.1:9000',
    check: async ids => checked.push(ids),
    send: event => {
      sent.push(event)
      if (failedAuth) return { status: 'rejected', http: 401 }
      return new Promise(resolve => pending.push(resolve))
    }
  })
  await sim.enableTarget([a])
  sim.control([a,b], 'start')
  await settle()
  assert.deepEqual(checked, [['sim-room-a']])
  assert.equal(sent.length, 2)
  assert.notEqual(sent[0].eventId, sent[1].eventId)
  assert.equal(sent[0].sampleAt, sent[1].sampleAt)
  assert.deepEqual(sent.map(e => [e.metric, e.unit]), [['temperature', 'C'], ['humidity', '%']])
  advance(15000)
  assert.equal(last(sim).delivery.status, 'busy')
  assert.equal(last(sim,b).delivery.status, 'local')
  pending[0]({ status: 'accepted' })
  pending[1]({ status: 'unknown' })
  await settle()
  assert.equal(sim.state().devices[0].lastDelivery.status, 'partial')
  failedAuth = true
  advance(5000)
  await settle()
  assert.equal(sim.state().target.enabled, false)
  advance(5000)
  await settle()
  assert.equal(sent.length, 4)
})

test('settings reject duplicate external IDs and history is reproducible across resets', () => {
  assert.throws(() => validateConfig({ devices: [config.devices[0], { ...config.devices[1], externalId: config.devices[0].externalId }] }))
  const { sim, advance } = harness()
  sim.control([a], 'start')
  advance(15000)
  const values = () => sim.readings(a, 10).map(({ temperature, humidity }) => [temperature, humidity])
  const before = values()
  sim.reset()
  sim.control([a], 'start')
  advance(15000)
  assert.deepEqual(values(), before)
})
