import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { Client } from '@modelcontextprotocol/sdk/client/index.js'
import { StdioClientTransport } from '@modelcontextprotocol/sdk/client/stdio.js'

const root = fileURLToPath(new URL('../../', import.meta.url))
const biometric = 'run_biometric_evaluator_tests'
const kiosk = 'run_five_kiosk_workflow'

function expectSummary(response, summary) {
  assert.deepEqual(response, {
    content: [{ type: 'text', text: JSON.stringify(summary) }],
    structuredContent: summary,
    ...(summary.status === 'passed' ? {} : { isError: true }),
  })
}

async function connect(t) {
  const { servers } = JSON.parse(readFileSync(new URL('../../.vscode/mcp.json', import.meta.url), 'utf8'))
  const config = servers['solips-qa']
  assert.deepEqual(config, {
    type: 'stdio', command: 'node', args: ['tools/qa-mcp/server.mjs'], cwd: '${workspaceFolder}',
    env: { NODE_OPTIONS: null, NODE_PATH: null },
  })
  const transport = new StdioClientTransport({
    command: process.execPath, args: config.args, cwd: root, stderr: 'pipe',
    env: { NODE_USE_ENV_PROXY: '1', HTTP_PROXY: 'http://127.0.0.1:0' },
  })
  let stderr = ''
  transport.stderr.on('data', (chunk) => { stderr += chunk })
  const client = new Client({ name: 'solips-qa-test', version: '1.0.0' })
  t.after(async () => {
    await client.close()
    assert.equal(stderr, '')
  })
  await client.connect(transport)
  return client
}

const options = { timeout: 25_000 }
function call(client, name, args) {
  return client.callTool({ name, ...(args === undefined ? {} : { arguments: args }) }, undefined, options)
}

test('stdio advertises only the two fixed zero-argument tools', { timeout: 30_000 }, async (t) => {
  const client = await connect(t)
  assert.equal(client.getServerVersion().name, 'solips-qa')
  assert.deepEqual(client.getServerCapabilities(), { tools: {} })
  const { tools, nextCursor } = await client.listTools()
  assert.equal(nextCursor, undefined)
  assert.deepEqual(tools.map(({ name }) => name), [biometric, kiosk])
  for (const tool of tools) {
    assert.deepEqual(tool.inputSchema, { type: 'object', properties: {}, additionalProperties: false })
  }
})

test('stdio rejects arbitrary tools, targets, file data and launch overrides without echoing inputs', { timeout: 30_000 }, async (t) => {
  const client = await connect(t)
  for (const [name, args] of [
    ['__proto__'], ['read_file', { path: '.env' }], ['run_command', { command: 'sentinel' }],
    [biometric, { csv: 'sentinel.csv' }], [biometric, { args: ['sentinel'] }],
    [kiosk, { host: 'https://sentinel.invalid' }], [kiosk, { image: 'sentinel' }],
    [kiosk, JSON.parse('{"__proto__":{"host":"sentinel"}}')],
  ]) {
    expectSummary(await call(client, name, args), { status: 'invalid_request' })
  }
  expectSummary(await client.callTool({ name: kiosk, command: 'sentinel' }, undefined, options), { status: 'invalid_request' })
  for (const args of [['sentinel'], 'sentinel', null]) {
    await assert.rejects(call(client, kiosk, args), (error) => error.code === -32602 && !error.message.includes('sentinel'))
  }
})

test('stdio executes both real synthetic suites and refuses an overlapping run', { timeout: 30_000 }, async (t) => {
  const client = await connect(t)
  const [first, second] = await Promise.all([call(client, biometric), call(client, kiosk, {})])
  expectSummary(first, { suite: biometric, status: 'passed', testsPassed: 7 })
  expectSummary(second, { status: 'busy' })
  expectSummary(await call(client, kiosk, {}), { suite: kiosk, status: 'passed', testsPassed: 1 })
})
