<template>
  <div>
    <div class="page-header">
      <h2>数据源</h2>
      <el-button type="primary" @click="openCreate">新增数据源</el-button>
    </div>

    <el-card shadow="never" class="filter-card">
      <el-form :inline="true" :model="filters">
        <el-form-item label="名称">
          <el-input v-model="filters.name" clearable placeholder="包含匹配" style="width: 160px" />
        </el-form-item>
        <el-form-item label="驱动">
          <el-select v-model="filters.driverId" clearable placeholder="全部" style="width: 180px">
            <el-option
              v-for="driver in drivers"
              :key="driver.id"
              :label="`${driver.name}（${driver.code}）`"
              :value="driver.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="filters.enabled" clearable placeholder="全部" style="width: 120px">
            <el-option label="启用" :value="true" />
            <el-option label="停用" :value="false" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="load(1)">查询</el-button>
          <el-button @click="resetFilter">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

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
        <el-table-column label="CRUD 上限" min-width="190">
          <template #default="{ row }">
            <el-tag v-for="operation in row.allowedOperations" :key="operation" size="small" class="tag">
              {{ operation }}
            </el-tag>
            <span v-if="!row.allowedOperations?.length" class="muted">仅结构查看</span>
          </template>
        </el-table-column>
        <el-table-column label="查看结构" width="96">
          <template #default="{ row }">
            <el-tag :type="row.allowTableInfo ? 'success' : 'info'" size="small">
              {{ row.allowTableInfo ? '允许' : '不允许' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="235" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button link type="primary" @click="openMetadata(row)">表/列</el-button>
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
        @current-change="load"
        @size-change="load(1)"
      />
    </el-card>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑数据源' : '新增数据源'"
      width="760px"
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
          <div v-if="urlMasked" class="field-hint">
            历史 URL 含有凭据并已脱敏，不能把脱敏值当作新 URL 回写；请重新输入不含凭据的 JDBC URL，用户名和密码填写在下方字段。
          </div>
          <div v-else class="field-hint">用户名和密码请填在下方字段；不要在 URL 中内嵌密码。</div>
        </el-form-item>
        <el-form-item label="用户名">
          <el-input v-model="form.username" maxlength="128" />
        </el-form-item>
        <el-form-item v-if="!editingId" label="密码">
          <el-input v-model="form.password" type="password" show-password />
        </el-form-item>
        <el-form-item v-else label="密码处理">
          <el-radio-group v-model="passwordMode">
            <el-radio value="KEEP">保持原密码（KEEP）</el-radio>
            <el-radio value="REPLACE">替换密码（REPLACE）</el-radio>
          </el-radio-group>
          <div class="field-hint">
            {{ hasPassword ? '已保存密码；默认不修改。' : '当前未保存密码。' }}
            KEEP 时“测试连接”只测试已保存配置；修改 URL/用户名后请选择 REPLACE 并输入密码后再测试。
          </div>
          <el-input
            v-if="passwordMode === 'REPLACE'"
            v-model="form.password"
            type="password"
            show-password
            placeholder="请输入新密码"
            class="password-input"
          />
        </el-form-item>
        <el-form-item label="事务策略">
          <el-select v-model="form.writePolicy" style="width: 100%">
            <el-option label="要求事务" value="REQUIRE_TRANSACTION" />
            <el-option label="允许非事务（需确认风险）" value="ALLOW_NON_TRANSACTIONAL" />
          </el-select>
          <div class="field-hint">非事务模式不具备原子提交保证，仅在管理员明确确认风险时使用。</div>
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
        <el-form-item label="CRUD 上限">
          <el-checkbox-group v-model="form.allowedOperations">
            <el-checkbox v-for="operation in CRUD_OPERATIONS" :key="operation" :label="operation">
              {{ operation }}
            </el-checkbox>
          </el-checkbox-group>
          <div class="field-hint">
            SELECT 不代表允许查看结构；查看结构也不赋予 SELECT。历史记录与生成/修改后的有效权限不会静默扩大到新的能力。
          </div>
        </el-form-item>
        <el-form-item label="查看表结构">
          <el-switch v-model="form.allowTableInfo" />
          <div class="field-hint">
            独立能力，可供只有 table-info 的 Token/授权使用。收缩或停用会影响已有凭据的有效权限。
          </div>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
          <div class="field-hint">停用是暂停；恢复后仍按当前 Token/授权/数据源能力交集计算，不代表撤销。</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :loading="testing" @click="test">测试连接</el-button>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="metadataVisible" :title="`表 / 列浏览：${metadataSource?.name || ''}`" width="980px" destroy-on-close>
      <el-row :gutter="16">
        <el-col :span="11">
          <h4>表</h4>
          <el-table
            :data="tables"
            v-loading="metadataLoading"
            height="420"
            border
            highlight-current-row
            @current-change="selectTable"
          >
            <el-table-column label="表" min-width="260">
              <template #default="{ row }">{{ tableLabel(row) }}</template>
            </el-table-column>
            <el-table-column prop="type" label="类型" width="100" />
          </el-table>
        </el-col>
        <el-col :span="13">
          <h4>{{ selectedTable ? tableLabel(selectedTable) : '请选择左侧的表' }}</h4>
          <el-table :data="columns" v-loading="columnsLoading" height="420" border>
            <el-table-column prop="columnName" label="列" min-width="160" />
            <el-table-column prop="typeName" label="类型" min-width="130" />
            <el-table-column label="可空" width="70">
              <template #default="{ row }">{{ row.nullable ? '是' : '否' }}</template>
            </el-table-column>
            <el-table-column label="主键/自增" width="100">
              <template #default="{ row }">{{ row.autoIncrement ? '自增' : row.generated ? '生成' : '-' }}</template>
            </el-table-column>
          </el-table>
        </el-col>
      </el-row>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage, errorStatus } from '../api'
import { createAsyncScope } from '../asyncScope'
import { CRUD_OPERATIONS, hasAnyCapability } from '../capabilities'

const items = ref([])
const drivers = ref([])
const loading = ref(false)
const dialogVisible = ref(false)
const saving = ref(false)
const testing = ref(false)
const editingId = ref(null)
const editingVersion = ref(null)
const capabilitiesReady = ref(true)
const originalCapabilities = ref({ allowedOperations: [], allowTableInfo: false })
const loadScope = createAsyncScope()
const metadataScope = createAsyncScope()
const columnsScope = createAsyncScope()
const hasPassword = ref(false)
const urlMasked = ref(false)
const passwordMode = ref('KEEP')
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const filters = reactive({ name: '', driverId: '', enabled: '' })

const metadataVisible = ref(false)
const metadataSource = ref(null)
const metadataLoading = ref(false)
const columnsLoading = ref(false)
const tables = ref([])
const columns = ref([])
const selectedTable = ref(null)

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
  allowedOperations: [...CRUD_OPERATIONS],
  allowTableInfo: false,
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
    allowedOperations: [...CRUD_OPERATIONS],
    allowTableInfo: false,
  })
  capabilitiesReady.value = true
  originalCapabilities.value = { allowedOperations: [], allowTableInfo: false }
  passwordMode.value = 'KEEP'
  urlMasked.value = false
}

function driverText(row) {
  if (row.driverName) {
    return `${row.driverName}（${row.driverCode}）`
  }
  return row.driverCode || '-'
}

async function load(targetPage = page.value) {
  const request = loadScope.next()
  loading.value = true
  page.value = targetPage
  try {
    const [driverItems, pageResult] = await Promise.all([
      api.listDrivers(),
      api.listDatasourcesPage({
        page: targetPage,
        pageSize: pageSize.value,
        sort: 'id',
        direction: 'asc',
        name: filters.name || undefined,
        driverId: filters.driverId || undefined,
        enabled: filters.enabled === '' ? undefined : filters.enabled,
      }),
    ])
    if (!loadScope.isCurrent(request)) {
      return
    }
    drivers.value = driverItems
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
  Object.assign(filters, { name: '', driverId: '', enabled: '' })
  load(1)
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
  resetForm()
  Object.assign(form, {
    name: row.name,
    driverId: row.driverId,
    jdbcUrl: row.jdbcUrlMasked ? '' : (row.jdbcUrl || ''),
    username: row.username || '',
    password: '',
    enabled: row.enabled,
    writePolicy: row.writePolicy || 'REQUIRE_TRANSACTION',
    poolMax: row.poolMax,
    poolMin: row.poolMin,
    maxConcurrency: row.maxConcurrency,
    connectionTimeoutMs: row.connectionTimeoutMs,
    timezone: row.timezone || '',
    allowedOperations: [...(row.allowedOperations || [])],
    allowTableInfo: Boolean(row.allowTableInfo),
  })
  capabilitiesReady.value = Array.isArray(row.allowedOperations)
  originalCapabilities.value = {
    allowedOperations: [...(row.allowedOperations || [])],
    allowTableInfo: Boolean(row.allowTableInfo),
  }
  editingId.value = row.id
  editingVersion.value = row.version
  hasPassword.value = row.hasPassword
  urlMasked.value = Boolean(row.jdbcUrlMasked)
  passwordMode.value = 'KEEP'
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
    allowedOperations: [...form.allowedOperations],
    allowTableInfo: form.allowTableInfo,
  }
  if (!editingId.value) {
    payload.password = form.password
  } else {
    payload.passwordAction = passwordMode.value
    if (passwordMode.value === 'REPLACE') {
      payload.password = form.password
    }
  }
  if (editingId.value && !forTest) {
    payload.version = editingVersion.value
  }
  return payload
}

async function test() {
  if (editingId.value && passwordMode.value === 'KEEP') {
    ElMessage.warning('KEEP 模式只测试已保存配置；修改了 URL/用户名时请选择 REPLACE 并输入密码后再测试')
    testing.value = true
    try {
      const result = await api.testSavedDatasource(editingId.value)
      ElMessage.success(`已保存连接可用：${result.productName || ''} ${result.productVersion || ''}`.trim())
    } catch (error) {
      ElMessage.error(errorMessage(error))
    } finally {
      testing.value = false
    }
    return
  }
  testing.value = true
  try {
    const payload = buildPayload({ forTest: true })
    const result = await api.testConnection({
      driverId: payload.driverId,
      jdbcUrl: payload.jdbcUrl,
      username: payload.username,
      password: form.password,
      connectionTimeoutMs: payload.connectionTimeoutMs,
    })
    ElMessage.success(`连接成功：${result.productName || ''} ${result.productVersion || ''}`.trim())
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    testing.value = false
  }
}

async function save() {
  if (saving.value) {
    return
  }
  if (!form.name.trim()) {
    ElMessage.warning('请输入数据源名称')
    return
  }
  if (!form.driverId) {
    ElMessage.warning('请选择 JDBC 驱动')
    return
  }
  if (!form.jdbcUrl?.trim()) {
    ElMessage.warning(urlMasked.value ? '历史 URL 已脱敏，请重新输入不含凭据的 JDBC URL' : '请输入 JDBC URL')
    return
  }
  if (editingId.value && passwordMode.value === 'REPLACE' && !form.password) {
    ElMessage.warning('选择 REPLACE 时必须输入新密码；保持原密码请选择 KEEP')
    return
  }
  if (editingId.value && !capabilitiesReady.value) {
    ElMessage.warning('数据源能力尚未完整加载，请关闭后重新打开再保存')
    return
  }
  if (!hasAnyCapability(form.allowedOperations, form.allowTableInfo)) {
    ElMessage.warning('至少保留一项能力：一个 CRUD 操作或查看表结构')
    return
  }
  if (editingId.value && capabilitiesShrinking()) {
    try {
      await ElMessageBox.confirm(
        '收缩数据源能力会立即影响已有 Token、旧 API Key 的有效权限；停用只是暂停，恢复后仍按当前权限计算。确认保存吗？',
        '能力收缩确认',
        { type: 'warning', confirmButtonText: '确认保存', cancelButtonText: '取消' }
      )
    } catch (error) {
      if (error === 'cancel' || error === 'close') {
        return
      }
      throw error
    }
  }
  saving.value = true
  try {
    const payload = buildPayload()
    if (editingId.value) {
      await api.updateDatasource(editingId.value, payload)
    } else {
      await api.createDatasource(payload)
    }
    ElMessage.success('保存成功（连接是否可用请单独点击测试连接确认）')
    dialogVisible.value = false
    await load(page.value)
  } catch (error) {
    if (errorStatus(error) === 409) {
      await load(page.value)
      ElMessage.error('数据源已被其他操作修改，列表已重新加载；请关闭当前编辑后重新打开，再对比并保存')
    } else {
      ElMessage.error(errorMessage(error))
    }
  } finally {
    saving.value = false
  }
}

function capabilitiesShrinking() {
  if (!editingId.value) {
    return false
  }
  const original = new Set(originalCapabilities.value.allowedOperations || [])
  const now = new Set(form.allowedOperations || [])
  for (const operation of original) {
    if (!now.has(operation)) {
      return true
    }
  }
  return originalCapabilities.value.allowTableInfo && !form.allowTableInfo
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
    await load(page.value)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error))
    }
  }
}

function tableLabel(table) {
  return [table.catalog, table.schema, table.table].filter(Boolean).join(' / ')
}

async function openMetadata(row) {
  const request = metadataScope.next()
  metadataSource.value = row
  metadataVisible.value = true
  metadataLoading.value = true
  selectedTable.value = null
  columns.value = []
  tables.value = []
  try {
    const result = await api.listTables(row.id)
    if (metadataScope.isCurrent(request)) {
      tables.value = result
    }
  } catch (error) {
    if (metadataScope.isCurrent(request)) {
      ElMessage.error(errorMessage(error))
    }
  } finally {
    if (metadataScope.isCurrent(request)) {
      metadataLoading.value = false
    }
  }
}

async function selectTable(table) {
  if (!table) {
    return
  }
  const request = columnsScope.next()
  selectedTable.value = table
  columnsLoading.value = true
  columns.value = []
  try {
    const result = await api.listColumns(metadataSource.value.id, table.table, {
      catalog: table.catalog,
      schema: table.schema,
    })
    if (columnsScope.isCurrent(request)) {
      columns.value = result
    }
  } catch (error) {
    if (columnsScope.isCurrent(request)) {
      ElMessage.error(errorMessage(error))
    }
  } finally {
    if (columnsScope.isCurrent(request)) {
      columnsLoading.value = false
    }
  }
}

onBeforeUnmount(() => {
  loadScope.invalidate()
  metadataScope.invalidate()
  columnsScope.invalidate()
})

onMounted(() => load(1))
</script>

<style scoped>
.filter-card {
  margin-bottom: 16px;
}

.pager {
  margin-top: 12px;
  justify-content: flex-end;
}

.inline-fields {
  display: flex;
  align-items: center;
  gap: 10px;
}

.password-input {
  margin-top: 8px;
}

.field-hint {
  color: #909399;
  font-size: 12px;
  line-height: 1.5;
  margin-top: 4px;
}
</style>
