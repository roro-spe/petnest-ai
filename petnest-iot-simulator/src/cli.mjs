import { loadConfig } from './config.mjs'

async function main() {
  const [command, ...ids] = process.argv.slice(2)
  if (!command || ['help', '--help'].includes(command)) {
    console.log('命令：npm run control -- status | start [设备ID …] | stop [设备ID …] | reset')
    return
  }
  if (!['status', 'start', 'stop', 'reset'].includes(command) || (['status', 'reset'].includes(command) && ids.length)) {
    throw Error('参数无效。使用 npm run control -- help 查看帮助。')
  }
  const { port } = await loadConfig()
  const base = 'http://127.0.0.1:' + port
  async function call(path, body) {
    const response = await fetch(base + path, {
      method: body ? 'POST' : 'GET',
      headers: body ? { 'Content-Type': 'application/json' } : {},
      body: body ? JSON.stringify(body) : undefined,
      signal: AbortSignal.timeout(5000)
    })
    const result = await response.json()
    if (!response.ok) throw Error(result.message ?? `HTTP ${response.status}`)
    return result
  }
  let result
  if (command === 'status') result = await call('/api/devices')
  else if (command === 'reset') result = await call('/api/reset', {})
  else result = await call('/api/control', {
    action: command, deviceIds: ids.length ? ids : (await call('/api/devices')).devices.map(device => device.id)
  })
  console.log(JSON.stringify(result, null, 2))
}
main().catch(error => {
  console.error(error.cause?.code === 'ECONNREFUSED' ? '模拟器未运行。请先启动 npm start。' : error.message)
  process.exitCode = 1
})
