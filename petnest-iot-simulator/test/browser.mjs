// Optional browser acceptance. Pass PLAYWRIGHT_CORE_PATH and EDGE_PATH from the local test environment.
import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { once } from 'node:events'
import { mkdir } from 'node:fs/promises'
import { join } from 'node:path'
import { loadConfig } from '../src/config.mjs'
import { createApp } from '../src/server.mjs'
import { createPetNest } from '../src/petnest.mjs'

const require = createRequire(import.meta.url)
const { chromium } = require(process.env.PLAYWRIGHT_CORE_PATH || 'playwright-core')
const config = await loadConfig({})
for (const device of config.devices) device.intervalMs = 1000
const { server } = createApp(config, createPetNest({}))
server.listen(0, '127.0.0.1')
await once(server, 'listening')
const url = 'http://127.0.0.1:' + server.address().port
const out = process.env.ROOM_SIM_ARTIFACTS || 'artifacts'
await mkdir(out, { recursive: true })
let browser
try {
  browser = await chromium.launch({ executablePath: process.env.EDGE_PATH, headless: true, args: ['--disable-background-networking', '--no-first-run'] })
  const p = await browser.newPage({ viewport: { width: 1366, height: 960 }, reducedMotion: 'reduce' })
  const errors = [], offsite = []
  p.on('pageerror', error => errors.push(error.message))
  p.on('request', request => { if (new URL(request.url()).origin !== url) offsite.push(request.url()) })
  p.setDefaultTimeout(9000)
  await p.goto(url)
  const button = name => p.getByRole('button', { name, exact: true })
  const room = id => p.getByRole('button', { name: new RegExp(id) })
  await room('A101').waitFor()
  assert(await button('启用发送').isDisabled())
  await button('全部启动').click()
  await p.getByRole('img', { name: /温度趋势图/ }).waitFor()
  await p.getByLabel('模拟场景').selectOption('highTemperature')
  await button('应用场景').click()
  await room('A101').getByText('30.5', { exact: true }).waitFor()
  assert(!await room('B201').getByText('30.5', { exact: true }).count())
  await p.getByText('湿度', { exact: true }).first().click()
  await p.getByRole('img', { name: /湿度趋势图/ }).waitFor()
  await p.screenshot({ path: join(out, 'desktop.png'), fullPage: true })
  await button('停止此设备').click()
  await button('启动此设备').waitFor()
  const results = async () => (await (await p.request.get(url + '/api/devices')).json()).devices
  const before = await results()
  await p.waitForFunction(async sampleAt => {
    const data = await (await fetch('/api/devices')).json()
    return data.devices[1].latest.sampleAt !== sampleAt
  }, before[1].latest.sampleAt)
  assert.equal((await results())[0].latest.sampleAt, before[0].latest.sampleAt)
  await p.getByText('手动采样', { exact: true }).click()
  await p.locator('#sample-temp').fill('0')
  await p.locator('#sample-hum').fill('0')
  await button('生成一组数据').click()
  await room('A101').getByText('0.0', { exact: true }).first().waitFor()
  await p.setViewportSize({ width: 390, height: 844 })
  assert(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await p.screenshot({ path: join(out, 'mobile.png'), fullPage: true })
  p.once('dialog', dialog => dialog.accept())
  await button('重置').click()
  await p.getByText('暂无采样记录', { exact: true }).waitFor()
  assert.deepEqual(offsite, [])
  assert.deepEqual(errors, [])
  console.log('PASS: Edge console, independent rooms, trend, stop, manual zero, mobile width, reset and no external requests.')
} finally {
  await browser?.close()
  await new Promise(resolve => server.close(resolve))
}
