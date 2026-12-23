import axios from 'axios'

const authClient = axios.create({
  withCredentials: true,
})

const client = axios.create({
  withCredentials: true,
})

let accessToken = null
let currentUser = null
let csrfToken = null
let sessionGeneration = 0
let sessionTransitionCount = 0
let refreshPromise = null
let cookieWriteQueue = Promise.resolve()

function readCookie(name) {
  const prefix = `${name}=`
  for (const part of document.cookie.split(';')) {
    const item = part.trim()
    if (item.startsWith(prefix)) {
      return decodeURIComponent(item.slice(prefix.length))
    }
  }
  return ''
}

function csrfHeaders(fallbackToken = csrfToken) {
  const value = readCookie('csrf_token') || fallbackToken
  return value ? { 'X-CSRF-Token': value } : {}
}

function enqueueCookieWrite(task) {
  const result = cookieWriteQueue.then(task, task)
  cookieWriteQueue = result.catch(() => {})
  return result
}

function setSession(data) {
  accessToken = data.accessToken || null
  currentUser = data.user || currentUser
  csrfToken = data.csrfToken || readCookie('csrf_token') || null
}

export function clearSession() {
  sessionGeneration += 1
  accessToken = null
  currentUser = null
  csrfToken = null
  refreshPromise = null
  if (typeof window !== 'undefined' && typeof window.dispatchEvent === 'function') {
    window.dispatchEvent(new CustomEvent('app-session-cleared'))
  }
}

export function getCurrentUser() {
  return currentUser
}

export function getSessionGeneration() {
  return sessionGeneration
}

function redirectToLogin() {
  const hash = window.location.hash
  if (!hash.startsWith('#/login')) {
    window.location.hash = '#/login'
  }
}

function transitionError() {
  const error = new Error('会话正在切换')
  error.sessionTransition = true
  return error
}

async function refreshSession() {
  if (sessionTransitionCount > 0) {
    throw transitionError()
  }
  if (!refreshPromise) {
    const generation = sessionGeneration
    const fallbackCsrf = csrfToken
    const promise = enqueueCookieWrite(async () => {
      const { data } = await authClient.post('/api/auth/refresh', null, {
        headers: csrfHeaders(fallbackCsrf),
      })
      if (generation !== sessionGeneration) {
        throw new Error('刷新结果已失效')
      }
      setSession(data)
      return data
    }).finally(() => {
      if (refreshPromise === promise) {
        refreshPromise = null
      }
    })
    refreshPromise = promise
  }
  return refreshPromise
}

client.interceptors.request.use((config) => {
  config._authTokenUsed = accessToken
  config._sessionGeneration = sessionGeneration
  if (accessToken) {
    config.headers.Authorization = `Bearer ${accessToken}`
  }
  return config
})

client.interceptors.response.use(
  (response) => response,
  async (error) => {
    const status = error.response?.status
    const original = error.config
    if (status !== 401 || !original || original._authRetry || original._skipAuthRefresh) {
      return Promise.reject(error)
    }
    const requestGeneration = original._sessionGeneration
    if (requestGeneration !== sessionGeneration) {
      // The request belongs to a session that has already been cleared or
      // replaced. It must not refresh or clear the newer session.
      return Promise.reject(error)
    }
    const method = (original.method || 'get').toLowerCase()
    const safeMethod = ['get', 'head', 'options'].includes(method)
    const usedToken = original._authTokenUsed || null

    // Another concurrent request already refreshed the token. Reuse that
    // result instead of rotating the refresh token a second time.
    if (accessToken && usedToken !== accessToken) {
      if (!safeMethod) {
        return Promise.reject(error)
      }
      original._authRetry = true
      original.headers.Authorization = `Bearer ${accessToken}`
      return client(original)
    }

    try {
      await refreshSession()
    } catch (refreshError) {
      if (!refreshError?.sessionTransition && requestGeneration === sessionGeneration) {
        clearSession()
        redirectToLogin()
      }
      return Promise.reject(refreshError)
    }
    if (!safeMethod) {
      // Writes, deletes and uploads must be retried explicitly by the caller.
      return Promise.reject(error)
    }
    original._authRetry = true
    original.headers.Authorization = `Bearer ${accessToken}`
    return client(original)
  }
)

export function errorMessage(error) {
  return error?.response?.data?.message || error?.message || '请求失败'
}

export function errorStatus(error) {
  return error?.response?.status || 0
}

export function errorCode(error) {
  return error?.response?.data?.code || ''
}

export const api = {
  async login(username, password) {
    sessionTransitionCount += 1
    clearSession()
    const generation = sessionGeneration
    return enqueueCookieWrite(async () => {
      try {
        const { data } = await authClient.post('/api/auth/login', { username, password })
        if (generation !== sessionGeneration) {
          throw new Error('登录会话状态已变化')
        }
        setSession(data)
        return data
      } finally {
        sessionTransitionCount -= 1
      }
    })
  },

  async logout() {
    const fallbackCsrf = csrfToken
    sessionTransitionCount += 1
    clearSession()
    return enqueueCookieWrite(async () => {
      try {
        await authClient.post('/api/auth/logout', null, {
          headers: csrfHeaders(fallbackCsrf),
        })
      } finally {
        sessionTransitionCount -= 1
      }
    })
  },

  async me() {
    const generation = sessionGeneration
    const { data } = await client.get('/api/auth/me')
    if (generation !== sessionGeneration) {
      throw new Error('会话状态已变化')
    }
    currentUser = data
    return data
  },

  async publicConfig() {
    const { data } = await authClient.get('/api/auth/public-config')
    return data
  },

  async register(username, password) {
    const { data } = await authClient.post('/api/auth/register', { username, password })
    return data
  },

  async changePassword(oldPassword, newPassword) {
    sessionTransitionCount += 1
    return enqueueCookieWrite(async () => {
      try {
        const { data } = await client.post(
          '/api/auth/change-password',
          { oldPassword, newPassword },
          { _skipAuthRefresh: true }
        )
        clearSession()
        return data
      } finally {
        sessionTransitionCount -= 1
      }
    })
  },

  async listDrivers() {
    const { data } = await client.get('/api/admin/jdbc-drivers')
    return data
  },

  async listDriversPage(params = {}) {
    const { data } = await client.get('/api/admin/jdbc-drivers/page', { params })
    return data
  },

  async uploadDriver(formData) {
    const { data } = await client.post('/api/admin/jdbc-drivers/upload', formData)
    return data
  },

  async updateDriver(id, payload) {
    const { data } = await client.put(`/api/admin/jdbc-drivers/${id}`, payload)
    return data
  },

  async deleteDriver(id) {
    const { data } = await client.delete(`/api/admin/jdbc-drivers/${id}`)
    return data
  },

  async listDatasources() {
    const { data } = await client.get('/api/admin/datasources')
    return data
  },

  async listDatasourcesPage(params = {}) {
    const { data } = await client.get('/api/admin/datasources/page', { params })
    return data
  },

  async createDatasource(payload) {
    const { data } = await client.post('/api/admin/datasources', payload)
    return data
  },

  async updateDatasource(id, payload) {
    const { data } = await client.put(`/api/admin/datasources/${id}`, payload)
    return data
  },

  async deleteDatasource(id) {
    const { data } = await client.delete(`/api/admin/datasources/${id}`)
    return data
  },

  async testConnection(payload) {
    const { data } = await client.post('/api/admin/datasources/test', payload)
    return data
  },

  async testSavedDatasource(id) {
    const { data } = await client.post(`/api/admin/datasources/${id}/test`)
    return data
  },

  async listTables(datasourceId, params = {}) {
    const { data } = await client.get(`/api/admin/datasources/${datasourceId}/tables`, { params })
    return data.tables || []
  },

  async listColumns(datasourceId, table, params = {}) {
    const { data } = await client.get(`/api/admin/datasources/${datasourceId}/columns`, {
      params: { ...params, table },
    })
    return data.columns || []
  },

  async listInputPlugins() {
    const { data } = await client.get('/api/admin/input-plugins')
    return data
  },

  async listTokens() {
    const { data } = await client.get('/api/admin/tokens')
    return data
  },

  async listTokensPage(params = {}) {
    const { data } = await client.get('/api/admin/tokens/page', { params })
    return data
  },

  async getToken(id) {
    const { data } = await client.get(`/api/admin/tokens/${id}`)
    return data
  },

  async createToken(payload) {
    const { data } = await client.post('/api/admin/tokens', payload)
    return data
  },

  async updateToken(id, payload) {
    const { data } = await client.put(`/api/admin/tokens/${id}`, payload)
    return data
  },

  async deleteTokens(ids) {
    const { data } = await client.post('/api/admin/tokens/delete', { ids })
    return data
  },
  async revokeToken(id) {
    const { data } = await client.delete(`/api/admin/tokens/${id}`)
    return data
  },

  async rotateToken(id) {
    const { data } = await client.post(`/api/admin/tokens/${id}/rotate`)
    return data
  },

  // Legacy API Key endpoints remain compatible with the old /api/insert flow.
  async listApiKeys() {
    const { data } = await client.get('/api/admin/api-keys')
    return data
  },

  async listApiKeysPage(params = {}) {
    const { data } = await client.get('/api/admin/api-keys/page', { params })
    return data
  },

  async createApiKey(payload) {
    const { data } = await client.post('/api/admin/api-keys', payload)
    return data
  },

  async updateApiKey(id, payload) {
    const { data } = await client.put(`/api/admin/api-keys/${id}`, payload)
    return data
  },

  async deleteApiKey(id) {
    const { data } = await client.delete(`/api/admin/api-keys/${id}`)
    return data
  },

  async listLogs(limit = 200) {
    const { data } = await client.get('/api/admin/logs', { params: { limit } })
    return data
  },

  async listLogsPage(params = {}) {
    const { data } = await client.get('/api/admin/logs/page', { params })
    return data
  },

  async listDataCallLogs(params = {}) {
    const { data } = await client.get('/api/admin/data-call-logs', { params })
    return data
  },

  async listSettings() {
    const { data } = await client.get('/api/admin/settings')
    return data
  },

  async updateSettings(version, changes) {
    const { data } = await client.put('/api/admin/settings', { version, changes })
    return data
  },

  async getDataRuntime() {
    const { data } = await client.get('/api/admin/runtime')
    return data
  },

  async listAuditLogs(params = {}) {
    const { data } = await client.get('/api/admin/audit-logs', { params })
    return data
  },

  async listCleanupRuns(params = {}) {
    const { data } = await client.get('/api/admin/cleanup-runs', { params })
    return data
  },

  async runCleanup() {
    const { data } = await client.post('/api/admin/cleanup-runs')
    return data
  },

  async listUsers() {
    const { data } = await client.get('/api/admin/users')
    return data
  },

  async listUsersPage(params = {}) {
    const { data } = await client.get('/api/admin/users/page', { params })
    return data
  },

  async createUser(payload) {
    const { data } = await client.post('/api/admin/users', payload)
    return data
  },

  async updateUser(id, payload) {
    const { data } = await client.put(`/api/admin/users/${id}`, payload)
    return data
  },

  async resetUserPassword(id, newPassword) {
    const { data } = await client.post(`/api/admin/users/${id}/reset-password`, { newPassword })
    return data
  },

  async listUserGrants(userId, params = {}) {
    const { data } = await client.get(`/api/admin/users/${userId}/data-source-grants`, { params })
    return data
  },

  async createUserGrant(userId, payload) {
    const { data } = await client.post(`/api/admin/users/${userId}/data-source-grants`, payload)
    return data
  },

  async getGrant(id) {
    const { data } = await client.get(`/api/admin/data-source-grants/${id}`)
    return data
  },

  async updateGrant(id, payload) {
    const { data } = await client.put(`/api/admin/data-source-grants/${id}`, payload)
    return data
  },

  async revokeGrant(id, version) {
    const { data } = await client.post(`/api/admin/data-source-grants/${id}/revoke`, { version })
    return data
  },

  async listMyDataSources() {
    const { data } = await client.get('/api/me/data-sources')
    return data.items || []
  },

  async listMyTables(dataSourceId, params = {}) {
    const { data } = await client.get(`/api/me/data-sources/${dataSourceId}/tables`, { params })
    return data
  },

  async listMyColumns(dataSourceId, table, params = {}) {
    const { data } = await client.get(`/api/me/data-sources/${dataSourceId}/columns`, {
      params: { ...params, table },
    })
    return data.columns || []
  },

  async listMyTokensPage(params = {}) {
    const { data } = await client.get('/api/me/tokens/page', { params })
    return data
  },

  async getMyToken(id) {
    const { data } = await client.get(`/api/me/tokens/${id}`)
    return data
  },

  async createMyToken(payload) {
    const { data } = await client.post('/api/me/tokens', payload)
    return data
  },

  async updateMyToken(id, payload) {
    const { data } = await client.put(`/api/me/tokens/${id}`, payload)
    return data
  },

  async rotateMyToken(id) {
    const { data } = await client.post(`/api/me/tokens/${id}/rotate`)
    return data
  },

  async revokeMyToken(id) {
    const { data } = await client.post(`/api/me/tokens/${id}/revoke`)
    return data
  },

  async deleteMyToken(id) {
    const { data } = await client.post(`/api/me/tokens/${id}/delete`)
    return data
  },

  async deleteMyTokens(ids) {
    const { data } = await client.post('/api/me/tokens/delete', { ids })
    return data
  },
}
