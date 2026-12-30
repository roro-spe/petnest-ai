// Run with PETNEST_DEMO_URL, PETNEST_DEMO_TOKEN and one exclusive, bound demo device.
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { setTimeout as sleep } from 'node:timers/promises'
import { createApp } from '../src/server.mjs'
import { loadConfig } from '../src/config.mjs'
import { createPetNest } from '../src/petnest.mjs'

const ext = process.env.ROOM_SIM_TEST_EXTERNAL_ID
assert(ext, 'Provide the exclusive demo device external ID')
const origin = process.env.PETNEST_DEMO_URL
const token = process.env.PETNEST_DEMO_TOKEN
const config = await loadConfig({})
config.devices[0].externalId = ext
config.devices[0].intervalMs = 1000
const adapter = createPetNest()
const { server } = createApp(config, adapter)
server.listen(0, '127.0.0.1')
await once(server, 'listening')
const local = 'http://127.0.0.1:' + server.address().port
const headers = { Authorization: 'Bearer ' + token }
const devicePath = '/devices/room-a'
async function http(base, path, settings = {}) {
  const response = await fetch(base + path, { ...settings, signal: AbortSignal.timeout(6000), redirect: 'error' })
  assert(response.ok, `HTTP ${response.status} for ${path.split('?')[0]}`)
  return response.json()
}
const call = (path, data, method = 'POST') => http(local, '/api' + path, data === undefined ? {} : {
  method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data)
})
const petnest = path => http(origin, '/api/v1/staff' + path, { headers })
async function until(label, predicate, timeout = 11000) {
  const end = Date.now() + timeout
  while (Date.now() < end) {
    const value = await predicate()
    if (value) return value
    await sleep(350)
  }
  throw Error('Timed out: ' + label)
}
try {
  const device = (await petnest('/devices')).devices.find(item => item.externalId === ext)
  assert(device?.id)
  assert.equal((await call('/targets')).targets[0].enabled, false)
  await call('/targets/petnest/test', {})
  await call('/targets/petnest', { enabled: true, deviceIds: ['room-a'] }, 'PUT')
  const range = from => `from=${encodeURIComponent(from)}&to=${encodeURIComponent(new Date(Date.now() + 60000).toISOString())}`
  const alert = async (metric, state) => (await petnest(`/alerts?deviceId=${device.id}&state=${state}&size=50`)).items.some(item => item.metric === metric)
  async function scenario(mode) {
    await call(devicePath + '/scenario', { mode })
    return until(mode, async () => {
      const samples = (await call(devicePath + '/readings?limit=8')).readings.filter(sample =>
        sample.scenario === mode && sample.delivery.status === 'accepted')
      return samples.length >= 2 && samples.at(-1)
    })
  }
  await call(devicePath + '/start', {})
  const first = await scenario('highTemperature')
  assert.equal(first.temperature, 30.5)
  await until('temperature alarm open', () => alert('temperature', 'OPEN'))
  await scenario('recovery')
  await until('temperature alarm closed', async () => !(await alert('temperature', 'OPEN')))
  const humid = await scenario('highHumidity')
  assert.equal(humid.humidity, 85)
  await until('humidity alarm open', () => alert('humidity', 'OPEN'))
  await call(devicePath + '/scenario', { mode: 'fixed', temperature: 24, humidity: 55 })
  const recovered = await until('accepted fixed readings', async () => (await call(devicePath + '/readings?limit=8')).readings
    .filter(sample => sample.scenario === 'fixed' && sample.delivery.status === 'accepted').at(-1))
  assert.equal(recovered.humidity, 55)
  await until('humidity alarm closed', async () => !(await alert('humidity', 'OPEN')))
  await call(devicePath + '/stop', {})
  const count = (await call(devicePath + '/readings')).readings.length
  await until('PetNest detects stopped device as offline', async () => (await petnest('/devices')).devices.find(item => item.id === device.id)?.status === 'OFFLINE', 15000)
  assert.equal((await call(devicePath + '/readings')).readings.length, count)
  const history = await petnest(`/devices/${device.id}/trend?metric=temperature&${range(first.sampleAt.slice(0, 19) + 'Z')}`)
  assert(history.points.some(row => row.value === 30.5 && row.source === 'SIMULATED'))
  await call(devicePath + '/start', {})
  await until('PetNest sees fresh Redis value and online device', async () => {
    const current = (await petnest('/devices')).devices.find(item => item.id === device.id)
    return current?.status === 'ONLINE' && current.latest?.temperature?.value === 24 && current.latest?.humidity?.value === 55
  })
  const latest = (await call(devicePath + '/readings?limit=5')).readings.filter(sample => sample.delivery.status === 'accepted').at(-1)
  assert(latest)
  const replay = await adapter.send({
    source: 'SIMULATED', deviceId: ext, eventId: latest.delivery.metrics.find(row => row.metric === 'temperature').eventId,
    metric: 'temperature', value: 24, unit: 'C', sampleAt: latest.sampleAt
  })
  assert.equal(replay.status, 'duplicate')
  console.log('PASS: PetNest demo accepted both metrics; history, high-temperature and high-humidity alerts, recovery, offline/online and duplicate replay verified.')
} finally {
  await new Promise(resolve => server.close(resolve))
}
