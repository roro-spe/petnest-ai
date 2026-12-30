import { test } from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { loadConfig } from '../src/config.mjs'
import { createApp } from '../src/server.mjs'
import { createPetNest } from '../src/petnest.mjs'

test('HTTP serves the console, validates requests and controls devices', async t => {
  const { server } = createApp(await loadConfig({}), createPetNest({}))
  server.listen(0, '127.0.0.1')
  t.after(() => new Promise(resolve => server.close(resolve)))
  await once(server, 'listening')
  const url = 'http://127.0.0.1:' + server.address().port
  const call = (path, data, options = {}) => fetch(url + path, {
    ...options, method: options.method ?? (data === undefined ? 'GET' : 'POST'),
    headers: { ...(data === undefined ? {} : { 'Content-Type': 'application/json' }), ...options.headers },
    body: data === undefined ? undefined : JSON.stringify(data)
  })
  const index = await call('/')
  assert.equal(index.status, 200)
  assert.match(await index.text(), /房间设备模拟器/)
  assert.match(index.headers.get('content-security-policy'), /frame-ancestors 'none'/)
  assert.equal((await call('/api/devices')).status, 200)
  assert.equal((await call('/api/devices/room-a/start', {}, { headers: { Origin: 'https://example.test' } })).status, 403)
  assert.equal((await call('/api/devices/room-a/start', {}, { headers: { 'Content-Type': 'text/plain' } })).status, 415)
  assert.equal((await call('/api/devices/room-a/start', { filler: 'x'.repeat(8200) })).status, 413)
  assert.equal((await call('/api/devices/other/start', {})).status, 404)
  assert.equal((await call('/api/devices/room-a/start', {})).status, 200)
  assert.equal((await call('/api/devices/room-a/readings?limit=2').then(r => r.json())).readings.length, 1)
  assert.equal((await call('/api/devices/room-a/stop', {})).status, 200)
  assert.equal((await call('/api/devices/room-a/readings', { temperature: 24, humidity: 55 })).status, 201)
  assert.equal((await call('/api/devices/room-a/interval', { intervalMs: 1000 }, { method: 'PUT' })).status, 200)
  assert.equal((await call('/api/targets/petnest', { enabled: true, deviceIds: ['room-a'] }, { method: 'PUT' })).status, 409)
  assert.equal((await call('/api/reset', {})).status, 200)
  assert.equal((await call('/api/devices/room-a/readings').then(r => r.json())).readings.length, 0)
})

test('PetNest rejects non-demo, validates exclusive setup, matches acknowledgements and handles uncertain responses', async () => {
  const calls = [], origin = 'http://127.0.0.1:8001'
  let demo = false, scenario = 'normal', outcome = 'accepted'
  const json = (body, status = 200) => new Response(JSON.stringify(body), { status })
  const adapter = createPetNest({ PETNEST_DEMO_URL: origin, PETNEST_DEMO_TOKEN: 'test-session' }, async (url, options) => {
    calls.push({ url, options })
    if (url.endsWith('/health')) return json({ demo, service: 'petnest', status: 'UP' })
    if (url.endsWith('/devices')) return json({ mode: 'demo', devices: [{ externalId: 'fixture', source: 'SIMULATED', enabled: true, binding: {}, scenario }] })
    const event = JSON.parse(options.body)
    if (outcome === 'rejected') return json({}, 409)
    if (outcome === 'unknown') return json({}, 503)
    return json({ accepted: true, duplicate: outcome === 'duplicate', eventId: outcome === 'wrongId' ? 'unmatched' : event.eventId, externalId: event.deviceId, metric: event.metric })
  })
  await assert.rejects(adapter.check(['fixture']), { code: 'TARGET_NOT_DEMO' })
  assert.equal(calls.length, 1)
  assert.equal(calls[0].options.headers.Authorization, undefined)
  demo = true
  await assert.rejects(adapter.check(['fixture']), { code: 'TARGET_DEVICE_NOT_READY' })
  scenario = 'stopReporting'
  assert.deepEqual(await adapter.check(['fixture']), { ready: true, checkedCount: 1 })
  const event = { deviceId: 'fixture', eventId: 'event-1', metric: 'humidity' }
  for (const [provided, expected] of [['accepted', 'accepted'], ['duplicate', 'duplicate'], ['wrongId', 'unknown'],
    ['unknown', 'unknown'], ['rejected', 'rejected']]) {
    outcome = provided
    assert.equal((await adapter.send(event)).status, expected)
  }
  assert.equal(calls.at(-1).options.redirect, 'error')
  assert.throws(() => createPetNest({ PETNEST_DEMO_URL: 'http://example.test' }))
})
