<template>
  <div>
    <div class="page-header">
      <h2>数据源</h2>
      <el-button type="primary" @click="openCreate">新增数据源</el-button>
    </div>

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border>
        <el-table-column prop="name" label="名称" min-width="140" />
        <el-table-column prop="dbType" label="类型" width="110" />
        <el-table-column label="连接信息" min-width="280">
          <template #default="{ row }">
            <span class="muted">{{ connectionText(row) }}</span>
          </template>
        </el-table-column>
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
      width="640px"
      destroy-on-close
    >
      <el-form :model="form" label-width="110px">
        <el-form-item label="名称" required>
          <el-input v-model="form.name" maxlength="128" />
        </el-form-item>
        <el-form-item label="类型" required>
          <el-select v-model="form.dbType" style="width: 100%">
            <el-option label="MySQL" value="mysql" />
            <el-option label="StarRocks" value="starrocks" />
            <el-option label="H2（本地测试）" value="h2" />
          </el-select>
        </el-form-item>
        <template v-if="form.dbType !== 'h2'">
          <el-form-item label="Host" required>
            <el-input v-model="form.host" />
          </el-form-item>
          <el-form-item label="Port">
            <el-input-number
              v-model="form.port"
              :min="1"
              :max="65535"
              :controls="false"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item label="数据库名" required>
            <el-input v-model="form.dbName" />
          </el-form-item>
        </template>
        <el-form-item label="JDBC URL" :required="form.dbType === 'h2'">
          <el-input
            v-model="form.jdbcUrl"
            placeholder="MySQL/StarRocks 可按 host/port/数据库名自动生成；H2 必须填写"
          />
        </el-form-item>
        <el-form-item label="用户名">
          <el-input v-model="form.username" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            :placeholder="editingId && hasPassword ? '留空表示不修改' : ''"
          />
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
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const loading = ref(false)
const dialogVisible = ref(false)
const saving = ref(false)
const testing = ref(false)
const editingId = ref(null)
const hasPassword = ref(false)
const form = reactive({
  name: '',
  dbType: 'mysql',
  host: '',
  port: null,
  dbName: '',
  jdbcUrl: '',
  username: '',
  password: '',
  enabled: true,
})

function resetForm() {
  Object.assign(form, {
    name: '',
    dbType: 'mysql',
    host: '',
    port: null,
    dbName: '',
    jdbcUrl: '',
    username: '',
    password: '',
    enabled: true,
  })
}

async function load() {
  loading.value = true
  try {
    items.value = await api.listDatasources()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function openCreate() {
  resetForm()
  editingId.value = null
  hasPassword.value = false
  dialogVisible.value = true
}

function openEdit(row) {
  Object.assign(form, {
    name: row.name,
    dbType: row.dbType,
    host: row.host ?? '',
    port: row.port ?? null,
    dbName: row.dbName ?? '',
    jdbcUrl: row.jdbcUrl ?? '',
    username: row.username ?? '',
    password: '',
    enabled: row.enabled,
  })
  editingId.value = row.id
  hasPassword.value = row.hasPassword
  dialogVisible.value = true
}

function buildPayload() {
  return {
    name: form.name.trim(),
    dbType: form.dbType,
    host: form.host?.trim() || null,
    port: form.port ?? null,
    dbName: form.dbName?.trim() || null,
    jdbcUrl: form.jdbcUrl?.trim() || null,
    username: form.username?.trim() || null,
    password: form.password,
    enabled: form.enabled,
  }
}

function connectionText(row) {
  if (row.jdbcUrl) {
    return row.jdbcUrl
  }
  return `${row.host ?? ''}:${row.port ?? ''}/${row.dbName ?? ''}`
}

async function test() {
  testing.value = true
  try {
    const payload = buildPayload()
    if (editingId.value) {
      payload.id = editingId.value
    }
    const result = await api.testConnection(payload)
    ElMessage.success(result.message || '连接成功')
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
      `确定删除数据源「${row.name}」吗？关联的 API Key 也会被删除。`,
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
