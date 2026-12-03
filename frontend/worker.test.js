import { test } from 'node:test'
import assert from 'node:assert/strict'
import worker from './worker.js'

const env = {
  ENTRY_PATH: '/office/print', BACKEND_ORIGIN: 'http://internal:8080', POLL_INTERVAL_MS: '5000',
  ASSETS: { fetch: req => new Response(new URL(req.url).pathname) },
  PRINT_SERVICE: { fetch: url => Response.json({ path: new URL(url).pathname }) }
}
const get = (path, init, settings = env) => worker.fetch(new Request('https://desk.example' + path, init), settings)

test('custom entry scopes the page, assets and API', async () => {
  for (const path of ['/', '/jim/', '/index.html', '/assets/a.js', '/api/status', '/office/printer/'])
    assert.equal((await get(path)).status, 404)
  assert.equal((await get('/office/print')).headers.get('Location'), 'https://desk.example/office/print/')
  assert.equal(await (await get('/office/print/')).text(), '/index.html')
  assert.equal(await (await get('/office/print/assets/a.js')).text(), '/assets/a.js')
  assert.deepEqual(await (await get('/office/print/api/jobs')).json(), { path: '/api/jobs' })
})
test('mutations require same origin and explicit API routes', async () => {
  assert.equal((await get('/office/print/api/jobs/3', {method:'DELETE'})).status, 403)
  assert.equal((await get('/office/print/api/jobs/3', {method:'DELETE', headers:{Origin:'https://desk.example'}})).status, 200)
  assert.equal((await get('/office/print/api/admin')).status, 404)
})
test('unreachable VPC and CUPS errors remain distinguishable', async () => {
  const path = '/office/print/api/status'
  const offline = await get(path, {}, {...env, PRINT_SERVICE:{fetch(){ throw Error() }}})
  assert.equal((await offline.json()).code, 'backend_offline')
  const cups = await get(path, {}, {...env, PRINT_SERVICE:{fetch:() => Response.json({error:'CUPS'}, {status:502})}})
  assert.equal(cups.status, 502)
  assert.deepEqual(await cups.json(), {error:'CUPS'})
})
