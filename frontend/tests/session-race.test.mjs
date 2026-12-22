import http from 'node:http'
import { after, beforeEach, test } from 'node:test'
import assert from 'node:assert/strict'
import axios from 'axios'

function deferred() {
  let resolve
  let reject
  const promise = new Promise((resolvePromise, rejectPromise) => {
    resolve = resolvePromise
    reject = rejectPromise
  })
  return { promise, resolve, reject }
}

function session(username, accessToken = `access-${username}`, csrfToken = `csrf-${username}`) {
  return {
    accessToken,
    tokenType: 'Bearer',
    expiresIn: 1800,
    csrfToken,
    user: {
      id: '1',
      username,
      role: 'ADMIN',
      enabled: true,
      mustChangePassword: false,
    },
  }
}

function json(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json' })
  response.end(JSON.stringify(body))
}

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

async function capture(promise) {
  try {
    return { ok: true, value: await promise }
  } catch (error) {
    return { ok: false, error }
  }
}

let handler = async () => {
  throw new Error('test handler not configured')
}

const sockets = new Set()
const server = http.createServer(async (request, response) => {
  try {
    const chunks = []
    for await (const chunk of request) {
      chunks.push(chunk)
    }
    const raw = Buffer.concat(chunks).toString('utf8')
    const body = raw ? JSON.parse(raw) : null
    await handler(request, response, body)
  } catch (error) {
    if (!response.headersSent) {
      json(response, 500, { code: 'TEST_ERROR', message: error.message })
    }
  }
})
server.on('connection', (socket) => sockets.add(socket))
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve))
axios.defaults.baseURL = `http://127.0.0.1:${server.address().port}`

globalThis.document = { cookie: 'csrf_token=test-csrf' }
globalThis.window = { location: { hash: '#/login' } }

const { api, clearSession, getCurrentUser } = await import('../src/api.js')

async function waitFor(condition, timeout = 3000) {
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    if (condition()) {
      return
    }
    await delay(10)
  }
  throw new Error('timed out waiting for condition')
}

beforeEach(() => {
  clearSession()
  globalThis.document.cookie = 'csrf_token=test-csrf'
  globalThis.window.location.hash = '#/login'
})

after(async () => {
  await new Promise((resolve) => {
    for (const socket of sockets) {
      socket.destroy()
    }
    server.close(resolve)
  })
})

test('logout waits for an in-flight refresh before sending and stale refresh cannot restore session', { timeout: 6000 }, async () => {
  const refresh = deferred()
  let refreshCalls = 0
  let logoutCalls = 0
  const events = []
  handler = async (request, response, body) => {
    if (request.method === 'POST' && request.url === '/api/auth/login') {
      json(response, 200, session(body.username))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/refresh') {
      refreshCalls += 1
      await refresh.promise
      events.push('refresh-response')
      json(response, 200, session('old-user'))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/logout') {
      logoutCalls += 1
      events.push('logout-request')
      json(response, 200, { message: '已退出' })
      return
    }
    if (request.method === 'GET' && request.url === '/api/admin/jdbc-drivers') {
      json(response, 401, { code: 'UNAUTHENTICATED', message: 'expired' })
      return
    }
    json(response, 500, { code: 'TEST_ERROR', message: `unexpected ${request.method} ${request.url}` })
  }

  await api.login('old-user', 'password')
  const oldRequest = api.listDrivers().catch((error) => error)
  await waitFor(() => refreshCalls === 1)
  const logoutRequest = api.logout()
  await delay(50)
  assert.equal(logoutCalls, 0, 'logout must wait for the in-flight refresh')

  refresh.resolve()
  await logoutRequest
  await oldRequest
  assert.equal(getCurrentUser(), null)
  assert.equal(logoutCalls, 1)
  assert.ok(events.indexOf('refresh-response') < events.indexOf('logout-request'))
})

test('login waits for an in-flight refresh before sending and stale refresh cannot overwrite the new session', { timeout: 6000 }, async () => {
  const refresh = deferred()
  let refreshCalls = 0
  let loginCalls = 0
  const events = []
  handler = async (request, response, body) => {
    if (request.method === 'POST' && request.url === '/api/auth/login') {
      loginCalls += 1
      events.push(`login-request:${body.username}`)
      json(response, 200, session(body.username))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/refresh') {
      refreshCalls += 1
      await refresh.promise
      events.push('refresh-response')
      json(response, 200, session('old-user'))
      return
    }
    if (request.method === 'GET' && request.url === '/api/admin/jdbc-drivers') {
      json(response, 401, { code: 'UNAUTHENTICATED', message: 'expired' })
      return
    }
    json(response, 500, { code: 'TEST_ERROR', message: `unexpected ${request.method} ${request.url}` })
  }

  await api.login('old-user', 'password')
  const oldRequest = api.listDrivers().catch((error) => error)
  await waitFor(() => refreshCalls === 1)
  const newLogin = api.login('new-user', 'password')
  await delay(50)
  assert.equal(loginCalls, 1, 'the replacement login must wait for the in-flight refresh')

  refresh.resolve()
  const loggedIn = await newLogin
  await oldRequest
  assert.equal(loggedIn.user.username, 'new-user')
  assert.equal(getCurrentUser()?.username, 'new-user')
  assert.ok(events.indexOf('refresh-response') < events.lastIndexOf('login-request:new-user'))
})

test('a concurrent login and logout are serialized and logout wins', { timeout: 6000 }, async () => {
  const login = deferred()
  let loginCalls = 0
  let logoutCalls = 0
  const events = []
  handler = async (request, response, body) => {
    if (request.method === 'POST' && request.url === '/api/auth/login') {
      loginCalls += 1
      events.push(`login-request:${body.username}`)
      await login.promise
      events.push('login-response')
      json(response, 200, session(body.username))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/logout') {
      logoutCalls += 1
      events.push('logout-request')
      json(response, 200, { message: '已退出' })
      return
    }
    json(response, 500, { code: 'TEST_ERROR', message: `unexpected ${request.method} ${request.url}` })
  }

  const loginRequest = capture(api.login('user-1', 'password'))
  await waitFor(() => loginCalls === 1)
  const logoutRequest = api.logout()
  await delay(50)
  assert.equal(logoutCalls, 0, 'logout must wait for the in-flight login')

  login.resolve()
  const loginResult = await loginRequest
  await logoutRequest
  assert.equal(loginResult.ok, false, 'logout supersedes the queued login session')
  assert.equal(getCurrentUser(), null)
  assert.equal(logoutCalls, 1)
  assert.ok(events.indexOf('login-response') < events.indexOf('logout-request'))
})

test('no new refresh starts while a session transition is in progress', { timeout: 6000 }, async () => {
  const login = deferred()
  const logout = deferred()
  let refreshCalls = 0
  let loginCalls = 0
  let logoutCalls = 0
  handler = async (request, response, body) => {
    if (request.method === 'POST' && request.url === '/api/auth/login') {
      loginCalls += 1
      await login.promise
      json(response, 200, session(body.username))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/logout') {
      logoutCalls += 1
      await logout.promise
      json(response, 200, { message: '已退出' })
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/refresh') {
      refreshCalls += 1
      json(response, 200, session('unexpected'))
      return
    }
    if (request.method === 'GET' && request.url === '/api/admin/jdbc-drivers') {
      json(response, 401, { code: 'UNAUTHENTICATED', message: 'expired' })
      return
    }
    json(response, 500, { code: 'TEST_ERROR', message: `unexpected ${request.method} ${request.url}` })
  }

  const loginRequest = api.login('user-for-login', 'password')
  await waitFor(() => loginCalls === 1)
  await capture(api.listDrivers())
  assert.equal(refreshCalls, 0, 'no refresh may start during login')
  login.resolve()
  await loginRequest
  assert.equal(getCurrentUser()?.username, 'user-for-login')

  const logoutRequest = api.logout()
  await waitFor(() => logoutCalls === 1)
  await capture(api.listDrivers())
  assert.equal(refreshCalls, 0, 'no refresh may start during logout')
  logout.resolve()
  await logoutRequest
  assert.equal(getCurrentUser(), null)
})

test('change-password waits for an in-flight refresh and closes with logout', { timeout: 6000 }, async () => {
  const refresh = deferred()
  let refreshCalls = 0
  let changeCalls = 0
  const events = []
  handler = async (request, response, body) => {
    if (request.method === 'POST' && request.url === '/api/auth/login') {
      json(response, 200, session(body.username))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/refresh') {
      refreshCalls += 1
      await refresh.promise
      events.push('refresh-response')
      json(response, 200, session('user-1'))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/change-password') {
      changeCalls += 1
      events.push('change-request')
      json(response, 200, { message: '密码已修改' })
      return
    }
    if (request.method === 'GET' && request.url === '/api/admin/jdbc-drivers') {
      json(response, 401, { code: 'UNAUTHENTICATED', message: 'expired' })
      return
    }
    json(response, 500, { code: 'TEST_ERROR', message: `unexpected ${request.method} ${request.url}` })
  }

  await api.login('user-1', 'password')
  const oldRequest = api.listDrivers().catch((error) => error)
  await waitFor(() => refreshCalls === 1)
  const changeRequest = api.changePassword('old-password', 'new-password')
  await delay(50)
  assert.equal(changeCalls, 0, 'change-password must wait for the in-flight refresh')

  refresh.resolve()
  await changeRequest
  await oldRequest
  assert.equal(changeCalls, 1)
  assert.equal(getCurrentUser(), null)
  assert.ok(events.indexOf('refresh-response') < events.indexOf('change-request'))
})

test('change-password 401 does not start a nested refresh', { timeout: 6000 }, async () => {
  let refreshCalls = 0
  handler = async (request, response, body) => {
    if (request.method === 'POST' && request.url === '/api/auth/login') {
      json(response, 200, session(body.username))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/change-password') {
      json(response, 401, { code: 'UNAUTHENTICATED', message: 'expired' })
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/refresh') {
      refreshCalls += 1
      json(response, 200, session('unexpected'))
      return
    }
    json(response, 500, { code: 'TEST_ERROR', message: `unexpected ${request.method} ${request.url}` })
  }

  await api.login('user-1', 'password')
  const result = await capture(api.changePassword('old-password', 'new-password'))
  assert.equal(result.ok, false)
  assert.equal(refreshCalls, 0)
  assert.equal(getCurrentUser()?.username, 'user-1')
})

test('an old refresh finally cannot clear a newer refreshPromise', { timeout: 6000 }, async () => {
  const refresh1 = deferred()
  const refresh2 = deferred()
  let refreshCalls = 0
  handler = async (request, response, body) => {
    if (request.method === 'POST' && request.url === '/api/auth/login') {
      json(response, 200, session(body.username))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/refresh') {
      refreshCalls += 1
      if (refreshCalls === 1) {
        await refresh1.promise
        json(response, 200, session('user-1'))
        return
      }
      if (refreshCalls === 2) {
        await refresh2.promise
        json(response, 200, session('user-1'))
        return
      }
      json(response, 200, session('unexpected'))
      return
    }
    if (request.method === 'GET' && request.url === '/api/admin/jdbc-drivers') {
      json(response, 401, { code: 'UNAUTHENTICATED', message: 'expired' })
      return
    }
    json(response, 500, { code: 'TEST_ERROR', message: `unexpected ${request.method} ${request.url}` })
  }

  await api.login('user-1', 'password')
  const first = api.listDrivers().catch((error) => error)
  await waitFor(() => refreshCalls === 1)

  clearSession()
  const second = api.listDrivers().catch((error) => error)
  await delay(50)
  assert.equal(refreshCalls, 1, 'the second refresh waits behind the first')

  refresh1.resolve()
  await first
  await waitFor(() => refreshCalls === 2)
  const third = api.listDrivers().catch((error) => error)
  await delay(100)
  assert.equal(refreshCalls, 2, 'the old finally must not clear the newer refreshPromise')

  refresh2.resolve()
  await Promise.all([second, third])
  assert.equal(getCurrentUser()?.username, 'user-1')
})
