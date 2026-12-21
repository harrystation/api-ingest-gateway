import axios from 'axios'

const client = axios.create({
  withCredentials: true,
})

client.interceptors.response.use(
  (response) => response,
  (error) => {
    const status = error.response?.status
    const url = error.config?.url || ''
    if (status === 401 && !url.includes('/api/auth/login')) {
      if (!window.location.hash.startsWith('#/login')) {
        window.location.hash = '#/login'
      }
    }
    return Promise.reject(error)
  }
)

export function errorMessage(error) {
  return error?.response?.data?.message || error?.message || '请求失败'
}

export const api = {
  async login(username, password) {
    const body = new URLSearchParams()
    body.append('username', username)
    body.append('password', password)
    const { data } = await client.post('/api/auth/login', body, {
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    })
    return data
  },

  async logout() {
    const { data } = await client.post('/api/auth/logout')
    return data
  },

  async me() {
    const { data } = await client.get('/api/auth/me')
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

  async listTables(datasourceId) {
    const { data } = await client.get(`/api/admin/datasources/${datasourceId}/tables`)
    return data.tables || []
  },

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
