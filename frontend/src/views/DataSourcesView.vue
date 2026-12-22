<template>
  <div>
    <div class="page-header">
      <h2>数据源</h2>
      <el-button type="primary" @click="openCreate">新增数据源</el-button>
    </div>

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border>
        <el-table-column prop="name" label="名称" min-width="140" />
        <el-table-column label="驱动" min-width="130">
          <template #default="{ row }">{{ driverText(row) }}</template>
        </el-table-column>
        <el-table-column prop="jdbcUrl" label="JDBC URL" min-width="300" show-overflow-tooltip />
        <el-table-column prop="username" label="用户名" width="120" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑数据源' : '新增数据源'"
      width="720px"
      destroy-on-close
    >
      <el-form :model="form" label-width="130px">
        <el-form-item label="名称" required>
          <el-input v-model="form.name" maxlength="128" />
        </el-form-item>
        <el-form-item label="JDBC 驱动" required>
          <el-select v-model="form.driverId" style="width: 100%">
            <el-option
              v-for="driver in driverOptions"
              :key="driver.id"
              :label="`${driver.name}（${driver.code}）${driver.enabled ? '' : ' - 停用'}`"
              :value="driver.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="JDBC URL" required>
          <el-input
            v-model="form.jdbcUrl"
            placeholder="例如 jdbc:mysql://host:3306/db?... 或 jdbc:h2:mem:test"
          />
          <div class="field-hint">用户名和密码请填在下方字段；不要在 URL 中内嵌密码。</div>
        </el-form-item>
        <el-form-item label="用户名">
          <el-input v-model="form.username" maxlength="128" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            :placeholder="editingId && hasPassword ? '留空表示不修改' : ''"
          />
          <div class="field-hint">编辑时密码留空，测试连接会使用已保存的配置。</div>
        </el-form-item>
        <el-form-item label="事务策略">
          <el-select v-model="form.writePolicy" style="width: 100%">
            <el-option label="要求事务" value="REQUIRE_TRANSACTION" />
            <el-option label="允许非事务（需确认风险）" value="ALLOW_NON_TRANSACTIONAL" />
          </el-select>
        </el-form-item>
        <el-form-item label="连接池">
          <div class="inline-fields">
            <el-input-number v-model="form.poolMax" :min="1" :max="100" :controls="false" />
            <span class="muted">最大 / 最小空闲</span>
            <el-input-number v-model="form.poolMin" :min="0" :max="100" :controls="false" />
          </div>
        </el-form-item>
        <el-form-item label="单源并发上限">
          <el-input-number v-model="form.maxConcurrency" :min="1" :max="100" :controls="false" />
        </el-form-item>
        <el-form-item label="连接超时(ms)">
          <el-input-number v-model="form.connectionTimeoutMs" :min="500" :max="60000" :controls="false" />
        </el-form-item>
        <el-form-item label="时区">
          <el-input v-model="form.timezone" placeholder="可选，例如 Asia/Shanghai" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :loading="testing" @click="test">测试连接</el-button>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const drivers = ref([])
const loading = ref(false)
const dialogVisible = ref(false)
const saving = ref(false)
const testing = ref(false)
const editingId = ref(null)
const editingVersion = ref(null)
const hasPassword = ref(false)
const form = reactive({
  name: '',
  driverId: '',
  jdbcUrl: '',
  username: '',
  password: '',
  enabled: true,
  writePolicy: 'REQUIRE_TRANSACTION',
  poolMax: 5,
  poolMin: 0,
  maxConcurrency: 5,
  connectionTimeoutMs: 3000,
  timezone: '',
})

const driverOptions = computed(() => drivers.value.filter(
  (driver) => driver.enabled || driver.id === form.driverId
))

function resetForm() {
  Object.assign(form, {
    name: '',
    driverId: '',
    jdbcUrl: '',
    username: '',
    password: '',
    enabled: true,
    writePolicy: 'REQUIRE_TRANSACTION',
    poolMax: 5,
    poolMin: 0,
    maxConcurrency: 5,
    connectionTimeoutMs: 3000,
    timezone: '',
  })
}

function driverText(row) {
  if (row.driverName) {
    return `${row.driverName}（${row.driverCode}）`
  }
  return row.driverCode || '-'
}

async function load() {
  loading.value = true
  try {
    const [driverItems, dataSourceItems] = await Promise.all([
      api.listDrivers(),
      api.listDatasources(),
    ])
    drivers.value = driverItems
    items.value = dataSourceItems
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function openCreate() {
  resetForm()
  editingId.value = null
  editingVersion.value = null
  hasPassword.value = false
  const firstEnabled = drivers.value.find((driver) => driver.enabled)
  if (firstEnabled) {
    form.driverId = firstEnabled.id
  }
  dialogVisible.value = true
}

function openEdit(row) {
  Object.assign(form, {
    name: row.name,
    driverId: row.driverId,
    jdbcUrl: row.jdbcUrl || '',
    username: row.username || '',
    password: '',
    enabled: row.enabled,
    writePolicy: row.writePolicy || 'REQUIRE_TRANSACTION',
    poolMax: row.poolMax,
    poolMin: row.poolMin,
    maxConcurrency: row.maxConcurrency,
    connectionTimeoutMs: row.connectionTimeoutMs,
    timezone: row.timezone || '',
  })
  editingId.value = row.id
  editingVersion.value = row.version
  hasPassword.value = row.hasPassword
  dialogVisible.value = true
}

function buildPayload({ forTest = false } = {}) {
  const payload = {
    name: form.name.trim(),
    driverId: form.driverId ? Number(form.driverId) : null,
    jdbcUrl: form.jdbcUrl?.trim() || null,
    username: form.username?.trim() || null,
    writePolicy: form.writePolicy,
    poolMax: form.poolMax,
    poolMin: form.poolMin,
    maxConcurrency: form.maxConcurrency,
    connectionTimeoutMs: form.connectionTimeoutMs,
    timezone: form.timezone?.trim() || null,
    enabled: form.enabled,
  }
  if (!editingId.value) {
    payload.password = form.password
  } else if (form.password) {
    payload.passwordAction = 'REPLACE'
    payload.password = form.password
  }
  if (editingId.value && !forTest) {
    payload.version = editingVersion.value
  }
  return payload
}

async function test() {
  testing.value = true
  try {
    if (editingId.value && !form.password) {
      const result = await api.testSavedDatasource(editingId.value)
      ElMessage.success(`已保存连接可用：${result.productName || ''} ${result.productVersion || ''}`.trim())
    } else {
      const payload = buildPayload({ forTest: true })
      const result = await api.testConnection({
        driverId: payload.driverId,
        jdbcUrl: payload.jdbcUrl,
        username: payload.username,
        password: form.password,
        connectionTimeoutMs: payload.connectionTimeoutMs,
      })
      ElMessage.success(`连接成功：${result.productName || ''} ${result.productVersion || ''}`.trim())
    }
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    testing.value = false
  }
}

async function save() {
  if (!form.name.trim()) {
    ElMessage.warning('请输入数据源名称')
    return
  }
  if (!form.driverId) {
    ElMessage.warning('请选择 JDBC 驱动')
    return
  }
  if (!form.jdbcUrl?.trim()) {
    ElMessage.warning('请输入 JDBC URL')
    return
  }
  saving.value = true
  try {
    const payload = buildPayload()
    if (editingId.value) {
      await api.updateDatasource(editingId.value, payload)
    } else {
      await api.createDatasource(payload)
    }
    ElMessage.success('保存成功')
    dialogVisible.value = false
    await load()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(
      `确定删除数据源「${row.name}」吗？被 Token、endpoint 模板或旧 API Key 引用时无法删除。`,
      '删除确认',
      { type: 'warning' }
    )
    await api.deleteDatasource(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error))
    }
  }
}

onMounted(load)
</script>

<style scoped>
.inline-fields {
  display: flex;
  align-items: center;
  gap: 10px;
}
</style>
