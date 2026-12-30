import { createReadStream } from 'node:fs'
import { stat } from 'node:fs/promises'
import { createServer, request } from 'node:http'
import { extname, resolve, sep } from 'node:path'

const [adminRoot, ownerRoot, backend] = process.argv.slice(2)
const types = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.png': 'image/png', '.svg': 'image/svg+xml', '.ico': 'image/x-icon', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.gif': 'image/gif', '.woff': 'font/woff', '.woff2': 'font/woff2' }

for (const [port, directory] of [[28083, adminRoot], [28084, ownerRoot]]) {
  const root = resolve(directory)
  createServer(async (req, res) => {
    const path = new URL(req.url, 'http://127.0.0.1').pathname
    if (path.startsWith('/api/')) {
      const proxy = request({ hostname: '127.0.0.1', port: backend, path: req.url, method: req.method, headers: req.headers },
        upstream => { res.writeHead(upstream.statusCode, upstream.headers); upstream.pipe(res) })
      proxy.on('error', () => { res.writeHead(502); res.end() })
      req.pipe(proxy)
      return
    }
    let file = resolve(root, '.' + (path === '/' ? '/index.html' : path))
    if (!file.startsWith(root + sep)) { res.writeHead(404); res.end(); return }
    try {
      if (!(await stat(file)).isFile()) throw new Error()
    } catch {
      // 与 docker/nginx-demo.conf 的 try_files 保持一致：非文件路径交给前端 history 路由。
      if (extname(path)) { res.writeHead(404); res.end(); return }
      file = resolve(root, './index.html')
    }
    res.writeHead(200, { 'Content-Type': types[extname(file)] || 'application/octet-stream' })
    createReadStream(file).pipe(res)
  }).listen(port, '127.0.0.1')
}

