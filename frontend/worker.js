const json = (data, status = 200) => Response.json(data, {
  status, headers: { 'Cache-Control': 'no-store' }
})

export default {
  async fetch(request, env) {
    const url = new URL(request.url)
    const base = env.ENTRY_PATH.replace(/\/+$/, '')
    if (!/^\/(?:[\w-]+\/)*[\w-]+$/.test(base)) return json({ error: '入口路径配置无效' }, 500)
    if (url.pathname === base && request.method === 'GET') {
      url.pathname += '/'
      return Response.redirect(url, 308)
    }
    if (!url.pathname.startsWith(base + '/')) return new Response(null, { status: 404 })
    const path = url.pathname.slice(base.length)
    const method = request.method
    if (path === '/api/config' && method === 'GET') return json({ pollMs: Number(env.POLL_INTERVAL_MS) })
    if (path.startsWith('/api/')) {
      const allowed = (path === '/api/status' && method === 'GET') ||
        (path === '/api/jobs' && ['GET', 'POST'].includes(method)) ||
        (/^\/api\/jobs\/[1-9]\d*$/.test(path) && method === 'DELETE')
      if (!allowed) return new Response(null, { status: 404 })
      if (method !== 'GET' && request.headers.get('Origin') !== url.origin)
        return json({ error: '请求来源无效' }, 403)
      try {
        const headers = new Headers()
        if (method === 'POST') headers.set('Content-Type', request.headers.get('Content-Type') ?? '')
        const result = await env.PRINT_SERVICE.fetch(new URL(path, env.BACKEND_ORIGIN).href, {
          method, headers, body: method === 'POST' ? request.body : undefined, redirect: 'manual'
        })
        if (!result.ok && !result.headers.get('Content-Type')?.includes('application/json'))
          return json({ error: '无法取得后端响应', code: 'backend_offline' }, 503)
        return new Response(result.body, { status: result.status, headers: {
          'Content-Type': 'application/json', 'Cache-Control': 'no-store'
        } })
      } catch {
        return json({ error: '后端离线', code: 'backend_offline' }, 503)
      }
    }
    if (!['GET', 'HEAD'].includes(method) || !(path === '/' || /^\/assets\/[\w.-]+$/.test(path)))
      return new Response(null, { status: 404 })
    url.pathname = path === '/' ? '/index.html' : path
    return env.ASSETS.fetch(new Request(url, { method }))
  }
}
