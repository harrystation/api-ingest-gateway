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
        <el-form-item label="归属">
          <el-select v-model="filters.ownerType" clearable placeholder="全部" style="width: 130px">
            <el-option label="ADMIN" value="ADMIN" />
            <el-option label="USER" value="USER" />
          </el-select>
        </el-form-item>
        <el-form-item label="归属用户">
          <el-select
            v-model="filters.ownerUserId"
            clearable
            filterable
            placeholder="全部 USER"
            style="width: 190px"
          >
            <el-option
              v-for="user in userOptions"
              :key="user.id"
              :label="`${user.username}（#${user.id}）${user.enabled ? '' : ' - 停用'}`"
              :value="user.id"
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
      <div class="token-table-toolbar">
        <el-button type="danger" :disabled="!selectedIds.length || deleting" :loading="deleting" @click="removeTokens(selectedIds)">
          批量删除已撤销 Token（{{ selectedIds.length }}/100）
        </el-button>
        <span class="muted toolbar-hint">最多 100 个；成功后按最新总数刷新合法页码。</span>
      </div>
      <el-table :data="items" v-loading="loading" stripe border row-key="id" @selection-change="rows => selectedIds = rows.map(row => row.id)">
        <el-table-column type="selection" width="45" :selectable="row => row.revoked" />
        <el-table-column prop="name" label="名称" min-width="140" />
        <el-table-column prop="tokenPrefix" label="前缀" width="120" />
        <el-table-column label="数据源" min-width="140">
          <template #default="{ row }">{{ datasourceName(row.dataSourceId) }}</template>
        </el-table-column>
        <el-table-column label="归属" min-width="170">
          <template #default="{ row }">
            <el-tag :type="row.ownerType === 'USER' ? 'warning' : 'info'" size="small">
              {{ row.ownerType }}
            </el-tag>
            <div v-if="row.ownerType === 'USER'" class="muted">
              {{ row.ownerUsername || '未知用户' }}（#{{ row.ownerUserId }}）
            </div>
            <div v-if="row.grantId" class="muted">授权 #{{ row.grantId }} · v{{ row.grantVersion }}</div>
          </template>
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
        <el-table-column label="配置的权限" min-width="180">
          <template #default="{ row }">
            <div class="capability-line">
              <el-tag v-for="operation in row.allowedOperations" :key="operation" size="small" class="tag">
                {{ operation }}
              </el-tag>
              <span v-if="!row.allowedOperations?.length" class="muted">无 CRUD</span>
            </div>
            <el-tag :type="row.allowTableInfo ? 'success' : 'info'" size="small" class="tag">
              {{ row.allowTableInfo ? '查看结构' : '不可查看结构' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="当前有效" min-width="210">
          <template #default="{ row }">
            <div class="capability-line">
              <el-tag
                v-for="operation in row.effectiveAllowedOperations"
                :key="operation"
                size="small"
                type="success"
                class="tag"
              >
                {{ operation }}
              </el-tag>
              <span v-if="!row.effectiveAllowedOperations?.length" class="muted">无有效 CRUD</span>
            </div>
            <div class="capability-line">
              <el-tag :type="row.effectiveAllowTableInfo ? 'success' : 'info'" size="small" class="tag">
                {{ row.effectiveAllowTableInfo ? '有效结构' : '无有效结构' }}
              </el-tag>
              <span v-if="row.effectiveAllowedTables?.length" class="muted">
                有效表 {{ row.effectiveAllowedTables.length }} 张
              </span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="到期时间" width="160">
          <template #default="{ row }">{{ formatTime(row.expiresAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="240" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :disabled="row.revoked" @click="openEdit(row)">编辑</el-button>
            <el-button link type="primary" :loading="rotatingIds.has(row.id)" :disabled="row.revoked || row.expired || rotatingIds.has(row.id)" @click="rotate(row)">轮换</el-button>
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
        <el-form-item v-if="editingRow" label="归属">
          <div>
            <el-tag :type="editingRow.ownerType === 'USER' ? 'warning' : 'info'" size="small">
              {{ editingRow.ownerType }}
            </el-tag>
            <span v-if="editingRow.ownerType === 'USER'" class="ownership-text">
              {{ editingRow.ownerUsername || '未知用户' }}（#{{ editingRow.ownerUserId }}）
            </span>
            <span v-if="editingRow.grantId" class="ownership-text">
              授权 #{{ editingRow.grantId }} · v{{ editingRow.grantVersion }}
            </span>
          </div>
          <div v-if="editingRow.ownerType === 'USER'" class="field-hint">
            归属用户、授权和数据源只读；只能编辑当前授权允许的令牌配置，保存不会恢复旧 Token。
          </div>
        </el-form-item>
        <el-alert
          v-if="editingRow && outOfCeilingOperations.length"
          type="warning"
          :closable="false"
          show-icon
          class="notice"
          :title="`当前数据源/授权不允许已保存操作：${outOfCeilingOperations.join('、')}；保存时会收缩`"
        />
        <el-form-item label="名称" required>
          <el-input v-model="form.name" maxlength="128" />
        </el-form-item>
        <el-form-item label="数据源" required>
          <el-select
            v-model="form.dataSourceId"
            style="width: 100%"
            :disabled="editingRow?.ownerType === 'USER'"
            @change="onDataSourceChange"
          >
            <el-option
              v-for="datasource in datasources"
              :key="datasource.id"
              :label="datasource.name"
              :value="datasource.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="输入插件" required>
          <el-select
            v-model="form.inputPluginCode"
            style="width: 100%"
            :disabled="editingRow?.ownerType === 'USER'"
          >
            <el-option
              v-for="plugin in plugins"
              :key="plugin.code"
              :label="`${plugin.name}（${plugin.code}）`"
              :value="plugin.code"
            />
          </el-select>
          <div class="field-hint">Token 绑定输入插件，客户端请求不能切换插件；用户 Token 固定为 json。</div>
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
        <el-form-item label="允许操作">
          <el-checkbox-group v-model="form.allowedOperations">
            <el-checkbox v-for="operation in formOperationOptions" :key="operation" :label="operation">
              {{ operation }}
            </el-checkbox>
          </el-checkbox-group>
          <div class="field-hint">只显示当前数据源/授权允许的操作；可只开启查看结构而不选择任何 CRUD。</div>
        </el-form-item>
        <el-form-item label="查看表结构">
          <el-switch v-model="form.allowTableInfo" :disabled="!formAllowTableInfoEnabled" />
          <div class="field-hint">
            {{ formAllowTableInfoEnabled ? '独立能力，与服务端数据源/授权/Token 取交集。' : '当前数据源或授权不允许查看表结构。' }}
          </div>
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
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage, errorStatus, getSessionGeneration } from '../api'
import { createAsyncScope, createLifecycleScope } from '../asyncScope'
import { hasAnyCapability } from '../capabilities'

const operationOptions = ['INSERT', 'SELECT', 'UPDATE', 'DELETE']

const selectedIds = ref([])
const deleting = ref(false)
const items = ref([])
const datasources = ref([])
const plugins = ref([])
const users = ref([])
const tableOptions = ref([])
const loading = ref(false)
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const filters = reactive({
  name: '',
  dataSourceId: '',
  enabled: '',
  revoked: '',
  status: 'active',
  ownerType: '',
  ownerUserId: '',
})
const tablesLoading = ref(false)
const saving = ref(false)
const dialogVisible = ref(false)
const rawDialogVisible = ref(false)
const rawToken = ref('')
const actionScope = createLifecycleScope(getSessionGeneration)
const rotatingIds = reactive(new Set())
const editingId = ref(null)
const editingRow = ref(null)
const editingGrant = ref(null)
const loadScope = createAsyncScope()
const tablesScope = createAsyncScope()

const form = reactive({
  name: '',
  dataSourceId: '',
  inputPluginCode: 'json',
  allowedTables: [],
  allowedOperations: ['INSERT'],
  allowTableInfo: false,
  enabled: true,
  expiresAt: null,
})

const userOptions = computed(() => users.value.filter((user) => user.role === 'USER'))
const formOperationOptions = computed(() => {
  const ds = datasources.value.find((item) => String(item.id) === String(form.dataSourceId))
  const dsOperations = ds?.allowedOperations || []
  if (editingRow.value?.ownerType === 'USER' && editingGrant.value) {
    const grantOperations = editingGrant.value.allowedOperations || []
    return operationOptions.filter(
      (operation) => dsOperations.includes(operation) && grantOperations.includes(operation)
    )
  }
  return operationOptions.filter((operation) => dsOperations.includes(operation))
})
const formAllowTableInfoEnabled = computed(() => {
  const ds = datasources.value.find((item) => String(item.id) === String(form.dataSourceId))
  return Boolean(ds?.allowTableInfo && (!editingGrant.value || editingGrant.value.allowTableInfo))
})
const outOfCeilingOperations = computed(() => {
  if (!editingRow.value) {
    return []
  }
  return (editingRow.value.allowedOperations || []).filter(
    (operation) => !formOperationOptions.value.includes(operation)
  )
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
  const request = loadScope.next()
  loading.value = true
  page.value = targetPage
  try {
    const [datasourceItems, pluginItems, userItems, pageResult] = await Promise.all([
      api.listDatasources(),
      api.listInputPlugins(),
      api.listUsers(),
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
        ownerType: filters.ownerType || undefined,
        ownerUserId: filters.ownerUserId || undefined,
      }),
    ])
    if (!loadScope.isCurrent(request)) {
      return
    }
    datasources.value = datasourceItems
    plugins.value = pluginItems
    users.value = userItems || []
    items.value = pageResult.items || []
    total.value = pageResult.total || 0
  } catch (error) {
    if (loadScope.isCurrent(request)) {
      ElMessage.error(errorMessage(error))
    }
  } finally {
    if (loadScope.isCurrent(request)) {
      loading.value = false
    }
  }
}

function resetFilter() {
  Object.assign(filters, {
    name: '',
    dataSourceId: '',
    enabled: '',
    revoked: '',
    status: 'active',
    ownerType: '',
    ownerUserId: '',
  })
  load(1)
}

async function loadTables(dataSourceId, extraTables = [], grant = null) {
  const request = tablesScope.next()
  tableOptions.value = []
  if (!dataSourceId) {
    return
  }
  tablesLoading.value = true
  try {
    const metadata = grant
      ? (grant.allowedTables || [])
      : await api.listTables(Number(dataSourceId))
    if (!tablesScope.isCurrent(request)) {
      return
    }
    const merged = new Map()
    for (const table of [...metadata, ...extraTables]) {
      merged.set(tableKey(table), table)
    }
    tableOptions.value = [...merged.values()]
  } catch (error) {
    if (tablesScope.isCurrent(request)) {
      ElMessage.error(errorMessage(error))
    }
  } finally {
    if (tablesScope.isCurrent(request)) {
      tablesLoading.value = false
    }
  }
}

function resetForm() {
  Object.assign(form, {
    name: '',
    dataSourceId: '',
    inputPluginCode: 'json',
    allowedTables: [],
    allowedOperations: ['INSERT'],
    allowTableInfo: false,
    enabled: true,
    expiresAt: null,
  })
  editingId.value = null
  editingRow.value = null
  editingGrant.value = null
  tableOptions.value = []
}

function openCreate() {
  resetForm()
  if (datasources.value.length) {
    form.dataSourceId = datasources.value[0].id
  }
  const ds = datasources.value.find((item) => String(item.id) === String(form.dataSourceId))
  const allowed = ds?.allowedOperations || []
  form.allowedOperations = form.allowedOperations.filter((operation) => allowed.includes(operation))
  form.allowTableInfo = Boolean(ds?.allowTableInfo) && form.allowTableInfo
  dialogVisible.value = true
  loadTables(form.dataSourceId)
}

async function openEdit(row) {
  let grant = null
  if (row.ownerType === 'USER') {
    if (!row.grantId) {
      ElMessage.error('用户 Token 缺少授权归属，不能编辑')
      return
    }
    try {
      grant = await api.getGrant(row.grantId)
    } catch (error) {
      ElMessage.error(`加载关联授权失败：${errorMessage(error)}`)
      return
    }
  }
  resetForm()
  editingId.value = row.id
  editingRow.value = row
  editingGrant.value = grant
  const ds = datasources.value.find((item) => String(item.id) === String(row.dataSourceId))
  const allowed = new Set(ds?.allowedOperations || [])
  if (grant) {
    for (const operation of grant.allowedOperations || []) {
      if (!allowed.has(operation)) {
        allowed.delete(operation)
      }
    }
  }
  const allowedOperations = operationOptions.filter((operation) => allowed.has(operation) &&
    (!grant || (grant.allowedOperations || []).includes(operation)))
  Object.assign(form, {
    name: row.name,
    dataSourceId: row.dataSourceId,
    inputPluginCode: row.inputPluginCode || 'json',
    allowedTables: (row.allowedTables || []).map(tableKey),
    allowedOperations: (row.allowedOperations || []).filter((operation) => allowedOperations.includes(operation)),
    allowTableInfo: Boolean(row.allowTableInfo && ds?.allowTableInfo && (!grant || grant.allowTableInfo)),
    enabled: row.enabled,
    expiresAt: row.expiresAt ? new Date(row.expiresAt) : null,
  })
  dialogVisible.value = true
  await loadTables(row.dataSourceId, row.allowedTables || [], grant)
}

async function onDataSourceChange(value) {
  form.allowedTables = []
  const ds = datasources.value.find((item) => String(item.id) === String(value))
  const allowed = ds?.allowedOperations || []
  form.allowedOperations = form.allowedOperations.filter((operation) => allowed.includes(operation))
  if (!ds?.allowTableInfo) {
    form.allowTableInfo = false
  }
  await loadTables(value)
}

async function save() {
  if (saving.value) {
    return
  }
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
  if (!hasAnyCapability(form.allowedOperations, form.allowTableInfo)) {
    ElMessage.warning('至少选择一项能力：一个 CRUD 操作或查看表结构')
    return
  }
  const action = actionScope.capture()
  saving.value = true
  try {
    const payload = {
      name: form.name.trim(),
      dataSourceId: Number(form.dataSourceId),
      inputPluginCode: form.inputPluginCode,
      allowedTables: form.allowedTables.map(tableFromKey),
      allowedOperations: [...form.allowedOperations],
      allowTableInfo: form.allowTableInfo,
      enabled: form.enabled,
      expiresAt: form.expiresAt ? new Date(form.expiresAt).toISOString() : null,
    }
    if (editingId.value) {
      await api.updateToken(editingId.value, payload)
      if (actionScope.isCurrent(action)) {
        ElMessage.success('保存成功')
        dialogVisible.value = false
        await reloadLegalPage()
      }
    } else {
      const created = await api.createToken(payload)
      if (actionScope.isCurrent(action)) {
        rawToken.value = created.token
        rawDialogVisible.value = true
        dialogVisible.value = false
        await reloadLegalPage()
      }
    }
  } catch (error) {
    if (!actionScope.isCurrent(action)) {
      return
    }
    if (errorStatus(error) === 409) {
      dialogVisible.value = false
      await reloadLegalPage()
      ElMessage.error('Token 或授权状态已变化，列表已重新加载，请重新确认')
    } else {
      ElMessage.error(errorMessage(error))
    }
  } finally {
    saving.value = false
  }
}

async function reloadLegalPage() {
  await load(page.value)
  if (!items.value.length && page.value > 1) {
    await load(page.value - 1)
  }
}

async function rotate(row) {
  if (rotatingIds.has(row.id)) { return }
  rotatingIds.add(row.id)
  const action = actionScope.capture()
  try {
    await ElMessageBox.confirm(
      '确定轮换 Token「' + row.name + '」吗？旧 Token 会立即撤销，新明文只显示一次。',
      '轮换确认',
      { type: 'warning', confirmButtonText: '确认轮换', cancelButtonText: '取消' }
    )
    if (!actionScope.isCurrent(action)) { return }
    const result = await api.rotateToken(row.id)
    if (!actionScope.isCurrent(action)) { return }
    rawToken.value = result.token
    rawDialogVisible.value = true
    await reloadLegalPage()
  } catch (error) {
    if (!actionScope.isCurrent(action) || error === 'cancel' || error === 'close') { return }
    if (errorStatus(error) === 409) {
      await reloadLegalPage()
      if (actionScope.isCurrent(action)) {
        ElMessage.error('Token 或授权状态已变化，列表已重新加载')
      }
    } else { ElMessage.error(errorMessage(error)) }
  } finally { rotatingIds.delete(row.id) }
}

async function removeTokens(ids) {
  if (!ids.length) {
    return
  }
  if (ids.length > 100) {
    ElMessage.warning('一次最多删除 100 个已撤销 Token')
    return
  }
  try {
    await ElMessageBox.confirm('从列表移除所选Token，历史调用和审计记录仍保留。此操作不可恢复。', '删除已撤销Token', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
    deleting.value = true
    await api.deleteTokens(ids)
    selectedIds.value = []
    ElMessage.success('已移除，历史记录保留')
    await reloadLegalPage()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      await reloadLegalPage()
      ElMessage.error(errorMessage(error))
    }
  } finally { deleting.value = false }
}

async function revoke(row) {
  try {
    await ElMessageBox.confirm(`确定撤销 Token「${row.name}」吗？撤销后不可恢复。`, '撤销确认', {
      type: 'warning',
    })
    await api.revokeToken(row.id)
    ElMessage.success('Token 已撤销')
    await reloadLegalPage()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error))
    }
  }
}

function clearSecret() {
  rawToken.value = ''
}

function onSessionCleared() {
  actionScope.invalidate()
  loadScope.invalidate()
  tablesScope.invalidate()
  rawDialogVisible.value = false
  clearSecret()
  dialogVisible.value = false
}

async function copyToken() {
  try {
    await navigator.clipboard.writeText(rawToken.value)
    ElMessage.success('已复制')
  } catch {
    ElMessage.error('复制失败，请手动复制')
  }
}

onMounted(() => {
  window.addEventListener('app-session-cleared', onSessionCleared)
  load(1)
})

onBeforeUnmount(() => {
  actionScope.invalidate()
  window.removeEventListener('app-session-cleared', onSessionCleared)
  loadScope.invalidate()
  tablesScope.invalidate()
  clearSecret()
})
</script>

<style scoped>
.token-table-toolbar { display: flex; align-items: center; gap: 12px; margin-bottom: 16px; flex-wrap: wrap; }

.toolbar-hint { line-height: 1.5; }

.notice { margin-bottom: 12px; }

.ownership-text { margin-left: 8px; color: #606266; }

.capability-line { display: flex; align-items: center; flex-wrap: wrap; gap: 2px; margin: 2px 0; }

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
