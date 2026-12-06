import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import { mkdtemp, rm } from 'node:fs/promises'
import { join } from 'node:path'
import { test } from 'node:test'
import { setTimeout as delay } from 'node:timers/promises'
import { fileURLToPath } from 'node:url'
import react from '@vitejs/plugin-react'
import { build } from 'vite'
import { keyFor, startKioskFixture } from './kiosk-fixture.mjs'

const root = fileURLToPath(new URL('../', import.meta.url))
const browser = [process.env['ProgramFiles(x86)'], process.env.ProgramFiles, process.env.LOCALAPPDATA]
  .filter(Boolean)
  .flatMap((dir) => ['Microsoft/Edge/Application/msedge.exe', 'Google/Chrome/Application/chrome.exe'].map((name) => join(dir, name)))
  .find(existsSync)

async function frontendAssets() {
  const output = await build({
    root, configFile: false, envFile: false, publicDir: false, plugins: [react()], logLevel: 'silent',
    build: { write: false, minify: false, reportCompressedSize: false },
  })
  const types = { js: 'text/javascript', css: 'text/css', html: 'text/html' }
  return new Map(output.output.map((asset) => [asset.fileName === 'index.html' ? '/' : `/${asset.fileName}`, [
    types[asset.fileName.split('.').pop()] ?? 'application/octet-stream',
    asset.type === 'chunk' ? asset.code : asset.source,
  ]]))
}

// Chromium's debugging pipe has no listening socket; messages are NUL-delimited.
function launchBrowser(profile) {
  const child = spawn(browser, [
    '--headless', '--remote-debugging-pipe', `--user-data-dir=${profile}`,
    '--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream',
    '--disable-background-networking', '--no-first-run', '--no-default-browser-check', '--no-proxy-server',
    '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1', 'about:blank',
  ], { stdio: ['ignore', 'ignore', 'ignore', 'pipe', 'pipe'] })
  const pending = new Map()
  let nextId = 0
  let buffer = ''
  let stopped = false
  const closed = new Promise((resolve) => child.once('close', () => { stopped = true; resolve() }))
  function fail(error) {
    for (const finish of pending.values()) finish(error)
  }
  child.on('error', fail)
  child.on('close', () => fail(new Error('Browser debugging pipe closed')))
  child.stdio[3].on('error', fail)
  child.stdio[4].setEncoding('utf8').on('data', (chunk) => {
    buffer += chunk
    for (let end = buffer.indexOf('\0'); end !== -1; end = buffer.indexOf('\0')) {
      const { id, result, error } = JSON.parse(buffer.slice(0, end))
      buffer = buffer.slice(end + 1)
      pending.get(id)?.(error ? new Error(error.message) : undefined, result)
    }
  })
  function send(method, params = {}, sessionId) {
    const id = ++nextId
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => pending.get(id)?.(new Error(`Browser command timed out: ${method}`)), 6000)
      pending.set(id, (error, result) => {
        pending.delete(id)
        clearTimeout(timer)
        if (error) reject(error)
        else resolve(result)
      })
      child.stdio[3].write(`${JSON.stringify({ id, method, params, sessionId })}\0`)
    })
  }
  return {
    send,
    async close() {
      if (stopped) return
      const kill = setTimeout(() => child.kill(), 2000)
      try {
        await send('Browser.close').catch(() => {})
        await closed
      } finally {
        clearTimeout(kill)
      }
    },
  }
}

const labels = {
  blocked: 'Camera ch\u1ea5m c\u00f4ng ch\u01b0a \u0111\u01b0\u1ee3c m\u1edf',
  invalidKey: 'Kh\u00f3a thi\u1ebft b\u1ecb kh\u00f4ng h\u1ee3p l\u1ec7',
  stop: 'D\u1eebng v\u00e0 \u0111\u1ed5i ch\u1ebf \u0111\u1ed9',
  scan: 'Ch\u1ea5m c\u00f4ng',
  recover: 'Ki\u1ec3m tra l\u1ea1i k\u1ebft qu\u1ea3',
  recorded: '\u0110\u00e3 ghi nh\u1eadn ch\u1ea5m c\u00f4ng.',
}

// These handlers run inside the test browser, not in Node.
function connect(key) {
  const input = document.querySelector('#kiosk-scan-key')
  input.value = key
  input.form.querySelector('button[type="submit"]').click()
}
function button(label) {
  return [...document.querySelectorAll('button')].find((node) => node.textContent.trim() === label)
}

test('browser kiosk refuses an invalid key and reconciles a lost scan via the visible receipt action', { skip: !browser && 'No installed Edge or Chrome found in standard Windows locations', timeout: 45000 }, async (t) => {
  const assets = await frontendAssets()
  const profile = await mkdtemp(join(root, '.kiosk-browser-'))
  t.after(() => rm(profile, { recursive: true, force: true, maxRetries: 15, retryDelay: 150 }))
  const fixture = await startKioskFixture({ cohort: ['delayed'], assets, truncateReply: true })
  const chromium = launchBrowser(profile)
  try {
    const { targetId } = await chromium.send('Target.createTarget', { url: 'about:blank' })
    const { sessionId } = await chromium.send('Target.attachToTarget', { targetId, flatten: true })
    const send = (method, params) => chromium.send(method, params, sessionId)
    async function evaluate(expression) {
      const { result, exceptionDetails } = await send('Runtime.evaluate', { expression, returnByValue: true })
      assert.equal(exceptionDetails, undefined, JSON.stringify(exceptionDetails))
      return result.value
    }
    const call = (fn, arg) => `(${fn})(${JSON.stringify(arg)})`
    const find = (label) => call(button, label)
    async function wait(expression) {
      const deadline = performance.now() + 6000
      while (performance.now() < deadline) {
        if (await evaluate(expression)) return
        await delay(25)
      }
      assert.fail(`Browser condition not met: ${expression}`)
    }
    const click = (label) => evaluate(`${find(label)}.click()`)
    const navigation = await send('Page.navigate', { url: `${fixture.origin}/#kiosk` })
    assert.equal(navigation.errorText, undefined)
    await wait('!!document.querySelector("#kiosk-scan-key")')
    await evaluate(call(connect, keyFor('invalid')))
    await wait(`document.body.innerText.includes(${JSON.stringify(labels.blocked)}) && document.querySelector('[role="alert"]')?.textContent.includes(${JSON.stringify(labels.invalidKey)})`)
    assert.equal(await evaluate('document.querySelector("video").srcObject === null'), true)
    assert.equal(fixture.tally.scan, 0)
    await click(labels.stop)
    await wait('!!document.querySelector("#kiosk-scan-key")')
    await evaluate(call(connect, keyFor('delayed')))
    await wait('document.querySelector("video")?.readyState >= 2')
    const started = performance.now()
    await click(labels.scan)
    await wait(`!!${find(labels.recover)} && !${find(labels.recover)}.disabled`)
    assert.equal(await evaluate(`!!${find(labels.scan)}`), false)
    assert.equal(await evaluate('!!document.querySelector(".kiosk-recognition--success")'), false)
    assert.equal(await evaluate('document.querySelector(".kiosk-recognition code").textContent'), fixture.requests.get('delayed').receipt.requestId)
    assert.deepEqual(fixture.tally, { status: 2, scan: 1, result: 1, writes: 0, peakScans: 1 })
    await click(labels.recover)
    await wait(`document.querySelector('.kiosk-recognition--success [role="status"]')?.textContent === ${JSON.stringify(labels.recorded)}`)
    assert.deepEqual(fixture.errors, [])
    assert.deepEqual(fixture.tally, { status: 2, scan: 1, result: 2, writes: 1, peakScans: 1 })
    t.diagnostic(`Simulated browser scan through receipt confirmation: ${Math.round(performance.now() - started)} ms`)
  } finally {
    try { await chromium.close() } finally { await fixture.close() }
  }
})
