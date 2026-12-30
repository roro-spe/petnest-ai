import { createServer } from 'node:http'
import { readFile } from 'node:fs/promises'
import { pathToFileURL } from 'node:url'
import { integer, invalid, isObject, loadConfig, problem, RequestError } from './config.mjs'
import { createSimulator } from './simulator.mjs'
import { createPetNest } from './petnest.mjs'

const assets = {
  '/': ['index.html', 'text/html; charset=utf-8'],
  '/style.css': ['style.css', 'text/css; charset=utf-8'],
  '/app.js': ['app.js', 'text/javascript; charset=utf-8'],
  '/mark.svg': ['mark.svg', 'image/svg+xml']
}
const publicFiles = new Map(await Promise.all(Object.entries(assets).map(async ([path, [name, type]]) =>
  [path, { bytes: await readFile(new URL('../public/' + name, import.meta.url)), type }])))

function json(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' })
  response.end(JSON.stringify(body))
}

async function body(request) {
  if (request.headers['content-type']?.split(';')[0].trim().toLowerCase() !== 'application/json') {
    throw problem(415, 'UNSUPPORTED_MEDIA_TYPE', '请求必须是 application/json。')
  }
  const chunks = []
  let size = 0
  for await (const chunk of request.iterator({ destroyOnReturn: false })) {
    size += chunk.length
    if (size > 8192) {
      request.resume()
      throw problem(413, 'BODY_TOO_LARGE', '请求体超过 8 KB。')
    }
    chunks.push(chunk)
  }
  let input
  try { input = JSON.parse(Buffer.concat(chunks).toString('utf8')) }
  catch { throw problem(400, 'INVALID_JSON', '无法读取 JSON 请求。') }
  if (!isObject(input)) throw invalid('JSON 请求须为对象。')
  return input
}

export function createApp(config, adapter = createPetNest(), publicPort) {
  const sim = createSimulator(config, adapter)
  const server = createServer(async (request, response) => {
    response.setHeader('Cache-Control', 'no-store')
    response.setHeader('X-Content-Type-Options', 'nosniff')
    response.setHeader('Referrer-Policy', 'no-referrer')
    response.setHeader('Content-Security-Policy', "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")
    try {
      const port = server.address().port
      const host = request.headers.host
      const allowedHosts = [port, publicPort].filter(p => p !== undefined).flatMap(p => p === 80
        ? ['127.0.0.1', 'localhost', '127.0.0.1:80', 'localhost:80']
        : [`127.0.0.1:${p}`, `localhost:${p}`])
      if (!allowedHosts.includes(host)) {
        throw problem(403, 'ORIGIN_FORBIDDEN', '仅接受本机同源请求。')
      }
      const origin = new URL(`http://${host}`).origin
      if (request.headers.origin && request.headers.origin !== origin) {
        throw problem(403, 'ORIGIN_FORBIDDEN', '仅接受本机同源请求。')
      }
      const url = new URL(request.url, `http://${host}`)
      if (url.origin !== origin) throw problem(403, 'ORIGIN_FORBIDDEN', '仅接受本机同源请求。')
      const { pathname: path, searchParams } = url
      const method = request.method
      const match = /^\/api\/devices\/([A-Za-z0-9._-]+)\/(readings|scenario|start|stop|interval)$/.exec(path)
      const [, id, action] = match ?? []
      if (method === 'GET') {
        const asset = publicFiles.get(path)
        if (asset) {
          response.writeHead(200, { 'Content-Type': asset.type })
          response.end(asset.bytes)
          return
        }
        if (path === '/api/devices') return json(response, 200, sim.state())
        if (path === '/api/targets') return json(response, 200, { targets: [sim.target()] })
        if (action === 'readings') {
          const limit = integer(Number(searchParams.get('limit') ?? config.historyLimit), 1, config.historyLimit, '返回条数')
          return json(response, 200, { readings: sim.readings(id, limit) })
        }
      }
      if (method === 'POST' || method === 'PUT') {
        const input = await body(request)
        if (method === 'PUT') {
          if (path === '/api/targets/petnest') {
            if (input.enabled === false) return json(response, 200, sim.disableTarget())
            if (input.enabled !== true) throw invalid('请指定 enabled 为 true 或 false。')
            return json(response, 200, await sim.enableTarget(input.deviceIds))
          }
          if (action === 'interval') return json(response, 200, sim.changeInterval(id, input.intervalMs))
        } else {
          if (path === '/api/reset') return json(response, 200, sim.reset())
          if (path === '/api/control') return json(response, 200, { devices: sim.control(input.deviceIds, input.action) })
          if (path === '/api/targets/petnest/test') return json(response, 200, await sim.checkTarget())
          if (action === 'start' || action === 'stop') return json(response, 200, sim.control([id], action)[0])
          if (action === 'scenario') return json(response, 200, sim.scenario(id, input))
          if (action === 'readings') return json(response, 201, sim.inject(id, input))
        }
      }
      throw problem(404, 'NOT_FOUND', '找不到该页面或接口。')
    } catch (error) {
      if (response.destroyed) return
      if (error instanceof RequestError) return json(response, error.status, { code: error.code, message: error.message })
      return json(response, 500, { code: 'INTERNAL_ERROR', message: '操作失败，请检查本机服务。' })
    }
  })
  server.on('close', () => sim.reset())
  return { server, sim }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const config = await loadConfig()
    const composeMode = process.env.ROOM_SIM_COMPOSE === 'true'
    const publicPort = composeMode
      ? integer(Number(process.env.ROOM_SIM_PUBLIC_PORT ?? config.port), 1, 65535, '宿主机端口')
      : config.port
    const { server } = createApp(config, createPetNest(), composeMode ? publicPort : undefined)
    server.once('error', error => { console.error('启动失败：' + (error.code ?? error.message)); process.exitCode = 1 })
    server.listen(config.port, composeMode ? '0.0.0.0' : '127.0.0.1',
      () => console.log(`房间设备模拟器已启动：http://127.0.0.1:${publicPort}`))
    for (const signal of ['SIGINT', 'SIGTERM']) process.once(signal, () => server.close())
  } catch (error) {
    console.error('启动失败：' + error.message)
    process.exitCode = 1
  }
}
