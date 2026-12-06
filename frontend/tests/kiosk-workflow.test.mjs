import assert from 'node:assert/strict'
import { test } from 'node:test'
import { createKioskScanner } from '../src/kiosk-scan.ts'
import { base, keyFor, recordedAt, startKioskFixture } from './kiosk-fixture.mjs'

const jpeg = new Blob([Uint8Array.of(255, 216, 255, 217)], { type: 'image/jpeg' })
const cohorts = ['direct', 'lost', 'delayed', 'quality', 'quota']

function milliseconds(value) { return Math.round(value * 10) / 10 }

test('five concurrent kiosk clients authenticate, scan and resolve receipts over loopback HTTP', { timeout: 15000 }, async (t) => {
  const fixture = await startKioskFixture()
  const nativeFetch = globalThis.fetch
  t.mock.method(globalThis, 'fetch', (path, options) => {
    assert.match(path, new RegExp(`^${base}/(?:status|scan|result/[a-f0-9-]+)$`))
    return nativeFetch(`${fixture.origin}${path}`, options)
  })
  try {
    const signal = AbortSignal.timeout(10000)
    const rejected = createKioskScanner(keyFor('invalid'))
    await assert.rejects(rejected.checkStatus(signal), { status: 401, code: 1002 })
    await assert.rejects(rejected.scan(jpeg, signal))

    const started = performance.now()
    const clientTimesMs = await Promise.all(cohorts.map(async (scenario) => {
      const start = performance.now()
      const scanner = createKioskScanner(keyFor(scenario), 5000)
      await scanner.checkStatus(signal)
      const attempt = scanner.scan(jpeg, signal)
      await assert.rejects(scanner.scan(jpeg, signal))
      if (scenario === 'quality') {
        await assert.rejects(attempt, { status: 422, code: 1013 })
      } else if (scenario === 'quota') {
        await assert.rejects(attempt, { status: 429, code: 1038, retryAfter: 2 })
      } else {
        let result = await attempt
        const { requestId } = fixture.requests.get(scenario).receipt
        if (scenario === 'delayed') {
          assert.deepEqual(result, { kind: 'uncertain', requestId })
          assert.equal(scanner.hasPendingReceipt, true)
          assert.equal(fixture.requests.get(scenario).written, false)
          await assert.rejects(scanner.scan(jpeg, signal))
          result = await scanner.recover(signal)
        }
        assert.deepEqual(result, { kind: 'recorded', requestId, recordedAt })
      }
      assert.equal(scanner.hasPendingReceipt, false)
      return [scenario, milliseconds(performance.now() - start)]
    }))
    assert.deepEqual(fixture.errors, [])
    assert.deepEqual(fixture.tally, { status: 6, scan: 5, result: 3, writes: 3, peakScans: 5 })
    t.diagnostic(`Simulated only: ${JSON.stringify({ clients: 5, ...fixture.tally, wallMs: milliseconds(performance.now() - started), clientTimesMs: Object.fromEntries(clientTimesMs) })}`)
  } finally {
    await fixture.close()
  }
})
