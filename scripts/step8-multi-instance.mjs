import fs from 'node:fs'
import path from 'node:path'

const baseA = must('MULTI_BASE_A').replace(/\/$/, '')
const baseB = must('MULTI_BASE_B').replace(/\/$/, '')
const targetSchema = must('MULTI_TARGET_SCHEMA')
const mysqlHost = must('MYSQL_HOST')
const mysqlPort = must('MYSQL_PORT')
const mysqlUser = must('MYSQL_USER')
const mysqlPassword = must('MYSQL_PASSWORD')
const output = must('MULTI_OUTPUT')
const adminPassword = must('MULTI_ADMIN_PASSWORD')
const markerDir = must('MULTI_MARKER_DIR')

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const jdbcUrl = `jdbc:mysql://${mysqlHost}:${mysqlPort}/${targetSchema}`
  + '?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai'
  + '&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000'
const admin = { accessToken: null }

function must(name) {
  const value = process.env[name]
  if (value === undefined || value === '') throw new Error(`missing ${name}`)
  return value
}

async function request(base, method, route, token, body, timeoutMs = 60_000) {
  const headers = { Accept: 'application/json' }
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const response = await fetch(`${base}${route}`, {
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

async function login(base, username, password) {
  return request(base, 'POST', '/api/auth/login', null, { username, password })
}

async function setup() {
  const first = await login(baseA, 'admin', 'admin')
  if (first.status !== 200) throw new Error('first admin login failed')
  const changed = await request(baseA, 'POST', '/api/auth/change-password', first.json.accessToken, {
    oldPassword: 'admin',
    newPassword: adminPassword,
  })
  if (changed.status !== 200) throw new Error('admin password change failed')
  const loggedIn = await login(baseA, 'admin', adminPassword)
  admin.accessToken = loggedIn.json.accessToken
  const bLogin = await login(baseB, 'admin', adminPassword)
  if (bLogin.status !== 200) throw new Error('second instance admin login failed')

  const crossSession = await request(baseB, 'GET', '/api/auth/me', admin.accessToken)
  const drivers = await request(baseA, 'GET', '/api/admin/jdbc-drivers', admin.accessToken)
  const mysql = drivers.json.find((driver) => driver.code === 'mysql')
  if (!mysql) throw new Error('mysql driver not found')
  const dataSource = await request(baseA, 'POST', '/api/admin/datasources', admin.accessToken, {
    name: `step8-multi-${Date.now()}`,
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
  if (dataSource.status !== 200) throw new Error(`datasource create failed status=${dataSource.status}`)
  const tokenResponse = await request(baseA, 'POST', '/api/admin/tokens', admin.accessToken, {
    name: `step8-multi-token-${Date.now()}`,
    dataSourceId: dataSource.json.id,
    inputPluginCode: 'json',
    allowedTables: [{ catalog: null, schema: null, table: 'PERF_LOCK' }],
    allowedOperations: ['UPDATE'],
    enabled: true,
  })
  if (tokenResponse.status !== 200) throw new Error(`token create failed status=${tokenResponse.status}`)
  return {
    crossSessionStatus: crossSession.status,
    dataSourceId: dataSource.json.id,
    tokenId: tokenResponse.json.tokenInfo.id,
    rawToken: tokenResponse.json.token,
  }
}

async function callUpdate(base, token, value) {
  const started = performance.now()
  const response = await request(base, 'POST', '/api/v1/data', token, {
    operation: 'UPDATE',
    table: 'PERF_LOCK',
    values: { V: value },
    where: [{ column: 'ID', op: 'eq', value: 1 }],
  })
  return { status: response.status, code: response.json?.code || null, latencyMs: Math.round(performance.now() - started) }
}

async function waitBothActive() {
  for (let i = 0; i < 300; i++) {
    const a = await request(baseA, 'GET', '/api/admin/runtime', admin.accessToken)
    const b = await request(baseB, 'GET', '/api/admin/runtime', admin.accessToken)
    const am = a.json?.metrics
    const bm = b.json?.metrics
    if (am?.globalActive >= 1 && bm?.globalActive >= 1) {
      return { a: am, b: bm }
    }
    await sleep(100)
  }
  throw new Error('both instances did not reach active state')
}

async function updateSetting(base, token, key, value) {
  const current = await request(base, 'GET', '/api/admin/settings', token)
  if (current.status !== 200) throw new Error('settings load failed')
  const row = current.json.items.find((item) => item.key === key)
  if (!row) throw new Error(`setting missing: ${key}`)
  const response = await request(base, 'PUT', '/api/admin/settings', token, {
    version: current.json.version,
    changes: [{ key, value: String(value), version: row.version }],
  })
  if (response.status !== 200) throw new Error(`setting update failed status=${response.status}`)
  return response.json
}

async function main() {
  const setupInfo = await setup()
  const lockWait = Promise.all([
    callUpdate(baseA, setupInfo.rawToken, 601),
    callUpdate(baseB, setupInfo.rawToken, 602),
  ])
  const active = await waitBothActive()
  fs.writeFileSync(path.join(markerDir, 'multi-active'), JSON.stringify({
    aQueue: active.a.queueSize,
    bQueue: active.b.queueSize,
    aActive: active.a.globalActive,
    bActive: active.b.globalActive,
  }))
  for (let i = 0; i < 1200; i++) {
    if (fs.existsSync(path.join(markerDir, 'lock-released'))) break
    await sleep(50)
  }
  const [aUpdate, bUpdate] = await lockWait
  const perInstanceLimits = {
    a: {
      globalActive: active.a.globalActive,
      sourceActive: active.a.sourceActive,
      queueSize: active.a.queueSize,
    },
    b: {
      globalActive: active.b.globalActive,
      sourceActive: active.b.sourceActive,
      queueSize: active.b.queueSize,
    },
    aRequest: aUpdate,
    bRequest: bUpdate,
  }

  const key = 'data.execution.max-concurrency'
  const bRuntimeBefore = await request(baseB, 'GET', '/api/admin/runtime', admin.accessToken)
  const aRuntimeBefore = await request(baseA, 'GET', '/api/admin/runtime', admin.accessToken)
  const original = Number(aRuntimeBefore.json.configuration[key])
  const target = original === 10 ? 7 : 10
  await updateSetting(baseA, admin.accessToken, key, target)
  const aRuntimeAfter = await request(baseA, 'GET', '/api/admin/runtime', admin.accessToken)
  const bRuntimeAfter = await request(baseB, 'GET', '/api/admin/runtime', admin.accessToken)
  const bSettingsAfter = await request(baseB, 'GET', '/api/admin/settings', admin.accessToken)
  const bRow = bSettingsAfter.json.items.find((item) => item.key === key)
  await updateSetting(baseA, admin.accessToken, key, original)
  const configCache = {
    original,
    target,
    aEffectiveBefore: aRuntimeBefore.json.effectiveConfiguration[key],
    bEffectiveBefore: bRuntimeBefore.json.effectiveConfiguration[key],
    aEffectiveAfter: aRuntimeAfter.json.effectiveConfiguration[key],
    bEffectiveAfter: bRuntimeAfter.json.effectiveConfiguration[key],
    bPersistedValueAfter: bRow?.value,
    bEffectiveValueAfter: bRow?.effectiveValue,
    bPendingRestartAfter: bRow?.pendingRestart,
    note: 'SystemConfigService caches per instance; a save on A does not invalidate B.',
  }

  const cleanup = await Promise.all([
    request(baseA, 'POST', '/api/admin/cleanup-runs', admin.accessToken),
    request(baseB, 'POST', '/api/admin/cleanup-runs', admin.accessToken),
  ])
  const cleanupStatuses = cleanup.map((result) => result.status)

  const username = `multi-uniq-${Date.now()}`
  const [userA, userB] = await Promise.all([
    request(baseA, 'POST', '/api/admin/users', admin.accessToken, {
      username, password: 'MultiUser-9!', role: 'USER', enabled: true,
    }),
    request(baseB, 'POST', '/api/admin/users', admin.accessToken, {
      username, password: 'MultiUser-9!', role: 'USER', enabled: true,
    }),
  ])
  const uniqueUser = { username, statusA: userA.status, statusB: userB.status }

  const loginUsername = `multi-login-${Date.now()}`
  const loginUser = await request(baseA, 'POST', '/api/admin/users', admin.accessToken, {
    username: loginUsername, password: 'MultiLogin-9!', role: 'USER', enabled: true,
  })
  const failed = []
  for (let i = 0; i < 5; i++) {
    failed.push((await login(baseA, loginUsername, 'WrongPassword!')).status)
  }
  const aCorrect = await login(baseA, loginUsername, 'MultiLogin-9!')
  const bCorrect = await login(baseB, loginUsername, 'MultiLogin-9!')
  const loginFailure = {
    username: loginUsername,
    failedStatusesOnA: failed,
    correctOnA: aCorrect.status,
    correctOnB: bCorrect.status,
    note: 'LoginFailureService counters are in-memory per instance.',
  }

  const result = {
    startedAt: new Date().toISOString(),
    setup: {
      crossInstanceJwtStatus: setupInfo.crossSessionStatus,
      dataSourceId: setupInfo.dataSourceId,
      tokenId: setupInfo.tokenId,
      createdUserStatus: loginUser.status,
    },
    perInstanceLimits,
    configCache,
    cleanup: {
      statuses: cleanupStatuses,
      note: 'Each instance has its own AtomicBoolean; no cross-instance cleanup lock.',
    },
    sharedDatabaseUniqueness: uniqueUser,
    loginFailure,
    lastAdmin: {
      conclusion: 'Uses AdminMembershipGuard SELECT ... FOR UPDATE on the shared system_config row; existing LastAdminConcurrencyTests exercises two concurrent service transactions against one shared database. Two full app instances were not separately run for this specific assertion.',
    },
    finishedAt: new Date().toISOString(),
  }
  fs.writeFileSync(output, JSON.stringify(result, null, 2))
  console.log(`MULTI_INSTANCE_RESULT=${output}`)
}

main().catch((error) => {
  console.error(error)
  process.exitCode = 1
})
