import fs from 'node:fs'
import path from 'node:path'

const baseUrl = must('SHUTDOWN_BASE_URL').replace(/\/$/, '')
const targetSchema = must('SHUTDOWN_TARGET_SCHEMA')
const mysqlHost = must('MYSQL_HOST')
const mysqlPort = must('MYSQL_PORT')
const mysqlUser = must('MYSQL_USER')
const mysqlPassword = must('MYSQL_PASSWORD')
const markerDir = must('SHUTDOWN_MARKER_DIR')
const output = must('SHUTDOWN_OUTPUT')
const adminPassword = must('SHUTDOWN_ADMIN_PASSWORD')

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const admin = { accessToken: null }
const jdbcUrl = `jdbc:mysql://${mysqlHost}:${mysqlPort}/${targetSchema}`
  + '?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai'
  + '&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000'

function must(name) {
  const value = process.env[name]
  if (value === undefined || value === '') throw new Error(`missing ${name}`)
  return value
}

async function request(method, route, token, body, timeoutMs = 60_000) {
  const headers = { Accept: 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await fetch(`${baseUrl}${route}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(timeoutMs),
  })
  const text = await response.text()
  let json = null
  try { json = text ? JSON.parse(text) : null } catch { json = null }
  return { status: response.status, json, text }
}

async function login(username, password) {
  const response = await request('POST', '/api/auth/login', null, { username, password })
  if (response.status !== 200) throw new Error(`login failed status=${response.status}`)
  return response.json
}

async function setup() {
  const first = await login('admin', 'admin')
  if (!first.user?.mustChangePassword) throw new Error('expected fresh admin must-change state')
  const changed = await request('POST', '/api/auth/change-password', first.accessToken, {
    oldPassword: 'admin',
    newPassword: adminPassword,
  })
  if (changed.status !== 200) throw new Error(`change-password failed status=${changed.status}`)
  admin.accessToken = (await login('admin', adminPassword)).accessToken
  const drivers = await request('GET', '/api/admin/jdbc-drivers', admin.accessToken)
  const mysql = drivers.json.find((driver) => driver.code === 'mysql')
  if (!mysql) throw new Error('mysql driver not found')
  const dataSourceResponse = await request('POST', '/api/admin/datasources', admin.accessToken, {
    name: `step8-shutdown-${Date.now()}`,
    driverId: Number(mysql.id),
    jdbcUrl,
    username: mysqlUser,
    password: mysqlPassword,
    writePolicy: 'REQUIRE_TRANSACTION',
    poolMax: 1,
    poolMin: 0,
    maxConcurrency: 1,
    connectionTimeoutMs: 3000,
    timezone: 'UTC',
    enabled: true,
  })
  if (dataSourceResponse.status !== 200) {
    throw new Error(`datasource create failed status=${dataSourceResponse.status}`)
  }
  const tokenResponse = await request('POST', '/api/admin/tokens', admin.accessToken, {
    name: `step8-shutdown-token-${Date.now()}`,
    dataSourceId: dataSourceResponse.json.id,
    inputPluginCode: 'json',
    allowedTables: [{ catalog: null, schema: null, table: 'PERF_LOCK' }],
    allowedOperations: ['UPDATE'],
    enabled: true,
  })
  if (tokenResponse.status !== 200) throw new Error(`token create failed status=${tokenResponse.status}`)
  return {
    dataSourceId: dataSourceResponse.json.id,
    tokenId: tokenResponse.json.tokenInfo.id,
    rawToken: tokenResponse.json.token,
  }
}

async function callUpdate(token, value) {
  const started = performance.now()
  try {
    const response = await request('POST', '/api/v1/data', token, {
      operation: 'UPDATE',
      table: 'PERF_LOCK',
      values: { V: value },
      where: [{ column: 'ID', op: 'eq', value: 1 }],
    }, 60_000)
    return {
      status: response.status,
      latencyMs: Math.round(performance.now() - started),
      code: response.json?.code || null,
      traceId: response.json?.traceId || null,
    }
  } catch (error) {
    return {
      status: 0,
      latencyMs: Math.round(performance.now() - started),
      code: null,
      error: String(error?.name || 'network-error'),
    }
  }
}

async function waitForActive() {
  for (let i = 0; i < 200; i++) {
    const runtime = await request('GET', '/api/admin/runtime', admin.accessToken)
    const metrics = runtime.json?.metrics
    if (metrics && metrics.globalActive >= 1) {
      return metrics
    }
    await sleep(100)
  }
  throw new Error('first request did not become active')
}

async function waitForQueued() {
  for (let i = 0; i < 200; i++) {
    const runtime = await request('GET', '/api/admin/runtime', admin.accessToken)
    const metrics = runtime.json?.metrics
    if (metrics && metrics.queueSize >= 1) {
      return metrics
    }
    await sleep(100)
  }
  throw new Error('second request did not enter the queue')
}

async function main() {
  const setupInfo = await setup()
  const inFlight = callUpdate(setupInfo.rawToken, 501)
  await waitForActive()
  const queued = callUpdate(setupInfo.rawToken, 502)
  const metrics = await waitForQueued()
  fs.writeFileSync(path.join(markerDir, 'inflight-ready'), JSON.stringify({
    queueSize: metrics.queueSize,
    globalActive: metrics.globalActive,
    at: new Date().toISOString(),
  }))
  for (let i = 0; i < 1200; i++) {
    if (fs.existsSync(path.join(markerDir, 'shutdown-requested'))) break
    await sleep(50)
  }
  const newDuringDrain = await callUpdate(setupInfo.rawToken, 503)
  const [inflightResult, queuedResult] = await Promise.all([inFlight, queued])
  const result = {
    dataSourceId: setupInfo.dataSourceId,
    tokenId: setupInfo.tokenId,
    metricsAtReady: {
      queueSize: metrics.queueSize,
      globalActive: metrics.globalActive,
      sourceActive: metrics.sourceActive,
    },
    inflight: inflightResult,
    queued: queuedResult,
    newDuringDrain,
    finishedAt: new Date().toISOString(),
  }
  fs.writeFileSync(output, JSON.stringify(result, null, 2))
  console.log(`SHUTDOWN_CLIENT_RESULT=${output}`)
}

main().catch((error) => {
  console.error(error)
  process.exitCode = 1
})
