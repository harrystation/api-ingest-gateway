<template>
  <div>
    <div class="page-header">
      <h2>旧 API Key（兼容 /api/insert）</h2>
      <el-button type="primary" @click="openCreate">创建 API Key</el-button>
    </div>

    <el-card shadow="never" class="filter-card">
      <el-form :inline="true" :model="filters">
        <el-form-item label="名称">
          <el-input v-model="filters.name" clearable placeholder="包含匹配" style="width: 160px" />
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="filters.enabled" clearable placeholder="全部" style="width: 120px">
            <el-option label="启用" :value="true" />
            <el-option label="停用" :value="false" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="loadKeys(1)">查询</el-button>
          <el-button @click="resetFilter">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border>
        <el-table-column prop="name" label="名称" min-width="140" />
        <el-table-column label="数据源" min-width="140">
          <template #default="{ row }">{{ datasourceName(row.dataSourceId) }}</template>
        </el-table-column>
        <el-table-column prop="keyPrefix" label="Key 前缀" width="150" />
        <el-table-column label="允许写入的表" min-width="220">
          <template #default="{ row }">
            <el-tag v-for="table in row.allowedTables" :key="table" size="small" class="table-tag">
              {{ table }}
            </el-tag>
          </template>
        </el-table-column>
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
      <el-pagination
        class="pager"
        background
        layout="total, sizes, prev, pager, next"
        :total="total"
        v-model:current-page="page"
        v-model:page-size="pageSize"
        :page-sizes="[20, 50, 100]"
        @current-change="loadKeys"
        @size-change="loadKeys(1)"
      />
    </el-card>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑 API Key' : '创建 API Key'"
      width="560px"
      destroy-on-close
    >
      <el-form label-width="110px">
        <el-form-item label="名称" required>
          <el-input v-model="form.name" maxlength="128" />
        </el-form-item>
        <el-form-item label="数据源" required>
          <el-select
            v-model="form.dataSourceId"
            :disabled="!!editingId"
            style="width: 100%"
            @change="onDatasourceChange"
          >
            <el-option
              v-for="datasource in datasources"
              :key="datasource.id"
              :label="datasource.name"
              :value="datasource.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="允许写入的表" required>
          <el-select
            v-model="form.allowedTables"
            multiple
            filterable
            allow-create
            default-first-option
            style="width: 100%"
            placeholder="选择或输入目标表名"
            :loading="tablesLoading"
          >
            <el-option v-for="table in tables" :key="table" :label="table" :value="table" />
          </el-select>
          <div class="field-hint">至少选择一张表；表名来自数据源的 JDBC 元数据。</div>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="rawKeyDialog" title="API Key 已创建" width="520px">
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="API Key 只显示这一次，请立即复制并妥善保存。"
      />
      <el-input v-model="rawKey" readonly class="raw-key-input" />
      <template #footer>
        <el-button @click="rawKeyDialog = false">关闭</el-button>
        <el-button type="primary" @click="copyKey">复制 Key</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const datasources = ref([])
const tables = ref([])
const loading = ref(false)
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const filters = reactive({ name: '', enabled: '' })
const tablesLoading = ref(false)
const dialogVisible = ref(false)
const rawKeyDialog = ref(false)
const rawKey = ref('')
const saving = ref(false)
const editingId = ref(null)

const form = reactive({
  name: '',
  dataSourceId: null,
  allowedTables: [],
  enabled: true,
})

function resetForm() {
  Object.assign(form, {
    name: '',
    dataSourceId: null,
    allowedTables: [],
    enabled: true,
  })
  tables.value = []
}

function datasourceName(id) {
  const found = datasources.value.find((item) => String(item.id) === String(id))
  return found ? found.name : `#${id}`
}

async function loadDatasources() {
  datasources.value = await api.listDatasources()
}

async function loadKeys(targetPage = page.value) {
  loading.value = true
  page.value = targetPage
  try {
    const result = await api.listApiKeysPage({
      page: targetPage,
      pageSize: pageSize.value,
      sort: 'id',
      direction: 'desc',
      name: filters.name || undefined,
      enabled: filters.enabled === '' ? undefined : filters.enabled,
    })
    items.value = result.items || []
    total.value = result.total || 0
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function resetFilter() {
  Object.assign(filters, { name: '', enabled: '' })
  loadKeys(1)
}

async function loadTables(datasourceId) {
  tables.value = []
  if (!datasourceId) {
    return
  }
  tablesLoading.value = true
  try {
    const metadata = await api.listTables(datasourceId)
    tables.value = [...new Set(metadata.map((table) => table.table).filter(Boolean))]
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    tablesLoading.value = false
  }
}

function openCreate() {
  resetForm()
  editingId.value = null
  dialogVisible.value = true
}

function openEdit(row) {
  Object.assign(form, {
    name: row.name,
    dataSourceId: String(row.dataSourceId),
    allowedTables: [...(row.allowedTables || [])],
    enabled: row.enabled,
  })
  editingId.value = row.id
  dialogVisible.value = true
  loadTables(row.dataSourceId)
}

async function onDatasourceChange(value) {
  form.allowedTables = []
  await loadTables(value)
}

async function save() {
  if (!form.name.trim()) {
    ElMessage.warning('请输入 API Key 名称')
    return
  }
  if (!form.dataSourceId) {
    ElMessage.warning('请选择数据源')
    return
  }
  if (!form.allowedTables || form.allowedTables.length === 0) {
    ElMessage.warning('至少选择一张允许写入的表')
    return
  }
  saving.value = true
  try {
    if (editingId.value) {
      await api.updateApiKey(editingId.value, {
        name: form.name.trim(),
        allowedTables: form.allowedTables,
        enabled: form.enabled,
      })
      ElMessage.success('保存成功')
    } else {
      const created = await api.createApiKey({
        name: form.name.trim(),
        dataSourceId: Number(form.dataSourceId),
        allowedTables: form.allowedTables,
      })
      rawKey.value = created.key
      rawKeyDialog.value = true
    }
    dialogVisible.value = false
    await loadKeys()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(`确定删除 API Key「${row.name}」吗？`, '删除确认', { type: 'warning' })
    await api.deleteApiKey(row.id)
    ElMessage.success('已删除')
    await loadKeys()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error))
    }
  }
}

async function copyKey() {
  try {
    await navigator.clipboard.writeText(rawKey.value)
    ElMessage.success('已复制')
  } catch {
    ElMessage.error('复制失败，请手动复制')
  }
}

onMounted(async () => {
  try {
    await loadDatasources()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
  await loadKeys(1)
})
</script>

<style scoped>
.filter-card {
  margin-bottom: 16px;
}

.pager {
  margin-top: 12px;
  justify-content: flex-end;
}

.table-tag {
  margin: 2px 4px 2px 0;
}

.raw-key-input {
  margin-top: 16px;
}
</style>
