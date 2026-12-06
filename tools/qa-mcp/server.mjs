import { spawn } from 'node:child_process'
import { statSync } from 'node:fs'
import { delimiter, isAbsolute, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { Server } from '@modelcontextprotocol/sdk/server/index.js'
import { StdioServerTransport } from '@modelcontextprotocol/sdk/server/stdio.js'
import { CallToolRequestSchema, ListToolsRequestSchema } from '@modelcontextprotocol/sdk/types.js'
import { z } from 'zod'

const root = fileURLToPath(new URL('../../', import.meta.url))
const faceService = join(root, 'face-service')
const windows = process.platform === 'win32'
const timeoutMs = 20_000
const maxOutputBytes = 32 * 1024

function findPython() {
  const local = join(faceService, '.venv', ...(windows ? ['Scripts', 'python.exe'] : ['bin', 'python']))
  if (statSync(local, { throwIfNoEntry: false })?.isFile()) return local
  const path = process.env.PATH ?? process.env.Path ?? ''
  for (const entry of path.split(delimiter)) {
    const dir = windows ? entry.replace(/^"(.*)"$/, '$1') : entry
    if (!isAbsolute(dir)) continue
    // Windows Store aliases are launchers, not local Python interpreters.
    if (windows && /(?:^|[\\/])WindowsApps(?:[\\/]|$)/i.test(dir)) continue
    const candidate = join(dir, windows ? 'python.exe' : 'python3')
    if (statSync(candidate, { throwIfNoEntry: false })?.isFile()) return candidate
  }
}

const suites = new Map([
  ['run_biometric_evaluator_tests', {
    description: 'Run the offline biometric evaluator unit tests using generated scores only. No study inputs.',
    command: findPython,
    args: ['-I', '-S', '-B', '-c', 'import os, sys, unittest; sys.path.append(os.getcwd()); unittest.main(module=None)', 'tests.test_evaluate'],
    cwd: faceService,
    reporter: 'stderr',
    passed: /^Ran ([1-9][0-9]{0,3}) tests? in .+\r?\n\r?\nOK\r?$/m,
  }],
  ['run_five_kiosk_workflow', {
    description: 'Run one synthetic five-kiosk workflow wave against the in-memory loopback fixture.',
    command: () => process.execPath,
    args: ['--test', '--test-isolation=none', '--test-reporter=tap', join(root, 'frontend', 'tests', 'kiosk-workflow.test.mjs')],
    cwd: root,
    reporter: 'stdout',
    passed: /^# pass ([1-9][0-9]{0,3})\r?$/m,
  }],
])

function runSuite(suite, signal) {
  if (signal.aborted) return Promise.resolve({ status: 'cancelled' })
  const command = suite.command()
  if (!command) return Promise.resolve({ status: 'unavailable' })

  return new Promise((resolve) => {
    // Do not pass through service secrets, proxies, runtime hooks, or user configuration.
    const env = windows && process.env.SystemRoot ? { SystemRoot: process.env.SystemRoot } : {}
    const child = spawn(command, suite.args, {
      cwd: suite.cwd, env, shell: false, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'],
    })
    let status
    let bytes = 0
    const summaryChunks = []
    function stop(reason) {
      status ??= reason
      child.kill('SIGKILL')
    }
    const cancel = () => stop('cancelled')
    signal.addEventListener('abort', cancel, { once: true })
    const timer = setTimeout(() => stop('timed_out'), timeoutMs)
    for (const stream of ['stdout', 'stderr']) {
      child[stream].on('data', (chunk) => {
        if (status) return
        bytes += chunk.length
        if (bytes > maxOutputBytes) stop('output_limit')
        else if (stream === suite.reporter) summaryChunks.push(chunk)
      })
    }
    child.once('error', () => { status ??= 'unavailable' })
    child.once('close', (code) => {
      clearTimeout(timer)
      signal.removeEventListener('abort', cancel)
      const match = !status && code === 0 && suite.passed.exec(Buffer.concat(summaryChunks).toString('utf8'))
      resolve(match ? { status: 'passed', testsPassed: Number(match[1]) } : { status: status ?? 'failed' })
    })
  })
}

function result(summary) {
  return {
    content: [{ type: 'text', text: JSON.stringify(summary) }],
    structuredContent: summary,
    ...(summary.status === 'passed' ? {} : { isError: true }),
  }
}

const server = new Server({ name: 'solips-qa', version: '1.0.0' }, { capabilities: { tools: {} } })
server.setRequestHandler(ListToolsRequestSchema, () => ({
  tools: Array.from(suites, ([name, { description }]) => ({
    name, description,
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
    annotations: { openWorldHint: false },
  })),
}))

let busy = false
// Inspect arguments before the SDK's tool schema normalizes their object keys.
const rawCall = CallToolRequestSchema.extend({ params: z.unknown() })
server.setRequestHandler(rawCall, async ({ params }, { signal }) => {
  if (!params || typeof params !== 'object' || Array.isArray(params) ||
      Object.keys(params).some((key) => !['name', 'arguments', '_meta'].includes(key))) {
    return result({ status: 'invalid_request' })
  }
  const { name, arguments: args } = params
  const suite = suites.get(name)
  if (!suite || (args !== undefined && (!args || typeof args !== 'object' || Array.isArray(args) || Object.keys(args).length))) {
    return result({ status: 'invalid_request' })
  }
  if (busy) return result({ status: 'busy' })
  busy = true
  try {
    return result({ suite: params.name, ...await runSuite(suite, signal) })
  } catch {
    return result({ suite: params.name, status: 'unavailable' })
  } finally {
    busy = false
  }
})

// No protocol errors or subprocess logs are copied into stderr or tool responses.
const transport = new StdioServerTransport(process.stdin, process.stdout, { maxBufferSize: 64 * 1024 })
process.stdin.once('end', () => { void server.close() })
await server.connect(transport)
