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
    await new Promise((resolve) => setTimeout(resolve, 10))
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

test('old refresh response arriving after logout cannot restore session', async () => {
  const refresh = deferred()
  let refreshCalls = 0
  handler = async (request, response, body) => {
    if (request.method === 'POST' && request.url === '/api/auth/login') {
      json(response, 200, session(body.username))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/refresh') {
      refreshCalls += 1
      await refresh.promise
      json(response, 200, session('old-user'))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/logout') {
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
  await api.logout()
  assert.equal(getCurrentUser(), null)

  refresh.resolve()
  await oldRequest
  assert.equal(getCurrentUser(), null)
})

test('old refresh response arriving after a new login cannot overwrite the new session', async () => {
  const refresh = deferred()
  let refreshCalls = 0
  handler = async (request, response, body) => {
    if (request.method === 'POST' && request.url === '/api/auth/login') {
      json(response, 200, session(body.username))
      return
    }
    if (request.method === 'POST' && request.url === '/api/auth/refresh') {
      refreshCalls += 1
      await refresh.promise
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
  await api.login('new-user', 'password')
  assert.equal(getCurrentUser()?.username, 'new-user')

  refresh.resolve()
  await oldRequest
  assert.equal(getCurrentUser()?.username, 'new-user')
})

test('old refresh finally cannot clear a newer refreshPromise', async () => {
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
        json(response, 200, session('user-2'))
        return
      }
      json(response, 200, session('user-2'))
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

  await api.login('user-2', 'password')
  const second = api.listDrivers().catch((error) => error)
  await waitFor(() => refreshCalls === 2)

  refresh1.resolve()
  await first
  const third = api.listDrivers().catch((error) => error)
  await new Promise((resolve) => setTimeout(resolve, 100))
  assert.equal(refreshCalls, 2, 'the old finally must not start a third refresh')

  refresh2.resolve()
  await Promise.all([second, third])
  assert.equal(refreshCalls, 2)
  assert.equal(getCurrentUser()?.username, 'user-2')
})

test('no new refresh starts while logout is in progress', async () => {
  const logout = deferred()
  const logoutStarted = deferred()
  let refreshCalls = 0
  handler = async (request, response) => {
    if (request.method === 'POST' && request.url === '/api/auth/logout') {
      logoutStarted.resolve()
      await logout.promise
      json(response, 200, { message: '已退出' })
      return
    }
    if (request.method === 'GET' && request.url === '/api/admin/jdbc-drivers') {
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

  const logoutRequest = api.logout()
  await logoutStarted.promise
  const protectedRequest = api.listDrivers().catch((error) => error)
  await protectedRequest
  assert.equal(refreshCalls, 0)
  logout.resolve()
  await logoutRequest
})
