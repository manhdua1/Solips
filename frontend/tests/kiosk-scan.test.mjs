import assert from 'node:assert/strict'
import { afterEach, test } from 'node:test'
import { createKioskScanner } from '../src/kiosk-scan.ts'

const originalFetch = globalThis.fetch
const base = '/api/kiosk/attendance'
const image = new Blob(['test-only'], { type: 'image/jpeg' })
const signal = () => new AbortController().signal
const device = { deviceId: '6d189a41-15db-49d8-ad77-2a169dc277c3', name: 'Test', deviceCode: 'TEST', status: 'ACTIVE', writeEnabled: true }
const success = (result) => Response.json({ code: 1000, result })
const error = (status, code) => Response.json({ code }, { status })
const recordedAt = '2026-11-29T10:00:00.123456Z'
const receipt = (requestId) => ({ accepted: true, reason: 'SUCCESS', requestId, recordedAt })
afterEach(() => { globalThis.fetch = originalFetch })

test('status must authenticate an active, write-enabled device before any frame can be sent', async () => {
  for (const response of [error(401, 1002), error(403, 1003), success({ ...device, writeEnabled: false }), success({ ...device, status: 'REVOKED' }), success({ ...device, writeEnabled: 'true' }), new Response('invalid')]) {
    let calls = 0
    globalThis.fetch = async (url) => { calls++; assert.equal(url, `${base}/status`); return response }
    const scanner = createKioskScanner('test-device-key')
    await assert.rejects(scanner.scan(image, signal()))
    await assert.rejects(scanner.checkStatus(signal()))
    await assert.rejects(scanner.scan(image, signal()))
    assert.equal(calls, 1)
  }
})

test('authenticated scan sends only UUID and JPEG multipart fields, then validates the receipt', async () => {
  const calls = []
  let id
  globalThis.fetch = async (url, options) => {
    calls.push(url)
    assert.deepEqual(options.headers, { Accept: 'application/json', 'X-Kiosk-Key': 'test-device-key' })
    assert.equal(options.credentials, 'omit')
    assert.equal(options.cache, 'no-store')
    assert.equal(options.redirect, 'error')
    if (url.endsWith('/status')) {
      assert.equal(options.method, 'GET')
      assert.equal(options.body, undefined)
      return success(device)
    }
    assert.equal(options.method, 'POST')
    assert.deepEqual([...options.body.keys()], ['requestId', 'image'])
    id = options.body.get('requestId')
    assert.match(id, /^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/)
    assert.equal(options.body.get('image').type, 'image/jpeg')
    assert.equal(await options.body.get('image').text(), await image.text())
    return success(receipt(id))
  }
  const scanner = createKioskScanner('test-device-key')
  await scanner.checkStatus(signal())
  assert.deepEqual(await scanner.scan(image, signal()), { kind: 'recorded', requestId: id, recordedAt })
  assert.deepEqual(calls, [`${base}/status`, `${base}/scan`])
})

test('network failure recovers only by GET with the original UUID; a 404 never permits another POST', async () => {
  let id
  let lookups = 0
  let posts = 0
  globalThis.fetch = async (url, options) => {
    if (url.endsWith('/status')) return success(device)
    if (options.method === 'POST') {
      posts++
      id = options.body.get('requestId')
      throw new TypeError('connection lost')
    }
    assert.equal(url, `${base}/result/${id}`)
    assert.equal(options.body, undefined)
    assert.equal(options.headers['X-Kiosk-Key'], 'test-device-key')
    return ++lookups === 1 ? error(404, 1005) : success(receipt(id))
  }
  const scanner = createKioskScanner('test-device-key')
  await scanner.checkStatus(signal())
  assert.deepEqual(await scanner.scan(image, signal()), { kind: 'uncertain', requestId: id })
  await assert.rejects(scanner.scan(image, signal()))
  assert.deepEqual(await scanner.recover(signal()), { kind: 'recorded', requestId: id, recordedAt })
  assert.equal(posts, 1)
  assert.equal(lookups, 2)
})

test('malformed, mismatched and server-error responses are never recording evidence', async () => {
  for (const badResponse of [
    () => new Response('broken'),
    () => error(504, 9999),
    () => error(503, 1020),
    () => new Response('gateway timeout', { status: 504 }),
    () => success(receipt(device.deviceId)),
    (id) => success({ ...receipt(id), accepted: false }),
    (id) => success({ ...receipt(id), reason: 'MATCHED' }),
    (id) => success({ ...receipt(id), recordedAt: null }),
  ]) {
    let id
    globalThis.fetch = async (url, options) => {
      if (url.endsWith('/status')) return success(device)
      if (options.method === 'POST') id = options.body.get('requestId')
      else assert.equal(url, `${base}/result/${id}`)
      return badResponse(id)
    }
    const scanner = createKioskScanner('test-device-key')
    await scanner.checkStatus(signal())
    assert.deepEqual(await scanner.scan(image, signal()), { kind: 'uncertain', requestId: id })
  }
})

test('confirmed pre-write failures give distinct guidance and allow only a fresh explicit scan', async () => {
  for (const [response, code, message, retryAfter] of [
    [error(422, 1013), 1013, /một người/],
    [error(422, 1016), 1016, /bật đèn/],
    [error(502, 1018), 1018, /tạm thời không khả dụng/],
    [error(503, 1019), 1019, /tạm thời không khả dụng/],
    [error(504, 1020), 1020, /tạm thời không khả dụng/],
    [error(503, 1039), 1039, /không thể xử lý/],
    [Response.json({ code: 1038 }, { status: 429, headers: { 'Retry-After': '30' } }), 1038, /30 giây/, 30],
  ]) {
    const ids = []
    globalThis.fetch = async (url, options) => {
      if (url.endsWith('/status')) return success(device)
      assert.equal(options.method, 'POST')
      ids.push(options.body.get('requestId'))
      return ids.length === 1 ? response : success(receipt(ids[1]))
    }
    const scanner = createKioskScanner('test-device-key')
    await scanner.checkStatus(signal())
    await assert.rejects(scanner.scan(image, signal()), { code, message, retryAfter })
    await assert.rejects(scanner.recover(signal()))
    assert.equal(ids.length, 1)
    assert.equal((await scanner.scan(image, signal())).kind, 'recorded')
    assert.notEqual(ids[0], ids[1])
  }
})

test('definitive rejections do not show success or trigger a lookup; disabled writes require rechecking', async () => {
  const calls = []
  globalThis.fetch = async (url) => {
    calls.push(url)
    return url.endsWith('/status') ? success(device) : error(403, 1031)
  }
  const scanner = createKioskScanner('test-device-key')
  await scanner.checkStatus(signal())
  await assert.rejects(scanner.scan(image, signal()), { code: 1031 })
  await assert.rejects(scanner.scan(image, signal()))
  await assert.rejects(scanner.recover(signal()))
  assert.deepEqual(calls, [`${base}/status`, `${base}/scan`])
})

test('a POST timeout releases the single-flight lock only after same-ID recovery', async () => {
  let id
  let posts = 0
  globalThis.fetch = async (url, options) => {
    if (url.endsWith('/status')) return success(device)
    if (options.method === 'POST') {
      posts++
      id = options.body.get('requestId')
      return new Promise((_resolve, reject) => options.signal.addEventListener('abort', () => reject(options.signal.reason)))
    }
    assert.equal(url, `${base}/result/${id}`)
    return success(receipt(id))
  }
  const scanner = createKioskScanner('test-device-key', 100)
  await scanner.checkStatus(signal())
  // AbortSignal.timeout uses an unref'ed timer in Node.
  const keepAlive = setInterval(() => {}, 100)
  try {
    const scan = scanner.scan(image, signal())
    await assert.rejects(scanner.scan(image, signal()))
    assert.deepEqual(await scan, { kind: 'recorded', requestId: id, recordedAt })
    assert.equal(posts, 1)
  } finally {
    clearInterval(keepAlive)
  }
})

test('abort after dispatch keeps the request ID pending for lookup with a fresh signal', async () => {
  const action = new AbortController()
  let id
  const calls = []
  globalThis.fetch = async (url, options) => {
    calls.push(url)
    if (url.endsWith('/status')) return success(device)
    if (options.method === 'POST') {
      id = options.body.get('requestId')
      action.abort()
      return success(receipt(id))
    }
    assert.equal(url, `${base}/result/${id}`)
    return success(receipt(id))
  }
  const scanner = createKioskScanner('test-device-key')
  await scanner.checkStatus(signal())
  await assert.rejects(scanner.scan(image, action.signal), { name: 'AbortError' })
  await assert.rejects(scanner.scan(image, signal()))
  assert.deepEqual(await scanner.recover(signal()), { kind: 'recorded', requestId: id, recordedAt })
  assert.deepEqual(calls, [`${base}/status`, `${base}/scan`, `${base}/result/${id}`])
})