/**
 * Manual real-browser verification of Step 3 cookie/session ordering.
 *
 * Preconditions:
 * - Backend jar running on http://127.0.0.1:3317 with a fresh isolated
 *   metadata database and initial administrator `admin/admin`.
 * - Edge headless running with remote debugging on 127.0.0.1:9222.
 *
 * The script starts a reverse proxy on 127.0.0.1:3316 that serves the real
 * frontend build and API through the backend, but can hold the /api/auth/refresh
 * response before the browser sees its Set-Cookie headers. It creates two
 * disposable local ADMIN accounts via the API and drives the UI with CDP.
 * No production connection or credential is used.
 */
import http from 'node:http'

const BACKEND = process.env.COOKIE_TEST_BACKEND || 'http://127.0.0.1:3317'
const backendUrl = new URL(BACKEND)
const PROXY_PORT = Number(process.env.COOKIE_TEST_PROXY_PORT || 3316)
const APP = `http://127.0.0.1:${PROXY_PORT}`
const EDGE_CDP = process.env.COOKIE_TEST_EDGE_CDP || 'http://127.0.0.1:9222'

const adminUsername = 'admin'
const adminPassword = 'CookieE2E-Admin1!'
const admin2Username = 'e2e-admin2'
const admin2Initial = 'CookieE2E-Init2!'
const admin2Password = 'CookieE2E-Admin2!'

function deferred() {
  let resolve
  let reject
  const promise = new Promise((resolvePromise, rejectPromise) => {
    resolve = resolvePromise
    reject = rejectPromise
  })
  return { promise, resolve, reject }
}

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

async function withTimeout(promise, timeout, label) {
  return Promise.race([
    promise,
    delay(timeout).then(() => {
      throw new Error(`timed out: ${label}`)
    }),
  ])
}

const events = []
let fakeDrivers401 = false
let refreshHold = null

function armFakeDrivers401() {
  fakeDrivers401 = true
}

function armRefreshHold() {
  const held = deferred()
  const release = deferred()
  refreshHold = { held, release, armed: true }
  return {
    held: held.promise,
    release: () => release.resolve(),
  }
}

const proxy = http.createServer((request, response) => {
  const url = request.url || '/'
  const pathname = new URL(url, APP).pathname
  if (request.method === 'GET'
      && ['/api/admin/jdbc-drivers', '/api/admin/jdbc-drivers/page'].includes(pathname)
      && fakeDrivers401) {
    fakeDrivers401 = false
    events.push('fake-401-drivers')
    response.writeHead(401, { 'Content-Type': 'application/json' })
    response.end(JSON.stringify({ code: 'UNAUTHENTICATED', message: 'expired' }))
    return
  }
  if (url === '/api/auth/login') {
    events.push('login-request')
  } else if (url === '/api/auth/logout') {
    events.push('logout-request')
  } else if (url === '/api/auth/refresh') {
    events.push('refresh-request')
  } else if (url === '/api/auth/change-password') {
    events.push('change-password-request')
  }

  const upstream = http.request(
    {
      hostname: backendUrl.hostname,
      port: backendUrl.port || 80,
      path: url,
      method: request.method,
      headers: request.headers,
    },
    (upstreamResponse) => {
      const holdRefresh = url === '/api/auth/refresh' && refreshHold?.armed
      if (!holdRefresh) {
        response.writeHead(upstreamResponse.statusCode || 502, upstreamResponse.headers)
        upstreamResponse.pipe(response)
        return
      }

      const chunks = []
      upstreamResponse.on('data', (chunk) => chunks.push(chunk))
      upstreamResponse.on('end', async () => {
        const hold = refreshHold
        refreshHold = null
        hold.armed = false
        events.push('refresh-held')
        hold.held.resolve()
        await hold.release.promise
        events.push('refresh-released')
        response.writeHead(upstreamResponse.statusCode || 502, upstreamResponse.headers)
        response.end(Buffer.concat(chunks))
      })
    }
  )
  upstream.on('error', (error) => {
    if (!response.headersSent) {
      response.writeHead(502, { 'Content-Type': 'application/json' })
      response.end(JSON.stringify({ code: 'PROXY_ERROR', message: error.message }))
    }
  })
  request.pipe(upstream)
})

await new Promise((resolve) => proxy.listen(PROXY_PORT, '127.0.0.1', resolve))

async function backendJson(path, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  const response = await fetch(BACKEND + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const text = await response.text()
  let data
  try {
    data = text ? JSON.parse(text) : null
  } catch {
    data = text
  }
  if (!response.ok) {
    throw new Error(`${method} ${path} failed: ${response.status}`)
  }
  return data
}

const initialLogin = await backendJson('/api/auth/login', {
  method: 'POST',
  body: { username: adminUsername, password: 'admin' },
})
await backendJson('/api/auth/change-password', {
  method: 'POST',
  token: initialLogin.accessToken,
  body: { oldPassword: 'admin', newPassword: adminPassword },
})
const adminLogin = await backendJson('/api/auth/login', {
  method: 'POST',
  body: { username: adminUsername, password: adminPassword },
})
await backendJson('/api/admin/users', {
  method: 'POST',
  token: adminLogin.accessToken,
  body: {
    username: admin2Username,
    password: admin2Initial,
    role: 'ADMIN',
    enabled: true,
  },
})
const admin2InitialLogin = await backendJson('/api/auth/login', {
  method: 'POST',
  body: { username: admin2Username, password: admin2Initial },
})
await backendJson('/api/auth/change-password', {
  method: 'POST',
  token: admin2InitialLogin.accessToken,
  body: { oldPassword: admin2Initial, newPassword: admin2Password },
})
const admin2Verify = await backendJson('/api/auth/login', {
  method: 'POST',
  body: { username: admin2Username, password: admin2Password },
})
if (admin2Verify.user?.username !== admin2Username) {
  throw new Error('admin2 setup verification failed')
}

class CdpClient {
  constructor(url) {
    this.url = url
    this.nextId = 1
    this.pending = new Map()
  }

  async connect() {
    this.ws = new WebSocket(this.url)
    await new Promise((resolve, reject) => {
      this.ws.addEventListener('open', resolve, { once: true })
      this.ws.addEventListener('error', reject, { once: true })
    })
    this.ws.addEventListener('message', (event) => {
      const message = JSON.parse(event.data)
      if (!message.id) return
      const pending = this.pending.get(message.id)
      if (!pending) return
      this.pending.delete(message.id)
      if (message.error) pending.reject(new Error(JSON.stringify(message.error)))
      else pending.resolve(message.result)
    })
  }

  send(method, params = {}) {
    const id = this.nextId++
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject })
      this.ws.send(JSON.stringify({ id, method, params }))
    })
  }
}

async function pageTarget() {
  const list = await (await fetch(`${EDGE_CDP}/json/list`)).json()
  return list.find((item) => item.type === 'page' && item.url.startsWith(APP))
    || list.find((item) => item.type === 'page' && item.url === 'about:blank')
    || list.find((item) => item.type === 'page')
}

const target = await pageTarget()
const cdp = new CdpClient(target.webSocketDebuggerUrl)
await cdp.connect()
await cdp.send('Page.enable')
await cdp.send('Runtime.enable')
await cdp.send('Network.enable')
await cdp.send('Network.clearBrowserCookies')
await cdp.send('Network.clearBrowserCache')
await cdp.send('Page.bringToFront')
await cdp.send('Emulation.setFocusEmulationEnabled', { enabled: true })

async function evaluate(expression) {
  const result = await cdp.send('Runtime.evaluate', {
    expression,
    awaitPromise: true,
    returnByValue: true,
    userGesture: true,
  })
  if (result.exceptionDetails) {
    throw new Error(result.exceptionDetails.exception?.description || result.exceptionDetails.text || 'evaluation failed')
  }
  return result.result.value
}

async function waitUntil(description, expression, timeout = 20000) {
  const deadline = Date.now() + timeout
  while (Date.now() < deadline) {
    try {
      if (await evaluate(expression)) return
    } catch {
      // Execution context may be replaced while navigating.
    }
    await delay(200)
  }
  throw new Error(`timed out: ${description}`)
}

async function injectHelpers() {
  await evaluate(`(() => {
    window.__e2e = {
      setField(label, value) {
        const item = [...document.querySelectorAll('.el-form-item')]
          .find((el) => el.querySelector('.el-form-item__label')?.textContent.trim() === label)
        if (!item) throw new Error('field not found: ' + label)
        const input = item.querySelector('input')
        if (!input) throw new Error('input not found: ' + label)
        const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set
        setter.call(input, value)
        input.dispatchEvent(new Event('input', { bubbles: true }))
        input.dispatchEvent(new Event('change', { bubbles: true }))
        return true
      },
      clickButton(text) {
        const buttons = [...document.querySelectorAll('button')]
          .filter((button) => button.offsetParent !== null && !button.disabled && button.textContent.trim() === text)
        if (!buttons.length) throw new Error('button not found: ' + text)
        buttons[buttons.length - 1].click()
        return true
      },
      username() {
        return document.querySelector('.username')?.textContent.trim() || ''
      },
    }
    return true
  })()`)
}

async function navigate(url) {
  await cdp.send('Page.navigate', { url })
}

async function reload() {
  await cdp.send('Page.reload', { ignoreCache: true })
}

async function login(username, password) {
  await injectHelpers()
  await evaluate(`window.__e2e.setField('用户名', '${username}')`)
  await evaluate(`window.__e2e.setField('密码', '${password}')`)
  await evaluate("window.__e2e.clickButton('登录')")
}

const results = []
function record(step, detail = '') {
  results.push(detail ? `${step}: ${detail}` : step)
  console.log(detail ? `PASS ${step} - ${detail}` : `PASS ${step}`)
}

await navigate(`${APP}/#/login`)
await waitUntil('login page', "document.readyState === 'complete' && document.body.innerText.includes('账号登录')")
await login(adminUsername, adminPassword)
await waitUntil('admin initial page', "location.hash === '#/datasources' && document.querySelector('.username')?.textContent.trim() === 'admin'")
record('browser-login-admin1', 'admin login succeeded')

const firstHold = armRefreshHold()
armFakeDrivers401()
const firstMark = events.length
await evaluate("location.hash = '#/drivers'")
await withTimeout(firstHold.held, 10000, 'first refresh hold')
if (!events.slice(firstMark).includes('fake-401-drivers') || !events.slice(firstMark).includes('refresh-request')) {
  throw new Error('expected fake 401 and a refresh request')
}
record('old-refresh-in-flight', 'refresh response is held by the test proxy')

await evaluate("location.hash = '#/login'")
await waitUntil('login page during held refresh', "location.hash === '#/login' && document.body.innerText.includes('账号登录')")
const switchMark = events.length
await login(admin2Username, admin2Password)
await delay(300)
if (events.slice(switchMark).includes('login-request')) {
  throw new Error('login was sent before the old refresh response was released')
}
record('login-waits-for-refresh', 'no login request reached the proxy while refresh was held')

firstHold.release()
await waitUntil('new admin page after login', `location.hash === '#/datasources' && document.querySelector('.username')?.textContent.trim() === '${admin2Username}'`, 20000)
const firstLoginIndex = events.lastIndexOf('login-request')
const firstReleaseIndex = events.lastIndexOf('refresh-released')
if (firstReleaseIndex < 0 || firstLoginIndex < 0 || firstReleaseIndex >= firstLoginIndex) {
  throw new Error('login was not sent after refresh release')
}
record('old-refresh-released-before-login', `release index ${firstReleaseIndex}, login index ${firstLoginIndex}`)

await reload()
await waitUntil('new admin after page refresh', `location.hash === '#/datasources' && document.querySelector('.username')?.textContent.trim() === '${admin2Username}'`, 20000)
record('cookie-switch-survives-page-refresh', `browser restored ${admin2Username}`)
await injectHelpers()

const secondHold = armRefreshHold()
armFakeDrivers401()
await evaluate("location.hash = '#/drivers'")
await withTimeout(secondHold.held, 10000, 'second refresh hold')
record('old-refresh-in-flight-before-logout', 'refresh response is held by the test proxy')

const logoutMark = events.length
await evaluate("window.__e2e.clickButton('退出登录')")
await delay(300)
if (events.slice(logoutMark).includes('logout-request')) {
  throw new Error('logout was sent before the old refresh response was released')
}
record('logout-waits-for-refresh', 'no logout request reached the proxy while refresh was held')

secondHold.release()
await waitUntil('login page after logout', "location.hash === '#/login' && document.body.innerText.includes('账号登录')", 20000)
const logoutIndex = events.lastIndexOf('logout-request')
const secondReleaseIndex = events.lastIndexOf('refresh-released')
if (secondReleaseIndex < 0 || logoutIndex < 0 || secondReleaseIndex >= logoutIndex) {
  throw new Error('logout was not sent after refresh release')
}
record('logout-after-refresh-release', `release index ${secondReleaseIndex}, logout index ${logoutIndex}`)

await navigate(`${APP}/?postLogout=1#/datasources`)
await waitUntil('logged out after full reload', "location.hash === '#/login' && document.body.innerText.includes('账号登录')", 20000)
record('logout-survives-full-page-reload', 'protected route redirected to login after reload')

console.log('E2E_RESULT=PASS')
console.log(`SUMMARY=${results.length} checks`)
cdp.ws.close()
proxy.closeAllConnections?.()
await new Promise((resolve) => proxy.close(resolve))
