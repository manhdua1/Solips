import assert from 'node:assert/strict'
import { once } from 'node:events'
import { createServer } from 'node:http'

export const base = '/api/kiosk/attendance'
export const recordedAt = '2026-11-29T10:00:00.123456Z'
export const keyFor = (scenario) => `synthetic-kiosk-${scenario}`
const uuid = /^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/
const modes = ['direct', 'lost', 'delayed', 'quality', 'quota']

export async function startKioskFixture({ cohort = modes, assets = new Map(), truncateReply = false } = {}) {
  const tally = { status: 0, scan: 0, result: 0, writes: 0, peakScans: 0 }
  const requests = new Map()
  const errors = []
  let inFlight = 0
  function commit(entry) {
    assert.equal(entry.written, false, 'only one synthetic write per scan')
    entry.written = true
    tally.writes++
  }
  let release
  const wave = new Promise((resolve) => { release = resolve })
  const server = createServer(async (req, res) => {
    function json(status, code, result, headers) {
      res.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', ...headers })
      res.end(JSON.stringify({ code, result }))
    }
    try {
      const path = req.url
      if (!path.startsWith(`${base}/`)) {
        const asset = req.method === 'GET' && assets.get(path)
        if (!asset) return res.writeHead(404).end()
        const [type, content] = asset
        return res.writeHead(200, {
          'Content-Type': type,
          'Content-Security-Policy': "default-src 'self'; connect-src 'self'; style-src 'self' 'unsafe-inline'",
        }).end(content)
      }
      const scenario = cohort.find((name) => keyFor(name) === req.headers['x-kiosk-key'])
      assert.equal(req.headers.cookie, undefined)
      assert.equal(req.headers.authorization, undefined)
      if (req.method === 'GET' && path === `${base}/status`) {
        tally.status++
        if (!scenario) return json(401, 1002)
        const id = modes.indexOf(scenario) + 1
        return json(200, 1000, { deviceId: `00000000-0000-4000-8000-00000000000${id}`, name: 'Synthetic', deviceCode: `TEST-${id}`, status: 'ACTIVE', writeEnabled: true })
      }
      assert.ok(scenario, 'scan and result must carry a fixture device key')
      if (req.method === 'POST' && path === `${base}/scan`) {
        tally.scan++
        const chunks = []
        let length = 0
        for await (const chunk of req) {
          length += chunk.length
          assert.ok(length <= 2 * 1024 * 1024 + 1024, 'fixture multipart size limit')
          chunks.push(chunk)
        }
        const body = await new Response(Buffer.concat(chunks), { headers: { 'Content-Type': req.headers['content-type'] } }).formData()
        assert.deepEqual([...body.keys()], ['requestId', 'image'])
        const requestId = body.get('requestId')
        assert.match(requestId, uuid)
        const image = body.get('image')
        assert.equal(image.name, 'kiosk.jpg')
        assert.equal(image.type, 'image/jpeg')
        const bytes = new Uint8Array(await image.arrayBuffer())
        assert.deepEqual([...bytes.slice(0, 2), ...bytes.slice(-2)], [255, 216, 255, 217])
        assert.ok(!requests.has(scenario), 'only one POST per kiosk in this fixture')
        assert.ok([...requests.values()].every((entry) => entry.receipt.requestId !== requestId), 'UUIDs must be distinct')
        const entry = { receipt: { requestId, recordedAt, accepted: true, reason: 'SUCCESS' }, written: false, lookups: 0 }
        requests.set(scenario, entry)
        inFlight++
        tally.peakScans = Math.max(tally.peakScans, inFlight)
        if (inFlight === cohort.length) release()
        try {
          await wave
          if (scenario === 'quality') return json(422, 1013)
          if (scenario === 'quota') return json(429, 1038, undefined, { 'Retry-After': '2' })
          if (scenario !== 'delayed') commit(entry)
          if (scenario === 'lost' || scenario === 'delayed') {
            if (!truncateReply) return res.destroy()
            // Start the reply before dropping it so Chromium cannot retry a connection lost before headers.
            return res.writeHead(200, { 'Content-Type': 'application/json', 'Content-Length': '64', Connection: 'close' }).end('{')
          }
          return json(200, 1000, entry.receipt)
        } finally {
          inFlight--
        }
      }
      assert.equal(req.method, 'GET')
      const entry = requests.get(scenario)
      assert.ok(entry, 'only a previously attempted scan may be looked up')
      assert.equal(path, `${base}/result/${entry.receipt.requestId}`)
      assert.ok(['lost', 'delayed'].includes(scenario), 'definitive responses must not trigger receipt lookup')
      tally.result++
      entry.lookups++
      assert.ok(entry.lookups <= (scenario === 'delayed' ? 2 : 1), 'unexpected receipt polling')
      if (!entry.written && entry.lookups === 1) return json(404, 1005)
      if (!entry.written) commit(entry)
      return json(200, 1000, entry.receipt)
    } catch (error) {
      errors.push(error)
      res.destroy()
    }
  })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  return {
    origin: `http://127.0.0.1:${server.address().port}`,
    tally, requests, errors,
    async close() {
      release()
      const closed = new Promise((resolve) => server.close(resolve))
      server.closeAllConnections()
      await closed
    },
  }
}
