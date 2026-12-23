<template>
  <div>
    <div class="page-header">
      <h2>访问 Token</h2>
      <el-button type="primary" @click="openCreate">创建 Token</el-button>
    </div>

    <el-card shadow="never" class="filter-card">
      <el-form :inline="true" :model="filters">
        <el-form-item label="状态">
          <el-select v-model="filters.status" style="width:140px">
            <el-option label="有效Token" value="active" />
            <el-option label="已撤销" value="revoked" />
            <el-option label="全部" value="all" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称">
          <el-input v-model="filters.name" clearable placeholder="包含匹配" style="width: 160px" />
        </el-form-item>
        <el-form-item label="数据源">
          <el-select v-model="filters.dataSourceId" clearable placeholder="全部" style="width: 180px">
            <el-option
              v-for="ds in datasources"
              :key="ds.id"
              :label="ds.name"
              :value="ds.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="load(1)">查询</el-button>
          <el-button @click="resetFilter">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card shadow="never">
      <div class="token-table-toolbar"><el-button type="danger" :disabled="!selectedIds.length || deleting" :loading="deleting" @click="removeTokens(selectedIds)">批量删除已撤销Token</el-button></div>
      <el-table :data="items" v-loading="loading" stripe border row-key="id" @selection-change="rows => selectedIds = rows.map(row => row.id)">
        <el-table-column type="selection" width="45" :selectable="row => row.revoked" />
        <el-table-column prop="name" label="名称" min-width="140" />
        <el-table-column prop="tokenPrefix" label="前缀" width="120" />
        <el-table-column label="数据源" min-width="140">
          <template #default="{ row }">{{ datasourceName(row.dataSourceId) }}</template>
        </el-table-column>
        <el-table-column label="插件" width="80">
          <template #default="{ row }">{{ pluginName(row.inputPluginCode) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="statusType(row)">{{ statusText(row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="允许表" min-width="170">
          <template #default="{ row }">
            <el-tag v-for="table in row.allowedTables" :key="tableKey(table)" size="small" class="tag">
              {{ tableLabel(table) }}
            </el-tag>
            <span v-if="!row.allowedTables?.length" class="muted">未配置</span>
          </template>
        </el-table-column>
        <el-table-column label="允许操作" min-width="140">
          <template #default="{ row }">
            <el-tag v-for="operation in row.allowedOperations" :key="operation" size="small" class="tag">
              {{ operation }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="到期时间" width="160">
          <template #default="{ row }">{{ formatTime(row.expiresAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="240" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :disabled="row.revoked" @click="openEdit(row)">编辑</el-button>
            <el-button link type="primary" :disabled="row.revoked || row.expired" @click="rotate(row)">轮换</el-button>
            <el-button v-if="!row.revoked" link type="danger" @click="revoke(row)">撤销</el-button>
            <el-button v-else link type="danger" :disabled="deleting" @click="removeTokens([row.id])">删除</el-button>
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
        @current-change="load"
        @size-change="load(1)"
      />
    </el-card>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑 Token' : '创建 Token'"
      width="720px"
      destroy-on-close
    >
      <el-form label-width="120px">
        <el-form-item label="名称" required>
          <el-input v-model="form.name" maxlength="128" />
        </el-form-item>
        <el-form-item label="数据源" required>
          <el-select v-model="form.dataSourceId" style="width: 100%" @change="onDataSourceChange">
            <el-option
              v-for="datasource in datasources"
              :key="datasource.id"
              :label="datasource.name"
              :value="datasource.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="输入插件" required>
          <el-select v-model="form.inputPluginCode" style="width: 100%">
            <el-option
              v-for="plugin in plugins"
              :key="plugin.code"
              :label="`${plugin.name}（${plugin.code}）`"
              :value="plugin.code"
            />
          </el-select>
          <div class="field-hint">Token 绑定输入插件，客户端请求不能切换插件。</div>
        </el-form-item>
        <el-form-item label="允许表" required>
          <el-select
            v-model="form.allowedTables"
            multiple
            filterable
            style="width: 100%"
            placeholder="选择目标表"
            :loading="tablesLoading"
          >
            <el-option
              v-for="table in tableOptions"
              :key="tableKey(table)"
              :label="tableLabel(table)"
              :value="tableKey(table)"
            />
          </el-select>
          <div class="field-hint">表身份由 catalog / schema / table 精确定位，不支持通配符。</div>
        </el-form-item>
        <el-form-item label="允许操作" required>
          <el-checkbox-group v-model="form.allowedOperations">
            <el-checkbox v-for="operation in operationOptions" :key="operation" :label="operation">
              {{ operation }}
            </el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="到期时间">
          <el-date-picker
            v-model="form.expiresAt"
            type="datetime"
            clearable
            style="width: 100%"
            placeholder="可选；留空表示不过期"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="rawDialogVisible" title="Token 已生成" width="560px" @closed="rawToken = ''">
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="Token 只显示这一次，请立即复制并妥善保存。"
      />
      <el-input v-model="rawToken" readonly class="raw-token-input" />
      <template #footer>
        <el-button @click="rawDialogVisible = false">关闭</el-button>
        <el-button type="primary" @click="copyToken">复制 Token</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage } from '../api'

const operationOptions = ['INSERT', 'SELECT', 'UPDATE', 'DELETE']

const selectedIds = ref([])
const deleting = ref(false)
const items = ref([])
const datasources = ref([])
const plugins = ref([])
const tableOptions = ref([])
const loading = ref(false)
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const filters = reactive({ name: '', dataSourceId: '', enabled: '', revoked: '', status: 'active' })
const tablesLoading = ref(false)
const saving = ref(false)
const dialogVisible = ref(false)
const rawDialogVisible = ref(false)
const rawToken = ref('')
const editingId = ref(null)

const form = reactive({
  name: '',
  dataSourceId: '',
  inputPluginCode: 'json',
  allowedTables: [],
  allowedOperations: ['INSERT'],
  enabled: true,
  expiresAt: null,
})

function tableKey(table) {
  return JSON.stringify([table.catalog || '', table.schema || '', table.table || ''])
}

function tableFromKey(key) {
  const [catalog, schema, table] = JSON.parse(key)
  return {
    catalog: catalog || null,
    schema: schema || null,
    table: table || null,
  }
}

function tableLabel(table) {
  return [table.catalog, table.schema, table.table].filter(Boolean).join(' / ')
}

function datasourceName(id) {
  const found = datasources.value.find((item) => item.id === id)
  return found ? found.name : `#${id}`
}

function pluginName(code) {
  const found = plugins.value.find((item) => item.code === code)
  return found ? (found.name || found.code) : code
}

function formatTime(value) {
  if (!value) {
    return '不过期'
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function statusText(row) {
  if (row.revoked) {
    return '已撤销'
  }
  if (row.expired) {
    return '已过期'
  }
  return row.enabled ? '启用' : '停用'
}

function statusType(row) {
  if (row.revoked) {
    return 'danger'
  }
  if (row.expired) {
    return 'warning'
  }
  return row.enabled ? 'success' : 'info'
}

async function load(targetPage = page.value) {
  loading.value = true
  page.value = targetPage
  try {
    const [datasourceItems, pluginItems, pageResult] = await Promise.all([
      api.listDatasources(),
      api.listInputPlugins(),
      api.listTokensPage({
        page: targetPage,
        pageSize: pageSize.value,
        sort: 'id',
        direction: 'desc',
        status: filters.status,
        name: filters.name || undefined,
        dataSourceId: filters.dataSourceId || undefined,
        enabled: filters.enabled === '' ? undefined : filters.enabled,
        revoked: filters.revoked === '' ? undefined : filters.revoked,
      }),
    ])
    datasources.value = datasourceItems
    plugins.value = pluginItems
    items.value = pageResult.items || []
    total.value = pageResult.total || 0
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function resetFilter() {
  Object.assign(filters, { name: '', dataSourceId: '', enabled: '', revoked: '', status: 'active' })
  load(1)
}

async function loadTables(dataSourceId, extraTables = []) {
  tableOptions.value = []
  if (!dataSourceId) {
    return
  }
  tablesLoading.value = true
  try {
    const metadata = await api.listTables(dataSourceId)
    const merged = new Map()
    for (const table of [...metadata, ...extraTables]) {
      merged.set(tableKey(table), table)
    }
    tableOptions.value = [...merged.values()]
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    tablesLoading.value = false
  }
}

function resetForm() {
  Object.assign(form, {
    name: '',
    dataSourceId: '',
    inputPluginCode: 'json',
    allowedTables: [],
    allowedOperations: ['INSERT'],
    enabled: true,
    expiresAt: null,
  })
  tableOptions.value = []
}

function openCreate() {
  resetForm()
  editingId.value = null
  if (datasources.value.length) {
    form.dataSourceId = datasources.value[0].id
    loadTables(form.dataSourceId)
  }
  dialogVisible.value = true
}

async function openEdit(row) {
  editingId.value = row.id
  Object.assign(form, {
    name: row.name,
    dataSourceId: row.dataSourceId,
    inputPluginCode: row.inputPluginCode || 'json',
    allowedTables: (row.allowedTables || []).map(tableKey),
    allowedOperations: [...(row.allowedOperations || [])],
    enabled: row.enabled,
    expiresAt: row.expiresAt ? new Date(row.expiresAt) : null,
  })
  dialogVisible.value = true
  await loadTables(row.dataSourceId, row.allowedTables || [])
}

async function onDataSourceChange(value) {
  form.allowedTables = []
  await loadTables(value)
}

async function save() {
  if (!form.name.trim()) {
    ElMessage.warning('请输入 Token 名称')
    return
  }
  if (!form.dataSourceId) {
    ElMessage.warning('请选择数据源')
    return
  }
  if (!form.allowedTables.length) {
    ElMessage.warning('至少选择一张允许表')
    return
  }
  if (!form.allowedOperations.length) {
    ElMessage.warning('至少选择一个允许操作')
    return
  }
  saving.value = true
  try {
    const payload = {
      name: form.name.trim(),
      dataSourceId: Number(form.dataSourceId),
      inputPluginCode: form.inputPluginCode,
      allowedTables: form.allowedTables.map(tableFromKey),
      allowedOperations: [...form.allowedOperations],
      enabled: form.enabled,
      expiresAt: form.expiresAt ? new Date(form.expiresAt).toISOString() : null,
    }
    if (editingId.value) {
      await api.updateToken(editingId.value, payload)
      ElMessage.success('保存成功')
    } else {
      const created = await api.createToken(payload)
      rawToken.value = created.token
      rawDialogVisible.value = true
    }
    dialogVisible.value = false
    await load(page.value)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function rotate(row) {
  try {
    await ElMessageBox.confirm(
      `确定轮换 Token「${row.name}」吗？旧 Token 会立即撤销。`,
      '轮换确认',
      { type: 'warning' }
    )
    const rotated = await api.rotateToken(row.id)
    rawToken.value = rotated.token
    rawDialogVisible.value = true
    await load(page.value)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error))
    }
  }
}

async function removeTokens(ids) {
  try {
    await ElMessageBox.confirm('从列表移除所选Token，历史调用和审计记录仍保留。此操作不可恢复。', '删除已撤销Token', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
    deleting.value = true
    await api.deleteTokens(ids)
    selectedIds.value = []
    ElMessage.success('已移除，历史记录保留')
    await load(1)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(errorMessage(error))
  } finally { deleting.value = false }
}

async function revoke(row) {
  try {
    await ElMessageBox.confirm(`确定撤销 Token「${row.name}」吗？撤销后不可恢复。`, '撤销确认', {
      type: 'warning',
    })
    await api.revokeToken(row.id)
    ElMessage.success('Token 已撤销')
    await load(page.value)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error))
    }
  }
}

async function copyToken() {
  try {
    await navigator.clipboard.writeText(rawToken.value)
    ElMessage.success('已复制')
  } catch {
    ElMessage.error('复制失败，请手动复制')
  }
}

onMounted(() => load(1))
</script>

<style scoped>
.token-table-toolbar { display: flex; align-items: center; margin-bottom: 16px; }

.filter-card {
  margin-bottom: 16px;
}

.pager {
  margin-top: 12px;
  justify-content: flex-end;
}

.tag {
  margin: 2px 4px 2px 0;
}

.raw-token-input {
  margin-top: 16px;
}
</style>
