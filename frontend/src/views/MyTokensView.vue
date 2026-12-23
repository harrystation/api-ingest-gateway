<template>
  <div>
    <div class="page-header">
      <h2>我的 Token</h2>
      <el-tooltip
        :disabled="datasources.length > 0"
        content="当前没有可用授权，无法创建新 Token；仍可撤销或删除自己的旧 Token"
        placement="bottom"
      >
        <span>
          <el-button type="primary" :disabled="!datasources.length" @click="openCreate()">创建 Token</el-button>
        </span>
      </el-tooltip>
    </div>

    <el-alert
      v-if="datasourcesError"
      type="warning"
      :closable="false"
      show-icon
      class="notice"
      :title="`数据源授权刷新失败：${datasourcesError}。Token 列表仍可清理旧 Token。`"
    >
      <template #default>
        <el-button size="small" @click="loadDatasources">重试</el-button>
      </template>
    </el-alert>

    <el-card shadow="never" class="filter-card">
      <el-form :inline="true" :model="filters">
        <el-form-item label="状态">
          <el-select v-model="filters.status" style="width: 140px">
            <el-option label="有效 Token" value="active" />
            <el-option label="已撤销" value="revoked" />
            <el-option label="全部" value="all" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称">
          <el-input v-model="filters.name" clearable placeholder="包含匹配" style="width: 160px" />
        </el-form-item>
        <el-form-item label="数据源">
          <el-select v-model="filters.dataSourceId" clearable placeholder="全部" style="width: 190px">
            <el-option
              v-for="ds in datasources"
              :key="ds.dataSourceId"
              :label="ds.dataSourceName"
              :value="ds.dataSourceId"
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
        <el-button
          type="danger"
          :disabled="!selectedIds.length || deleting"
          :loading="deleting"
          @click="removeTokens(selectedIds)"
        >
          批量删除已撤销 Token（{{ selectedIds.length }}/100）
        </el-button>
        <span class="muted toolbar-hint">只允许删除已撤销项，最多 100 个；操作后列表按最新总数刷新。</span>
      </div>
      <el-alert
        v-if="loadError"
        type="error"
        :closable="false"
        show-icon
        class="notice"
        :title="`Token 加载失败：${loadError}`"
      >
        <template #default>
          <el-button size="small" @click="load(page)">重试</el-button>
        </template>
      </el-alert>
      <el-table
        :data="items"
        v-loading="loading"
        stripe
        border
        row-key="id"
        empty-text="暂无 Token"
        @selection-change="rows => selectedIds = rows.map(row => row.id)"
      >
        <el-table-column type="selection" width="45" :selectable="row => row.revoked" />
        <el-table-column label="名称 / 前缀" min-width="170">
          <template #default="{ row }">
            <div class="strong">{{ row.name }}</div>
            <div class="muted">{{ row.tokenPrefix }}</div>
          </template>
        </el-table-column>
        <el-table-column label="数据源" min-width="160">
          <template #default="{ row }">
            <div>{{ datasourceName(row.dataSourceId) }}</div>
            <div class="muted">插件：{{ row.inputPluginCode }}</div>
            <el-tag v-if="!sourceAvailable(row)" type="warning" size="small">当前不可用</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="statusType(row)">{{ statusText(row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="授权表" min-width="210">
          <template #default="{ row }">
            <el-tag v-for="table in row.allowedTables" :key="tableKey(table)" size="small" class="tag wrap-tag">
              {{ tableLabel(table) }}
            </el-tag>
            <span v-if="!row.allowedTables?.length" class="muted">无</span>
          </template>
        </el-table-column>
        <el-table-column label="配置的权限" min-width="170">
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
        <el-table-column label="当前有效" min-width="170">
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
            <el-tag :type="row.effectiveAllowTableInfo ? 'success' : 'info'" size="small" class="tag">
              {{ row.effectiveAllowTableInfo ? '有效结构' : '无有效结构' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="到期时间" width="160">
          <template #default="{ row }">{{ formatTime(row.expiresAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="235" fixed="right">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :disabled="row.revoked || !sourceAvailable(row)"
              @click="openEdit(row)"
            >
              编辑
            </el-button>
            <el-button
              link
              type="primary"
              :loading="rotatingIds.has(row.id)"
              :disabled="row.revoked || row.expired || !sourceAvailable(row) || rotatingIds.has(row.id)"
              @click="rotate(row)"
            >
              轮换
            </el-button>
            <el-button v-if="!row.revoked" link type="danger" @click="revoke(row)">撤销</el-button>
            <el-button v-else link type="danger" :disabled="deleting" @click="removeTokens([row.id])">
              删除
            </el-button>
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
          <el-select
            v-model="form.dataSourceId"
            style="width: 100%"
            :disabled="Boolean(editingId)"
            @change="onDataSourceChange"
          >
            <el-option
              v-for="ds in datasources"
              :key="ds.dataSourceId"
              :label="ds.dataSourceName"
              :value="ds.dataSourceId"
            />
          </el-select>
          <div class="field-hint">数据源、授权和归属由服务端按当前授权决定；编辑时数据源只读。</div>
        </el-form-item>
        <el-form-item label="输入插件">
          <span class="readonly-value">json（固定）</span>
        </el-form-item>
        <el-form-item label="允许表" required>
          <el-select
            v-model="form.allowedTables"
            multiple
            filterable
            collapse-tags
            collapse-tags-tooltip
            style="width: 100%"
            placeholder="授权表子集"
          >
            <el-option
              v-for="table in tableOptions"
              :key="tableKey(table)"
              :label="tableLabel(table)"
              :value="tableKey(table)"
            />
          </el-select>
          <div class="field-hint">只能选择当前授权内的真实表；同名不同模式表不会合并。</div>
        </el-form-item>
        <el-form-item label="允许操作">
          <el-checkbox-group v-model="form.allowedOperations">
            <el-checkbox
              v-for="operation in sourceEffectiveOperations"
              :key="operation"
              :label="operation"
            >
              {{ operation }}
            </el-checkbox>
          </el-checkbox-group>
          <div v-if="outOfCeilingOperations.length" class="field-hint warning-text">
            已保存但当前授权不再允许：{{ outOfCeilingOperations.join('、') }}。保存时会收缩，不会恢复旧范围。
          </div>
          <div class="field-hint">可只创建表格结构 Token，不必选择任何 CRUD 操作。</div>
        </el-form-item>
        <el-form-item label="查看表结构">
          <el-switch v-model="form.allowTableInfo" :disabled="!sourceAllowTableInfo" />
          <div class="field-hint">
            {{ sourceAllowTableInfo ? '与服务端授权/数据源能力取交集。' : '当前授权或数据源不允许查看表结构。' }}
            <span v-if="outOfCeilingTableInfo">已保存但当前不允许，保存时会收缩。</span>
          </div>
        </el-form-item>
        <el-form-item label="至少一项">
          <el-tag :type="validCapability ? 'success' : 'danger'" size="small">
            {{ validCapability ? '已选择至少一项能力' : '未选择任何能力' }}
          </el-tag>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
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
        <el-button type="primary" :loading="saving" :disabled="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="rawDialogVisible"
      title="Token 已生成"
      width="560px"
      @closed="clearSecret"
    >
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="Token 只显示这一次，请立即复制并妥善保存。关闭、离开页面或切换账号后将立即清除。"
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
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage, errorStatus, getSessionGeneration } from '../api'
import { createAsyncScope, createLifecycleScope } from '../asyncScope'
import { hasAnyCapability, mergeTableOptions, tableFromKey, tableKey, tableLabel } from '../capabilities'

const route = useRoute()
const router = useRouter()
const items = ref([])
const datasources = ref([])
const loading = ref(false)
const loadError = ref('')
const datasourcesError = ref('')
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const selectedIds = ref([])
const deleting = ref(false)
const dialogVisible = ref(false)
const rawDialogVisible = ref(false)
const rawToken = ref('')
const actionScope = createLifecycleScope(getSessionGeneration)
const rotatingIds = reactive(new Set())
const saving = ref(false)
const editingId = ref(null)
const editingRow = ref(null)

const filters = reactive({ status: 'active', name: '', dataSourceId: '' })
const form = reactive({
  name: '',
  dataSourceId: '',
  allowedTables: [],
  allowedOperations: [],
  allowTableInfo: false,
  enabled: true,
  expiresAt: null,
})

const listScope = createAsyncScope()
const dataSourceScope = createAsyncScope()

const currentSource = computed(() =>
  datasources.value.find((source) => String(source.dataSourceId) === String(form.dataSourceId)) || null
)
const sourceEffectiveOperations = computed(() => currentSource.value?.effectiveAllowedOperations || [])
const sourceAllowTableInfo = computed(() => Boolean(currentSource.value?.effectiveAllowTableInfo))
const tableOptions = computed(() => {
  const sourceTables = currentSource.value?.allowedTables || []
  const extra = (editingRow.value?.allowedTables || []).filter(
    (table) => !sourceTables.some((item) => tableKey(item) === tableKey(table))
  )
  return mergeTableOptions(sourceTables, form.allowedTables.map(tableFromKey).concat(extra))
})
const outOfCeilingOperations = computed(() => {
  if (!editingRow.value) {
    return []
  }
  return (editingRow.value.allowedOperations || []).filter(
    (operation) => !sourceEffectiveOperations.value.includes(operation)
  )
})
const outOfCeilingTableInfo = computed(
  () => Boolean(editingRow.value?.allowTableInfo) && !sourceAllowTableInfo.value
)
const validCapability = computed(() =>
  hasAnyCapability(form.allowedOperations, form.allowTableInfo)
)

function datasourceName(id) {
  const found = datasources.value.find((item) => String(item.dataSourceId) === String(id))
  return found ? found.dataSourceName : '当前授权不可用'
}

function sourceAvailable(row) {
  return datasources.value.some((source) => String(source.dataSourceId) === String(row.dataSourceId))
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

async function loadDatasources() {
  const request = dataSourceScope.next()
  datasourcesError.value = ''
  try {
    const result = await api.listMyDataSources()
    if (dataSourceScope.isCurrent(request)) {
      datasources.value = result
    }
  } catch (error) {
    if (dataSourceScope.isCurrent(request)) {
      datasources.value = []
      datasourcesError.value = errorMessage(error)
    }
  }
}

async function load(targetPage = page.value) {
  const request = listScope.next()
  loading.value = true
  loadError.value = ''
  page.value = targetPage
  try {
    const result = await api.listMyTokensPage({
      page: targetPage,
      pageSize: pageSize.value,
      sort: 'id',
      direction: 'desc',
      status: filters.status,
      name: filters.name || undefined,
      dataSourceId: filters.dataSourceId || undefined,
    })
    if (!listScope.isCurrent(request)) {
      return
    }
    items.value = result.items || []
    total.value = result.total || 0
  } catch (error) {
    if (listScope.isCurrent(request)) {
      loadError.value = errorMessage(error)
    }
  } finally {
    if (listScope.isCurrent(request)) {
      loading.value = false
    }
  }
}

function resetFilter() {
  Object.assign(filters, { status: 'active', name: '', dataSourceId: '' })
  load(1)
}

async function reloadLegalPage() {
  await load(page.value)
  if (!items.value.length && page.value > 1) {
    await load(page.value - 1)
  }
}

function resetForm() {
  form.name = ''
  form.dataSourceId = ''
  form.allowedTables = []
  form.allowedOperations = []
  form.allowTableInfo = false
  form.enabled = true
  form.expiresAt = null
  editingId.value = null
  editingRow.value = null
  dialogVisible.value = false
}

function applySourceDefaults({ preferInsert = true } = {}) {
  const source = currentSource.value
  if (!source) {
    form.allowedOperations = []
    form.allowTableInfo = false
    return
  }
  const effective = source.effectiveAllowedOperations || []
  if (preferInsert && effective.includes('INSERT')) {
    form.allowedOperations = ['INSERT']
  } else if (preferInsert) {
    form.allowedOperations = []
  } else {
    form.allowedOperations = form.allowedOperations.filter((operation) => effective.includes(operation))
  }
  if (!source.effectiveAllowTableInfo) {
    form.allowTableInfo = false
  }
}

function openCreate(preselected) {
  if (!datasources.value.length) {
    ElMessage.warning('当前没有可用数据源授权，不能创建新 Token；仍可清理旧 Token')
    return
  }
  resetForm()
  const first = datasources.value.find((source) => String(source.dataSourceId) === String(preselected))
    || datasources.value[0]
  form.dataSourceId = first.dataSourceId
  applySourceDefaults({ preferInsert: true })
  dialogVisible.value = true
}

function openEdit(row) {
  resetForm()
  editingId.value = row.id
  editingRow.value = row
  form.name = row.name
  form.dataSourceId = row.dataSourceId
  form.allowedTables = (row.allowedTables || []).map(tableKey)
  form.allowedOperations = (row.allowedOperations || []).filter((operation) =>
    sourceEffectiveOperations.value.includes(operation)
  )
  form.allowTableInfo = Boolean(row.allowTableInfo && sourceAllowTableInfo.value)
  form.enabled = row.enabled
  form.expiresAt = row.expiresAt ? new Date(row.expiresAt) : null
  dialogVisible.value = true
}

function onDataSourceChange() {
  form.allowedTables = []
  applySourceDefaults({ preferInsert: true })
}

function validate() {
  if (!form.name.trim()) {
    ElMessage.warning('请输入 Token 名称')
    return false
  }
  if (!form.dataSourceId) {
    ElMessage.warning('请选择数据源')
    return false
  }
  if (!form.allowedTables.length) {
    ElMessage.warning('至少选择一个允许表')
    return false
  }
  if (!validCapability.value) {
    ElMessage.warning('至少选择一项能力：一个 CRUD 操作或查看表结构')
    return false
  }
  return true
}

async function save() {
  if (saving.value) {
    return
  }
  if (!validate()) {
    return
  }
  const action = actionScope.capture()
  saving.value = true
  try {
    const allowedTables = form.allowedTables.map(tableFromKey)
    const allowedOperations = [...form.allowedOperations]
    const expiresAt = form.expiresAt ? new Date(form.expiresAt).toISOString() : null
    if (editingId.value) {
      await api.updateMyToken(editingId.value, {
        name: form.name.trim(),
        allowedTables,
        allowedOperations,
        allowTableInfo: form.allowTableInfo,
        enabled: form.enabled,
        expiresAt,
      })
      if (actionScope.isCurrent(action)) {
        ElMessage.success('Token 已更新')
        dialogVisible.value = false
        await reloadLegalPage()
      }
    } else {
      const created = await api.createMyToken({
        name: form.name.trim(),
        dataSourceId: Number(form.dataSourceId),
        allowedTables,
        allowedOperations,
        allowTableInfo: form.allowTableInfo,
        enabled: form.enabled,
        expiresAt,
      })
      if (actionScope.isCurrent(action)) {
        dialogVisible.value = false
        rawToken.value = created.token
        rawDialogVisible.value = true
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
      ElMessage.error('Token 或授权状态已变化，列表已重新加载；请重新检查后再操作')
    } else {
      ElMessage.error(errorMessage(error))
    }
  } finally {
    saving.value = false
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
    const result = await api.rotateMyToken(row.id)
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

async function revoke(row) {
  try {
    await ElMessageBox.confirm(
      `确定撤销 Token「${row.name}」吗？撤销后不可恢复，仍可删除已撤销项。`,
      '撤销确认',
      { type: 'warning', confirmButtonText: '确认撤销', cancelButtonText: '取消' }
    )
    await api.revokeMyToken(row.id)
    ElMessage.success('Token 已撤销')
    await reloadLegalPage()
  } catch (error) {
    if (error === 'cancel' || error === 'close') {
      return
    }
    ElMessage.error(errorMessage(error))
  }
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
    await ElMessageBox.confirm(
      '从列表中移除所选已撤销 Token，历史调用和审计记录仍保留。此操作不可恢复。',
      '删除已撤销 Token',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
    deleting.value = true
    await api.deleteMyTokens(ids)
    selectedIds.value = []
    ElMessage.success('已移除，历史记录保留')
    await reloadLegalPage()
  } catch (error) {
    if (error === 'cancel' || error === 'close') {
      return
    }
    await reloadLegalPage()
    ElMessage.error(errorMessage(error))
  } finally {
    deleting.value = false
  }
}

function clearSecret() {
  rawToken.value = ''
}

function onSessionCleared() {
  actionScope.invalidate()
  listScope.invalidate()
  dataSourceScope.invalidate()
  rawDialogVisible.value = false
  clearSecret()
  dialogVisible.value = false
}

function cleanup() {
  actionScope.invalidate()
  listScope.invalidate()
  dataSourceScope.invalidate()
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

onMounted(async () => {
  window.addEventListener('app-session-cleared', onSessionCleared)
  await Promise.all([loadDatasources(), load(1)])
  const queryCreate = route.query.create === '1'
  const queryDataSourceId = route.query.dataSourceId
  if (queryCreate) {
    await router.replace('/me/tokens')
    openCreate(queryDataSourceId)
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('app-session-cleared', onSessionCleared)
  cleanup()
})
</script>

<style scoped>
.notice {
  margin-bottom: 12px;
}

.filter-card {
  margin-bottom: 16px;
}

.pager {
  margin-top: 12px;
  justify-content: flex-end;
}

.strong {
  font-weight: 600;
}

.token-table-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}

.toolbar-hint {
  line-height: 1.5;
}

.wrap-tag {
  white-space: normal;
  height: auto;
  max-width: 100%;
}

.capability-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 2px;
  margin: 2px 0;
}

.readonly-value {
  color: #606266;
}

.warning-text {
  color: #e6a23c;
}

.raw-token-input {
  margin-top: 16px;
}
</style>
