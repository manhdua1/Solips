import assert from 'node:assert/strict'
import { afterEach, test } from 'node:test'
import { createClient } from '../src/api.ts'
import { businessDate, createKioskAttendance, proposedTimes, query, reportMedia, reportPath } from '../src/attendance.ts'

const original = globalThis.fetch
const id = '00000000-0000-0000-0000-000000000007'
const ok = (result, status = 200) => Response.json({ code: 1000, result }, { status })
const signal = () => new AbortController().signal
const client = (role, logout = () => assert.fail('Unexpected logout')) => createClient({ role, accessToken: 'mock-token', expiresAt: Date.now() + 60000 }, logout)
afterEach(() => { globalThis.fetch = original })

test('Vietnam dates cross UTC midnight; proposed instants are ordered and within the closed window', () => {
  assert.equal(businessDate(new Date('2026-11-24T17:00:00Z')), '2026-11-25')
  const window = { windowStart: '2026-11-24T23:00:00Z', windowEnd: '2026-11-25T05:00:00Z' }
  assert.deepEqual(proposedTimes('2026-11-25T06:00', '2026-11-25T12:00', window), { checkIn: '2026-11-24T23:00:00.000Z', checkOut: '2026-11-25T05:00:00.000Z' })
  assert.throws(() => proposedTimes('2026-11-25T05:59', '2026-11-25T12:00', window))
  assert.throws(() => proposedTimes('2026-11-25T12:00', '2026-11-25T12:00'))
  assert.throws(() => proposedTimes('', '2026-11-25T12:00'))
})

test('JSON and both exports use identical report filters; bearer stays out of the URL', async () => {
  for (const [mode, date, key] of [['day', '2026-11-25', 'date'], ['month', '2026-11', 'month']]) {
    for (const format of [undefined, 'csv', 'xlsx']) {
      globalThis.fetch = async (url, options) => {
        assert.equal(url, `/api/admin/attendance/reports/${mode}${format ? `.${format}` : ''}?${key}=${date}&employeeId=${id}`)
        assert.equal(options.headers.Authorization, 'Bearer mock-token')
        assert.equal(options.credentials, 'omit')
        assert.equal(options.cache, 'no-store')
        return format ? new Response('file', { headers: { 'Content-Type': `${reportMedia[format]}; charset=UTF-8` } }) : ok({ rows: [], totals: { employeeDays: 0 } })
      }
      const path = reportPath(mode, date, id, format)
      if (format) assert.equal(await (await client('Admin').attendanceFile(path, reportMedia[format])).text(), 'file')
      else assert.deepEqual((await client('Admin').attendance(path)).rows, [])
    }
  }
  assert.equal(reportPath('day', '2026-11-25', '', 'csv'), 'admin/attendance/reports/day.csv?date=2026-11-25')
})

test('export rejects an HTML response and 422; a 401 expires the session', async () => {
  const path = reportPath('month', '2026-11', '', 'xlsx')
  let loggedOut = 0
  const admin = client('Admin', () => loggedOut++)
  for (const status of [200, 422, 401]) {
    globalThis.fetch = async () => new Response('<html>', { status, headers: { 'Content-Type': 'text/html' } })
    await assert.rejects(admin.attendanceFile(path, reportMedia.xlsx), { status: status === 200 ? 0 : status })
  }
  assert.equal(loggedOut, 1)
})

test('history filters omit blank dates, and correction decisions preserve reason and outcome', async () => {
  const calls = []
  globalThis.fetch = async (url, options) => {
    calls.push([url, options.method, options.body && JSON.parse(options.body)])
    return ok({ status: 'APPROVED' })
  }
  await client('Employee').attendance(`attendance/me/daily${query({ page: 0, size: 20, fromDate: '', toDate: '2026-11-25' })}`)
  const request = { assignmentId: id, ...proposedTimes('2026-11-25T07:00', '2026-11-25T11:00'), reason: 'Clock issue' }
  await client('Employee').attendance('attendance/me/corrections', 'POST', signal(), request)
  const decision = { outcome: 'APPROVED', reason: 'Verified' }
  await client('Manager').attendance(`manager/attendance/corrections/${id}/decision`, 'POST', signal(), decision)
  assert.deepEqual(calls, [
    ['/api/attendance/me/daily?page=0&size=20&toDate=2026-11-25', 'GET', undefined],
    ['/api/attendance/me/corrections', 'POST', request],
    [`/api/manager/attendance/corrections/${id}/decision`, 'POST', decision],
  ])
})

test('admin PIN setup preserves leading zeroes and accepts a bodyless 204', async () => {
  globalThis.fetch = async (url, options) => {
    assert.equal(url, `/api/admin/attendance/pins/${id}`)
    assert.equal(options.method, 'PUT')
    assert.deepEqual(JSON.parse(options.body), { pin: '012345' })
    return new Response(null, { status: 204 })
  }
  assert.equal(await client('Admin').attendance(`admin/attendance/pins/${id}`, 'PUT', signal(), { pin: '012345' }, true), undefined)
})

const submission = { employeeCode: 'E7', pin: '012345', workDate: '2026-11-25', period: 'MORNING', ...proposedTimes('2026-11-25T07:00', '2026-11-25T11:00') }
test('kiosk uses only the device header, accepts pending submission, and looks up a device receipt', async () => {
  const calls = []
  globalThis.fetch = async (url, options) => {
    calls.push([url, options.method])
    assert.equal(options.headers['X-Kiosk-Key'], 'mock-device-key')
    assert.equal(options.headers.Authorization, undefined)
    assert.equal(options.cache, 'no-store')
    if (url.endsWith('/status')) return ok({ deviceId: id, deviceCode: 'D7', name: 'Desk', status: 'ACTIVE', writeEnabled: false })
    if (options.method === 'POST') {
      assert.deepEqual(JSON.parse(options.body), submission)
      return ok({ receiptId: id, status: 'PENDING' }, 202)
    }
    assert.equal(options.body, undefined)
    return ok({ receiptId: id, status: 'REJECTED' })
  }
  const kiosk = createKioskAttendance('mock-device-key')
  assert.equal((await kiosk.status(signal())).writeEnabled, false)
  assert.deepEqual(await kiosk.submit(submission, signal()), { receiptId: id, status: 'PENDING' })
  assert.equal((await kiosk.result(id, signal())).status, 'REJECTED')
  assert.deepEqual(calls, [['/api/kiosk/attendance/status', 'GET'], ['/api/kiosk/attendance/pin', 'POST'], [`/api/kiosk/attendance/pin/result/${id}`, 'GET']])
})

test('kiosk does not synthesize a successful receipt from wrong status, wrong ID, or an error', async () => {
  const kiosk = createKioskAttendance('mock-device-key')
  for (const [status, result] of [[202, 'APPROVED'], [200, 'PENDING'], [403, 'PENDING'], [409, 'PENDING'], [429, 'PENDING']]) {
    globalThis.fetch = async () => ok({ receiptId: id, status: result }, status)
    await assert.rejects(kiosk.submit(submission, signal()))
  }
  globalThis.fetch = async () => ok({ receiptId: id.replace(/7$/, '8'), status: 'APPROVED' })
  await assert.rejects(kiosk.result(id, signal()))
})