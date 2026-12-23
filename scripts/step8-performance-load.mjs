import fs from 'node:fs'

const baseUrl = must('PERF_BASE_URL').replace(/\/$/, '')
const durationSeconds = Number(must('PERF_DURATION_SECONDS'))
const targetSchema = must('PERF_TARGET_SCHEMA')
const mysqlHost = must('MYSQL_HOST')
const mysqlPort = must('MYSQL_PORT')
const mysqlUser = must('MYSQL_USER')
const mysqlPassword = must('MYSQL_PASSWORD')
const outputPath = must('PERF_OUTPUT')
const adminPassword = must('PERF_ADMIN_PASSWORD')
const label = process.env.PERF_LABEL || 'stability'

const insertWorkers = Number(process.env.PERF_INSERT_WORKERS || '1')
const selectWorkers = Number(process.env.PERF_SELECT_WORKERS || '1')
const updateWorkers = Number(process.env.PERF_UPDATE_WORKERS || '1')
const deleteWorkers = Number(process.env.PERF_DELETE_WORKERS || '1')
const saturatedWorkers = Number(process.env.PERF_SATURATED_WORKERS || '10')
const managementWorkers = Number(process.env.PERF_MANAGEMENT_WORKERS || '1')

const jdbcUrl = `jdbc:mysql://${mysqlHost}:${mysqlPort}/${targetSchema}`
  + '?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai'
  + '&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000'

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const adminState = { accessToken: null }
const stats = new Map()
const nextId = { value: 1_000_000_000 }
const insertedCodes = []
let setupInfo = {}

function must(name) {
  const value = process.env[name]
  if (value === undefined || value === '') {
    throw new Error(`missing ${name}`)
  }
  return value
}

async function request(method, path, token, body, timeoutMs = 65_000) {
  const headers = { Accept: 'application/json' }
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  const response = await fetch(`${baseUrl}${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(timeoutMs),
  })
  const text = await response.text()
  let json = null
  try {
    json = text ? JSON.parse(text) : null
  } catch {
    json = null
  }
  return { status: response.status, headers: response.headers, json, text }
}

async function login(username, password) {
  const response = await request('POST', '/api/auth/login', null, { username, password })
  if (response.status !== 200) {
    throw new Error(`login failed status=${response.status}`)
  }
  return response.json
}

async function setupAdmin() {
  const first = await login('admin', 'admin')
  if (!first.user?.mustChangePassword) {
    throw new Error('performance run expected a fresh admin that must change password')
  }
  const changed = await request('POST', '/api/auth/change-password', first.accessToken, {
    oldPassword: 'admin',
    newPassword: adminPassword,
  })
  if (changed.status !== 200) {
    throw new Error(`admin password change failed status=${changed.status}`)
  }
  const loggedIn = await login('admin', adminPassword)
  adminState.accessToken = loggedIn.accessToken
  return loggedIn
}

async function refreshAdmin() {
  const loggedIn = await login('admin', adminPassword)
  adminState.accessToken = loggedIn.accessToken
}

async function createDataSource(name, maxConcurrency) {
  const drivers = await request('GET', '/api/admin/jdbc-drivers', adminState.accessToken)
  if (drivers.status !== 200 || !Array.isArray(drivers.json)) {
    throw new Error(`driver list failed status=${drivers.status}`)
  }
  const mysql = drivers.json.find((driver) => driver.code === 'mysql')
  if (!mysql) {
    throw new Error('built-in mysql driver not found')
  }
  const response = await request('POST', '/api/admin/datasources', adminState.accessToken, {
    name,
    driverId: Number(mysql.id),
    jdbcUrl,
    username: mysqlUser,
    password: mysqlPassword,
    writePolicy: 'REQUIRE_TRANSACTION',
    poolMax: maxConcurrency,
    poolMin: 0,
    maxConcurrency,
    connectionTimeoutMs: 3000,
    timezone: 'UTC',
    enabled: true,
    allowedOperations: ['INSERT', 'SELECT', 'UPDATE', 'DELETE'],
    allowTableInfo: true,
  })
  if (response.status !== 200) {
    throw new Error(`datasource create failed status=${response.status}`)
  }
  return response.json
}

async function createToken(name, dataSourceId, table, operations) {
  const response = await request('POST', '/api/admin/tokens', adminState.accessToken, {
    name,
    dataSourceId,
    inputPluginCode: 'json',
    allowedTables: [{ catalog: null, schema: null, table }],
    allowedOperations: operations,
    enabled: true,
  })
  if (response.status !== 200) {
    throw new Error(`token create failed status=${response.status}`)
  }
  return response.json
}

async function createUserWorkloadToken(username, dataSourceId) {
  const password = 'PerfUser-Only9!'
  const created = await request('POST', '/api/admin/users', adminState.accessToken, {
    username, password, role: 'USER', enabled: true,
  })
  if (created.status !== 200) throw new Error('performance user creation failed status=' + created.status)
  const granted = await request('POST', '/api/admin/users/' + created.json.id + '/data-source-grants', adminState.accessToken, {
    dataSourceId, allowedTables: [{ table: 'PERF_ITEMS' }],
    allowedOperations: ['INSERT', 'SELECT', 'UPDATE', 'DELETE'], allowTableInfo: true,
  })
  if (granted.status !== 200) throw new Error('performance grant failed status=' + granted.status)
  const first = await login(username, password)
  const changed = await request('POST', '/api/auth/change-password', first.accessToken, { oldPassword: password, newPassword: password + 'x' })
  if (changed.status !== 200) throw new Error('performance initial password change failed status=' + changed.status)
  const session = await login(username, password + 'x')
  const token = await request('POST', '/api/me/tokens', session.accessToken, {
    name: username, dataSourceId, allowedTables: [{ table: 'PERF_ITEMS' }],
    allowedOperations: ['INSERT', 'SELECT', 'UPDATE', 'DELETE'], allowTableInfo: true, enabled: true,
  })
  if (token.status !== 200) throw new Error('USER performance token failed status=' + token.status)
  return token.json
}

function workerTableInfo(token, endAt) {
  return (async () => {
    while (Date.now() < endAt) {
      const started = performance.now()
      try {
        const response = await request('POST', '/api/v1/table-info', token, { table: 'PERF_ITEMS', includeSample: true })
        record('table_info_sample', response.status, performance.now() - started)
      } catch (error) { record('table_info_sample', 0, performance.now() - started, String(error?.name)) }
      await sleep(1000)
    }
  })()
}
function record(workload, status, latencyMs, error) {
  let entry = stats.get(workload)
  if (!entry) {
    entry = { requested: 0, byStatus: {}, latencies: [], successLatencies: [], errorSamples: [] }
    stats.set(workload, entry)
  }
  entry.requested += 1
  const key = String(status)
  entry.byStatus[key] = (entry.byStatus[key] || 0) + 1
  entry.latencies.push(latencyMs)
  if (status === 200) {
    entry.successLatencies.push(latencyMs)
  } else if (entry.errorSamples.length < 5) {
    entry.errorSamples.push({ status, latencyMs: Math.round(latencyMs), error: error || null })
  }
}

async function timed(workload, body, token) {
  const started = performance.now()
  try {
    const response = await request('POST', '/api/v1/data', token, body)
    record(workload, response.status, performance.now() - started)
  } catch (error) {
    record(workload, 0, performance.now() - started, String(error?.name || 'network-error'))
  }
}

async function timedManagement() {
  const started = performance.now()
  try {
    const response = await request('GET', '/api/admin/runtime', adminState.accessToken)
    record('management_runtime', response.status, performance.now() - started)
  } catch (error) {
    record('management_runtime', 0, performance.now() - started, String(error?.name || 'network-error'))
  }
}

function workerNormalInsert(token, count, endAt) {
  return (async () => {
    for (let i = 0; i < count && Date.now() < endAt; i++) {
      const id = nextId.value++
      const code = `perf-${id}`
      await timed('insert_single', {
        operation: 'INSERT',
        table: 'PERF_ITEMS',
        rows: [{ ID: id, CODE: code, NAME: 'perf', AMOUNT: '3.14', BIG_VALUE: id, CREATED_AT: '2026-12-22T10:00:00' }],
      }, token)
      if (Date.now() < endAt) {
        insertedCodes.push(code)
      }
      await sleep(20)
    }
  })()
}

function workerNormalDelete(token, endAt) {
  return (async () => {
    while (Date.now() < endAt) {
      const code = insertedCodes.shift()
      if (!code) {
        await sleep(20)
        continue
      }
      await timed('delete_selective', {
        operation: 'DELETE',
        table: 'PERF_ITEMS',
        where: [{ column: 'CODE', op: 'eq', value: code }],
      }, token)
      await sleep(20)
    }
  })()
}

function workerNormalSelect(token, endAt) {
  return (async () => {
    while (Date.now() < endAt) {
      await timed('select_100', {
        operation: 'SELECT',
        table: 'PERF_ITEMS',
        columns: ['ID', 'CODE', 'NAME', 'AMOUNT', 'BIG_VALUE', 'CREATED_AT'],
        limit: 100,
      }, token)
      await sleep(20)
    }
  })()
}

function workerNormalUpdate(token, endAt) {
  let value = 0
  return (async () => {
    while (Date.now() < endAt) {
      value += 1
      await timed('update_selective', {
        operation: 'UPDATE',
        table: 'PERF_ITEMS',
        values: { NAME: `perf-name-${value}` },
        where: [{ column: 'ID', op: 'eq', value: 1 }],
      }, token)
      await sleep(20)
    }
  })()
}

function workerSaturated(token, endAt) {
  let value = 0
  return (async () => {
    while (Date.now() < endAt) {
      value += 1
      await timed('saturated_source_update', {
        operation: 'UPDATE',
        table: 'PERF_LOCK',
        values: { V: value },
        where: [{ column: 'ID', op: 'eq', value: 1 }],
      }, token)
    }
  })()
}

function workerManagement(endAt) {
  return (async () => {
    while (Date.now() < endAt) {
      await timedManagement()
      await sleep(1000)
    }
  })()
}

function summarize(values) {
  const sorted = [...values].sort((a, b) => a - b)
  const pct = (p) => {
    if (sorted.length === 0) return null
    return sorted[Math.max(0, Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1))]
  }
  return {
    count: sorted.length,
    minMs: sorted[0] ?? null,
    p50Ms: pct(50),
    p95Ms: pct(95),
    p99Ms: pct(99),
    maxMs: sorted[sorted.length - 1] ?? null,
  }
}

function summarizeWorkloads(endAt) {
  const result = {}
  let total = 0
  let success = 0
  let expected429 = 0
  let other = 0
  const allLatencies = []
  for (const [workload, entry] of stats.entries()) {
    const byStatus = entry.byStatus
    const successCount = byStatus['200'] || 0
    const expected = byStatus['429'] || 0
    const otherCount = entry.requested - successCount - expected
    result[workload] = {
      requested: entry.requested,
      success: successCount,
      expected429: expected,
      otherErrors: otherCount,
      statusCounts: byStatus,
      allLatency: summarize(entry.latencies),
      successLatency: summarize(entry.successLatencies),
      errorSamples: entry.errorSamples,
    }
    total += entry.requested
    success += successCount
    expected429 += expected
    other += otherCount
    allLatencies.push(...entry.latencies)
  }
  const durationSecondsActual = Math.max(0.001, (Date.now() - endAt) / 1000)
  return {
    totalRequested: total,
    success,
    expected429,
    otherErrors: other,
    throughputPerSecond: total / durationSecondsActual,
    overallLatency: summarize(allLatencies),
    byWorkload: result,
    clientConcurrency: {
      normalInsert: insertWorkers,
      normalSelect: selectWorkers,
      normalUpdate: updateWorkers,
      normalDelete: deleteWorkers,
      saturatedSource: saturatedWorkers,
      management: managementWorkers,
    },
  }
}

async function main() {
  const setupStart = Date.now()
  const loggedIn = await setupAdmin()
  setupInfo.adminUser = loggedIn.user?.username
  const token = adminState.accessToken
  const normalSource = await createDataSource(`step8-perf-normal-${Date.now()}`, 5)
  const saturatedSource = await createDataSource(`step8-perf-saturated-${Date.now()}`, 1)
  const normalToken = await createUserWorkloadToken('perf-a-' + Date.now(), normalSource.id)
  const secondUserToken = await createUserWorkloadToken('perf-b-' + Date.now(), normalSource.id)
  const saturatedToken = await createToken(
    `step8-perf-saturated-token-${Date.now()}`,
    saturatedSource.id,
    'PERF_LOCK',
    ['UPDATE'])

  setupInfo = {
    ...setupInfo,
    normalDataSourceId: normalSource.id,
    saturatedDataSourceId: saturatedSource.id,
    normalTokenId: normalToken.tokenInfo.id,
    saturatedTokenId: saturatedToken.tokenInfo.id,
    setupSeconds: (Date.now() - setupStart) / 1000,
  }

  // Keep the admin access token fresh for management probes without exposing
  // refresh cookies to the workload.
  const tokenTimer = setInterval(() => {
    refreshAdmin().catch(() => {})
  }, 20 * 60 * 1000)
  tokenTimer.unref()

  const startedAt = new Date().toISOString()
  const endAt = Date.now() + durationSeconds * 1000
  const workers = []
  for (let i = 0; i < insertWorkers; i++) {
    workers.push(workerNormalInsert(normalToken.token, 1_000_000_000, endAt))
  }
  for (let i = 0; i < selectWorkers; i++) {
    workers.push(workerNormalSelect(secondUserToken.token, endAt))
  }
  for (let i = 0; i < updateWorkers; i++) {
    workers.push(workerNormalUpdate(secondUserToken.token, endAt))
  }
  for (let i = 0; i < deleteWorkers; i++) {
    workers.push(workerNormalDelete(normalToken.token, endAt))
  }
  for (let i = 0; i < saturatedWorkers; i++) {
    workers.push(workerSaturated(saturatedToken.token, endAt))
  }
  for (let i = 0; i < managementWorkers; i++) {
    workers.push(workerManagement(endAt))
  }
  workers.push(workerTableInfo(secondUserToken.token, endAt))
  await Promise.allSettled(workers)
  const actualDurationSeconds = (Date.now() - new Date(startedAt).getTime()) / 1000
  const endedAt = new Date().toISOString()
  clearInterval(tokenTimer)
  const finalRuntime = await request('GET', '/api/admin/runtime', adminState.accessToken)

  const result = {
    label,
    node: process.version,
    baseUrl,
    targetSchema,
    startedAt,
    endedAt,
    requestedDurationSeconds: durationSeconds,
    actualDurationSeconds,
    adminLoginUser: setupInfo.adminUser,
    setup: setupInfo,
    workloads: summarizeWorkloads(Date.now() - actualDurationSeconds * 1000),
    runtimeAfter: finalRuntime.status === 200 && finalRuntime.json
      ? {
          draining: finalRuntime.json.draining,
          metrics: finalRuntime.json.metrics,
          pendingRestart: finalRuntime.json.pendingRestart,
        }
      : { status: finalRuntime.status },
  }
  fs.writeFileSync(outputPath, JSON.stringify(result, null, 2))
  console.log(`PERF_CLIENT_RESULT=${outputPath}`)
  console.log(`PERF_TOTAL_REQUESTED=${result.workloads.totalRequested}`)
}

main().catch((error) => {
  console.error(error)
  process.exitCode = 1
})
