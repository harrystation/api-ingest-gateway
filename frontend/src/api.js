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
let refreshPromise = null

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

function csrfHeaders() {
  const value = readCookie('csrf_token') || csrfToken
  return value ? { 'X-CSRF-Token': value } : {}
}

function setSession(data) {
  accessToken = data.accessToken || null
  currentUser = data.user || currentUser
  csrfToken = data.csrfToken || readCookie('csrf_token') || null
}

export function clearSession() {
  accessToken = null
  currentUser = null
  csrfToken = null
  refreshPromise = null
}

export function getCurrentUser() {
  return currentUser
}

function redirectToLogin() {
  const hash = window.location.hash
  if (!hash.startsWith('#/login')) {
    window.location.hash = '#/login'
  }
}

async function refreshSession() {
  if (!refreshPromise) {
    refreshPromise = (async () => {
      const { data } = await authClient.post('/api/auth/refresh', null, {
        headers: csrfHeaders(),
      })
      setSession(data)
      return data
    })().finally(() => {
      refreshPromise = null
    })
  }
  return refreshPromise
}

client.interceptors.request.use((config) => {
  config._authTokenUsed = accessToken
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
    if (status !== 401 || !original || original._authRetry) {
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
      clearSession()
      redirectToLogin()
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

export const api = {
  async login(username, password) {
    const { data } = await authClient.post('/api/auth/login', { username, password })
    setSession(data)
    return data
  },

  async logout() {
    try {
      await authClient.post('/api/auth/logout', null, { headers: csrfHeaders() })
    } finally {
      clearSession()
    }
  },

  async me() {
    const { data } = await client.get('/api/auth/me')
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
    const { data } = await client.post('/api/auth/change-password', { oldPassword, newPassword })
    clearSession()
    return data
  },

  async listDrivers() {
    const { data } = await client.get('/api/admin/jdbc-drivers')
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
}
