import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { spawnSync } from 'node:child_process'

const base = process.env.EXAMPLE_BASE_URL
const adminPassword = process.env.EXAMPLE_ADMIN_PASSWORD
const python = process.env.EXAMPLE_PYTHON
if (!base || !adminPassword || !python) throw new Error('Missing isolated example-test environment')
async function api(method, url, token, body) {
  const r = await fetch(base + url, {
    method, headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const data = await r.json()
  if (!r.ok) throw new Error('Example HTTP failure ' + method + ' ' + url + ' ' + r.status)
  return data
}
const login = await api('POST', '/api/auth/login', null, { username: 'admin', password: adminPassword })
const sources = await api('GET', '/api/admin/datasources', login.accessToken)
const source = sources.find((s) => s.name.startsWith('step8-perf-normal-'))
if (!source) throw new Error('Isolated test data source absent')
const stamp = Date.now()
const created = await api('POST', '/api/admin/tokens', login.accessToken, {
  name: 'v12-example-' + stamp, dataSourceId: Number(source.id), inputPluginCode: 'json',
  allowedTables: [{ table: 'PERF_ITEMS' }], allowedOperations: ['INSERT', 'SELECT'], allowTableInfo: true, enabled: true,
})
const env = { ...process.env, GATEWAY_URL: base, GATEWAY_TABLE: 'PERF_ITEMS', GATEWAY_TOKEN: created.token }
const results = []
const files = []
try {
  for (const [kind, command, offset] of [
    ['Python', python, 0], ['Java', path.join(process.env.JAVA_HOME, 'bin/java.exe'), 200],
  ]) {
    const file = path.join(os.tmpdir(), 'gateway-v12-' + kind + '-' + stamp + '.jsonl')
    files.push(file)
    fs.writeFileSync(file, Array.from({ length: 105 }, (_, i) => JSON.stringify({
      ID: 4000000000 + stamp % 1000000 * 1000 + offset + i,
      CODE: 'demo-' + kind + '-' + stamp + '-' + i, NAME: 'demo', AMOUNT: '3.14',
    })).join('\n'))
    const insertArgs = kind === 'Python' ? ['examples/batch_insert.py', file] : ['examples/BatchInsert.java', file]
    const r = spawnSync(command, insertArgs, { env, encoding: 'utf8', timeout: 120000, windowsHide: true })
    if (r.status !== 0) throw new Error(kind + ' batch example failed: ' + r.stderr)
    if (r.stdout.trim().split(/\r?\n/).length !== 2) throw new Error('Expected 100+5 batches')
    results.push({ example: kind + ' batch insert', exit: 0, rows: 105, batches: 2 })
    const args = [kind === 'Python' ? 'examples/table_info.py' : 'examples/TableInfo.java', '--sample']
    const desc = spawnSync(command, args, { env, encoding: 'utf8', timeout: 120000, windowsHide: true })
    if (desc.status !== 0) throw new Error(kind + ' table-info failed: ' + desc.stderr)
    const body = JSON.parse(desc.stdout)
    if (body.code !== 'OK' || body.data.sample.rows.length !== 10) throw new Error('Unexpected table-info result')
    results.push({ example: kind + ' table-info', exit: 0, sampleRows: 10 })
  }
} finally {
  await api('DELETE', '/api/admin/tokens/' + created.tokenInfo.id, login.accessToken)
  for (const file of files) fs.rmSync(file, { force: true })
}
const report = JSON.stringify(results, null, 2)
if (process.env.EXAMPLE_RESULT_PATH) fs.writeFileSync(process.env.EXAMPLE_RESULT_PATH, report)
console.log(report)