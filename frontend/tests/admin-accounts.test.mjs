import assert from 'node:assert/strict'
import { afterEach, test } from 'node:test'
import { ApiError, createClient } from '../src/api.ts'

const originalFetch = globalThis.fetch
const session = { accessToken: 'mock-admin-token', expiresAt: Date.now() + 3600000, role: 'Admin' }
const id = 'a7bc5980-e057-4f8a-a779-7beccc77f19a'
const employeeId = '53a5a1ff-ee2e-4519-a56b-fd72cb31ef84'
const user = { id, username: 'sample', role: 'Employee', enabled: true, employeeId: null, isSelf: false }
const envelope = (result, status = 200) => Response.json({ code: 1000, result }, { status })
afterEach(() => { globalThis.fetch = originalFetch })

test('lists accounts and sends the exact create, patch and password-reset contracts', async () => {
  const calls = []
  const page = { content: [user], page: 0, size: 20, totalElements: 1, totalPages: 1 }
  const patch = { role: 'Manager', enabled: false }
  const password = '  example-only  '
  globalThis.fetch = async (url, options) => {
    assert.equal(options.headers.Authorization, 'Bearer mock-admin-token')
    assert.equal(options.credentials, 'omit')
    assert.equal(options.cache, 'no-store')
    calls.push([url, options.method, options.body === undefined ? undefined : JSON.parse(options.body)])
    if (options.method === 'GET') return envelope(page)
    if (options.method === 'POST') return envelope({ ...user, employeeId: JSON.parse(options.body).employeeId ?? null }, 201)
    if (options.method === 'PATCH') return envelope({ ...user, ...patch })
    return new Response(null, { status: 204 })
  }
  const accounts = createClient(session, () => assert.fail()).adminAccounts
  assert.deepEqual(await accounts.list(0, 20), page)
  const create = { username: user.username, role: user.role, password }
  assert.deepEqual(await accounts.create(create), user)
  assert.deepEqual(await accounts.create({ ...create, employeeId }), { ...user, employeeId })
  assert.deepEqual(await accounts.patch(id, patch), { ...user, ...patch })
  await accounts.resetPassword(id, password)
  assert.deepEqual(calls, [
    ['/api/admin/users?page=0&size=20', 'GET', undefined],
    ['/api/admin/users', 'POST', create],
    ['/api/admin/users', 'POST', { ...create, employeeId }],
    [`/api/admin/users/${id}`, 'PATCH', patch],
    [`/api/admin/users/${id}/password`, 'PUT', { newPassword: password }],
  ])
})

test('reads, sets and clears the existing employee link without deleting the account', async () => {
  const calls = []
  globalThis.fetch = async (url, options) => {
    calls.push([url, options.method, options.body])
    return envelope({ userId: id, employeeId: options.method === 'PUT' ? employeeId : null })
  }
  const accounts = createClient(session, () => assert.fail()).adminAccounts
  assert.deepEqual(await accounts.getLink(id), { userId: id, employeeId: null })
  assert.deepEqual(await accounts.setLink(id, employeeId), { userId: id, employeeId })
  assert.deepEqual(await accounts.setLink(id, null), { userId: id, employeeId: null })
  const path = `/api/admin/users/${id}/employee-link`
  assert.deepEqual(calls, [[path, 'GET', undefined], [path, 'PUT', JSON.stringify({ employeeId })], [path, 'DELETE', undefined]])
})

test('rejects malformed account pages and mutations for a different account', async () => {
  const accounts = createClient(session, () => assert.fail()).adminAccounts
  globalThis.fetch = async () => envelope({ content: [{ ...user, role: 'ADMIN' }], page: 0, size: 20, totalElements: 1, totalPages: 1 })
  await assert.rejects(accounts.list(0, 20), ApiError)
  globalThis.fetch = async () => envelope({ ...user, id: employeeId })
  await assert.rejects(accounts.patch(id, { enabled: false }), ApiError)
  globalThis.fetch = async () => envelope({ userId: employeeId, employeeId: null })
  await assert.rejects(accounts.getLink(id), ApiError)
})

test('reuses session invalidation and sanitizes account errors', async () => {
  let invalidations = 0
  const accounts = createClient(session, () => { invalidations++ }).adminAccounts
  for (const status of [400, 403, 404, 409, 401]) {
    globalThis.fetch = async () => Response.json({ message: 'never echo arbitrary backend text' }, { status })
    await assert.rejects(accounts.resetPassword(id, 'example-only'), (error) => error.status === status && !error.message.includes('never echo'))
    assert.equal(invalidations, status === 401 ? 1 : 0)
  }
})

test('employee deletion identifies the unlink prerequisite without exposing raw errors', async () => {
  globalThis.fetch = async () => Response.json({ code: 1037, message: 'never echo arbitrary backend text' }, { status: 409 })
  await assert.rejects(createClient(session, () => assert.fail()).remove('employees', employeeId), (error) => error.code === 1037 && error.message.includes('gỡ liên kết') && !error.message.includes('never echo'))
})
