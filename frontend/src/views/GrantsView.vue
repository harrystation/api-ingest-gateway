<template>
  <div>
    <div class="page-header">
      <h2>用户授权</h2>
      <div class="header-actions">
        <el-button :loading="usersLoading" @click="loadUsers">刷新用户</el-button>
        <el-button type="primary" :disabled="!selectedUser" @click="openCreate">新增授权</el-button>
      </div>
    </div>

    <el-card shadow="never" class="filter-card">
      <el-form :inline="true">
        <el-form-item label="用户">
          <el-select
            v-model="selectedUserId"
            filterable
            placeholder="选择 USER"
            style="width: 240px"
            :loading="usersLoading"
            @change="load(1)"
          >
            <el-option
              v-for="user in users"
              :key="user.id"
              :label="`${user.username}（#${user.id}）${user.enabled ? '' : ' - 停用'}`"
              :value="String(user.id)"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="status" style="width: 140px" @change="load(1)">
            <el-option label="当前有效" value="active" />
            <el-option label="已撤销历史" value="revoked" />
            <el-option label="全部" value="all" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :disabled="!selectedUser" @click="load(1)">查询</el-button>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="selectedUser && !selectedUser.enabled"
        type="warning"
        :closable="false"
        show-icon
        title="该用户已停用：新授权可以预配置，但当前有效权限为空，关联 Token 不会自动恢复。"
        class="notice"
      />
    </el-card>

    <el-card shadow="never">
      <el-alert
        v-if="loadError"
        type="error"
        :closable="false"
        show-icon
        :title="`授权加载失败：${loadError}`"
        class="notice"
      >
        <template #default>
          <el-button size="small" @click="load(page)">重试</el-button>
        </template>
      </el-alert>
      <el-table :data="items" v-loading="loading" stripe border empty-text="该用户暂无符合条件的授权">
        <el-table-column label="用户 / 数据源" min-width="200">
          <template #default="{ row }">
            <div class="strong">{{ row.username || selectedUser?.username || '-' }}</div>
            <div class="muted">{{ row.dataSourceName }}（#{{ row.dataSourceId }}）</div>
            <el-tag v-if="!row.dataSourceEnabled" type="warning" size="small">数据源停用</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="授权表" min-width="230">
          <template #default="{ row }">
            <el-tag v-for="item in row.allowedTables" :key="tableKey(item)" size="small" class="tag wrap-tag">
              {{ tableLabel(item) }}
            </el-tag>
            <span v-if="!row.allowedTables?.length" class="muted">无</span>
          </template>
        </el-table-column>
        <el-table-column label="保存的权限" min-width="200">
          <template #default="{ row }">
            <div class="capability-line">
              <span class="capability-label">CRUD</span>
              <el-tag v-for="operation in row.allowedOperations" :key="operation" size="small" class="tag">
                {{ operation }}
              </el-tag>
              <span v-if="!row.allowedOperations?.length" class="muted">无</span>
            </div>
            <div class="capability-line">
              <span class="capability-label">结构</span>
              <el-tag :type="row.allowTableInfo ? 'success' : 'info'" size="small" class="tag">
                {{ row.allowTableInfo ? '允许查看结构' : '不允许查看结构' }}
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="当前有效" min-width="220">
          <template #default="{ row }">
            <div class="capability-line">
              <span class="capability-label">CRUD</span>
              <el-tag
                v-for="operation in row.effectiveAllowedOperations"
                :key="operation"
                size="small"
                type="success"
                class="tag"
              >
                {{ operation }}
              </el-tag>
              <span v-if="!row.effectiveAllowedOperations?.length" class="muted">未生效</span>
            </div>
            <div class="capability-line">
              <span class="capability-label">结构</span>
              <el-tag :type="row.effectiveAllowTableInfo ? 'success' : 'info'" size="small" class="tag">
                {{ row.effectiveAllowTableInfo ? '允许' : '未生效' }}
              </el-tag>
            </div>
            <div class="muted status-reason">{{ statusReason(row) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="版本 / 时间" width="180">
          <template #default="{ row }">
            <div>v{{ row.version }} · {{ row.revoked ? '已撤销' : '当前' }}</div>
            <div class="muted">{{ formatTime(row.updatedAt) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="170" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" :disabled="row.revoked" @click="openEdit(row)">编辑</el-button>
            <el-button link type="danger" :disabled="row.revoked" @click="revoke(row)">撤销</el-button>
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
      :title="editingId ? '编辑用户授权' : '新增用户授权'"
      width="760px"
      destroy-on-close
    >
      <el-alert
        v-if="editingUser && !editingUser.enabled"
        type="warning"
        :closable="false"
        show-icon
        title="目标用户已停用；授权可保存，但当前不会生效。"
        class="notice"
      />
      <el-alert
        v-if="serverGrant"
        type="warning"
        :closable="false"
        show-icon
        class="notice"
        title="授权已被其他操作修改，当前未提交内容已保留。"
      >
        <div>
          服务端最新版本 v{{ serverGrant.version }}，表：{{ serverGrant.allowedTables.map(tableLabel).join('、') || '无' }}；
          CRUD：{{ serverGrant.allowedOperations.join('、') || '无' }}；结构：{{ serverGrant.allowTableInfo ? '允许' : '不允许' }}。
        </div>
        <el-button size="small" class="server-button" @click="useServerGrant">载入服务端最新内容</el-button>
      </el-alert>
      <el-form label-width="120px">
        <el-form-item label="目标用户" required>
          <span class="strong">{{ editingUser?.username }}（#{{ editingUser?.id }}）</span>
          <span v-if="editingUser && !editingUser.enabled" class="muted">（已停用）</span>
        </el-form-item>
        <el-form-item label="数据源" required>
          <el-select
            v-model="form.dataSourceId"
            style="width: 100%"
            :disabled="Boolean(editingId)"
            :loading="datasourcesLoading"
            @change="onDataSourceChange"
          >
            <el-option
              v-for="ds in datasourceOptions"
              :key="ds.id"
              :label="`${ds.name}${ds.enabled ? '' : ' - 停用'}`"
              :value="String(ds.id)"
            />
          </el-select>
          <div class="field-hint">编辑时用户、数据源和授权归属只读；“重新授权”需先撤销当前授权再创建新授权。</div>
        </el-form-item>
        <el-form-item label="授权表" required>
          <el-select
            v-model="form.allowedTables"
            multiple
            filterable
            collapse-tags
            collapse-tags-tooltip
            style="width: 100%"
            placeholder="选择真实物理表"
            :loading="metadataLoading"
          >
            <el-option
              v-for="table in tableOptions"
              :key="tableKey(table)"
              :label="tableLabel(table)"
              :value="tableKey(table)"
            />
          </el-select>
          <div class="field-hint">按 catalog / schema / table 精确定位；同名不同模式表不会合并。</div>
          <el-alert
            v-if="metadataError"
            type="error"
            :closable="false"
            show-icon
            :title="`表元数据加载失败：${metadataError}`"
            class="metadata-alert"
          />
          <el-alert
            v-else-if="!metadataLoading && !tableOptions.length"
            type="info"
            :closable="false"
            show-icon
            title="该数据源没有可选表，或当前元数据为空。"
            class="metadata-alert"
          />
        </el-form-item>
        <el-form-item label="CRUD 权限">
          <el-checkbox-group v-model="form.allowedOperations">
            <el-checkbox v-for="operation in dsAllowedOperations" :key="operation" :label="operation">
              {{ operation }}
            </el-checkbox>
          </el-checkbox-group>
          <div v-if="outOfCeilingOperations.length" class="field-hint warning-text">
            已保存但超出数据源当前上限：{{ outOfCeilingOperations.join('、') }}。保存时需明确收缩，不会静默恢复旧范围。
          </div>
          <div class="field-hint">只能选择数据源当前允许的 CRUD 操作；SELECT 与查看结构互相独立。</div>
        </el-form-item>
        <el-form-item label="查看表结构">
          <el-switch v-model="form.allowTableInfo" :disabled="!dsAllowTableInfo" />
          <div class="field-hint">
            {{ dsAllowTableInfo ? '独立能力，可单独勾选。' : '当前数据源不允许查看表结构。' }}
            <span v-if="outOfCeilingTableInfo">已保存但当前数据源不允许，保存时将收缩。</span>
          </div>
        </el-form-item>
        <el-form-item label="至少一项">
          <el-tag :type="validCapability ? 'success' : 'danger'" size="small">
            {{ validCapability ? '已选择至少一项能力' : '未选择任何能力' }}
          </el-tag>
          <div class="field-hint">可只授权查看表结构而不给任何 CRUD；保存成功后该授权关联的 USER Token 将失效。</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="saving || metadataLoading" @click="save">
          保存
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage, errorStatus } from '../api'
import { createAsyncScope } from '../asyncScope'
import {
  CRUD_OPERATIONS,
  hasAnyCapability,
  mergeTableOptions,
  tableFromKey,
  tableKey,
  tableLabel,
} from '../capabilities'

const users = ref([])
const datasources = ref([])
const selectedUserId = ref('')
const status = ref('active')
const items = ref([])
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const loading = ref(false)
const usersLoading = ref(false)
const datasourcesLoading = ref(false)
const loadError = ref('')
const dialogVisible = ref(false)
const saving = ref(false)
const editingId = ref(null)
const editingVersion = ref(null)
const editingGrant = ref(null)
const serverGrant = ref(null)
const metadataLoading = ref(false)
const metadataError = ref('')
const metadata = ref([])

const listScope = createAsyncScope()
const metadataScope = createAsyncScope()

const form = reactive({
  dataSourceId: '',
  allowedTables: [],
  allowedOperations: [],
  allowTableInfo: false,
})

const selectedUser = computed(() =>
  users.value.find((user) => String(user.id) === String(selectedUserId.value)) || null
)
const editingUser = computed(() => {
  if (editingId.value && editingGrant.value) {
    return users.value.find((user) => String(user.id) === String(editingGrant.value.userId)) || null
  }
  return selectedUser.value
})
const currentDatasource = computed(() =>
  datasources.value.find((ds) => String(ds.id) === String(form.dataSourceId)) || null
)
const datasourceOptions = computed(() =>
  datasources.value.filter((ds) => ds.enabled || (editingId.value && String(ds.id) === String(form.dataSourceId)))
)
const dsAllowedOperations = computed(() =>
  (currentDatasource.value?.allowedOperations || []).filter((operation) => CRUD_OPERATIONS.includes(operation))
)
const dsAllowTableInfo = computed(() => Boolean(currentDatasource.value?.allowTableInfo))
const outOfCeilingOperations = computed(() => {
  if (!editingGrant.value) {
    return []
  }
  return (editingGrant.value.allowedOperations || []).filter(
    (operation) => !dsAllowedOperations.value.includes(operation)
  )
})
const outOfCeilingTableInfo = computed(
  () => Boolean(editingGrant.value?.allowTableInfo) && !dsAllowTableInfo.value
)
const tableOptions = computed(() => {
  const extra = (editingGrant.value?.allowedTables || []).filter(
    (table) => !metadata.value.some((item) => tableKey(item) === tableKey(table))
  )
  return mergeTableOptions(metadata.value, form.allowedTables.map(tableFromKey).concat(extra))
})
const validCapability = computed(() =>
  hasAnyCapability(form.allowedOperations, form.allowTableInfo)
)

function tableLabelForTable(table) {
  return tableLabel(table)
}

function formatTime(value) {
  if (!value) {
    return '-'
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function statusReason(row) {
  if (row.revoked) {
    return '已撤销历史授权；关联 Token 已失效，不能恢复旧 Token'
  }
  if (selectedUser.value && !selectedUser.value.enabled) {
    return '用户已停用，当前不生效'
  }
  if (!row.dataSourceEnabled) {
    return '数据源已停用，当前暂停；恢复后按当前权限计算'
  }
  if ((row.allowedOperations?.length || 0) > 0 && !row.effectiveAllowedOperations?.length) {
    return '数据源当前未允许已保存的 CRUD 操作，有效权限为空'
  }
  if ((row.allowedOperations?.length || 0) > (row.effectiveAllowedOperations?.length || 0)) {
    return '部分 CRUD 操作被数据源当前上限收缩'
  }
  if (row.allowTableInfo && !row.effectiveAllowTableInfo) {
    return '当前不允许查看表结构'
  }
  return '当前生效（仍以每次服务端鉴权为准）'
}

async function loadUsers() {
  usersLoading.value = true
  try {
    const all = await api.listUsers()
    users.value = (all || [])
      .filter((user) => user.role === 'USER')
      .sort((a, b) => Number(a.id) - Number(b.id))
    if (!users.value.some((user) => String(user.id) === String(selectedUserId.value))) {
      selectedUserId.value = users.value.length ? String(users.value[0].id) : ''
    }
    await load(1)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    usersLoading.value = false
  }
}

async function loadDatasources() {
  datasourcesLoading.value = true
  try {
    datasources.value = await api.listDatasources()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    datasourcesLoading.value = false
  }
}

async function load(targetPage = page.value) {
  if (!selectedUserId.value) {
    items.value = []
    total.value = 0
    return
  }
  const request = listScope.next()
  loading.value = true
  loadError.value = ''
  page.value = targetPage
  try {
    const result = await api.listUserGrants(selectedUserId.value, {
      page: targetPage,
      pageSize: pageSize.value,
      status: status.value,
      sort: 'id',
      direction: 'desc',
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

async function reloadListLegalPage() {
  await load(page.value)
  if (!items.value.length && page.value > 1) {
    await load(page.value - 1)
  }
}

function resetForm() {
  form.dataSourceId = ''
  form.allowedTables = []
  form.allowedOperations = []
  form.allowTableInfo = false
  editingId.value = null
  editingVersion.value = null
  editingGrant.value = null
  serverGrant.value = null
  metadata.value = []
  metadataError.value = ''
}

function applyDatasourceCapabilities() {
  const allowed = new Set(currentDatasource.value?.allowedOperations || [])
  form.allowedOperations = form.allowedOperations.filter((operation) => allowed.has(operation))
  if (!currentDatasource.value?.allowTableInfo) {
    form.allowTableInfo = false
  }
}

async function openCreate() {
  if (!selectedUser.value) {
    ElMessage.warning('请先选择一个 USER')
    return
  }
  resetForm()
  const first = datasources.value.find((ds) => ds.enabled)
  form.dataSourceId = first ? String(first.id) : ''
  dialogVisible.value = true
  applyDatasourceCapabilities()
  await loadTables()
}

function openEdit(row) {
  resetForm()
  editingId.value = row.id
  editingVersion.value = row.version
  editingGrant.value = row
  form.dataSourceId = String(row.dataSourceId)
  form.allowedTables = (row.allowedTables || []).map(tableKey)
  const ds = datasources.value.find((item) => String(item.id) === String(row.dataSourceId))
  const allowed = new Set(ds?.allowedOperations || [])
  form.allowedOperations = (row.allowedOperations || []).filter((operation) => allowed.has(operation))
  form.allowTableInfo = Boolean(row.allowTableInfo && ds?.allowTableInfo)
  dialogVisible.value = true
  loadTables()
}

function useServerGrant() {
  if (!serverGrant.value) {
    return
  }
  const grant = serverGrant.value
  editingGrant.value = grant
  editingVersion.value = grant.version
  form.allowedTables = (grant.allowedTables || []).map(tableKey)
  const ds = datasources.value.find((item) => String(item.id) === String(grant.dataSourceId))
  const allowed = new Set(ds?.allowedOperations || [])
  form.allowedOperations = (grant.allowedOperations || []).filter((operation) => allowed.has(operation))
  form.allowTableInfo = Boolean(grant.allowTableInfo && ds?.allowTableInfo)
  serverGrant.value = null
  loadTables()
}

async function onDataSourceChange() {
  form.allowedTables = []
  metadata.value = []
  metadataError.value = ''
  applyDatasourceCapabilities()
  await loadTables()
}

async function loadTables() {
  const request = metadataScope.next()
  metadata.value = []
  metadataError.value = ''
  if (!form.dataSourceId) {
    return
  }
  metadataLoading.value = true
  try {
    const result = await api.listTables(Number(form.dataSourceId))
    if (metadataScope.isCurrent(request)) {
      metadata.value = result
    }
  } catch (error) {
    if (metadataScope.isCurrent(request)) {
      metadataError.value = errorMessage(error)
    }
  } finally {
    if (metadataScope.isCurrent(request)) {
      metadataLoading.value = false
    }
  }
}

async function save() {
  if (saving.value) {
    return
  }
  if (!editingUser.value) {
    ElMessage.warning('请选择目标 USER')
    return
  }
  if (!form.dataSourceId) {
    ElMessage.warning('请选择数据源')
    return
  }
  if (!form.allowedTables.length) {
    ElMessage.warning('至少选择一个授权表')
    return
  }
  if (!validCapability.value) {
    ElMessage.warning('至少选择一项能力：一个 CRUD 操作或查看表结构')
    return
  }
  if (editingId.value) {
    try {
      await ElMessageBox.confirm(
        '保存编辑会递增授权版本，并使该授权关联的所有 USER Token 立即失效；旧 Token 不会因后续恢复权限而复活。确认保存吗？',
        '编辑授权确认',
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
    const allowedTables = form.allowedTables.map(tableFromKey)
    const allowedOperations = [...form.allowedOperations]
    let result
    if (editingId.value) {
      result = await api.updateGrant(editingId.value, {
        allowedTables,
        allowedOperations,
        allowTableInfo: form.allowTableInfo,
        version: editingVersion.value,
      })
    } else {
      result = await api.createUserGrant(editingUser.value.id, {
        dataSourceId: Number(form.dataSourceId),
        allowedTables,
        allowedOperations,
        allowTableInfo: form.allowTableInfo,
      })
    }
    const revoked = result.userTokensRevoked ?? 0
    if (editingId.value) {
      ElMessage.success(`授权已更新；服务端本次撤销关联 USER Token ${revoked} 个`)
    } else {
      ElMessage.success('授权已创建；旧 Token 不会自动恢复')
    }
    dialogVisible.value = false
    await reloadListLegalPage()
  } catch (error) {
    if (errorStatus(error) === 409) {
      await load(page.value)
      if (editingId.value) {
        try {
          serverGrant.value = await api.getGrant(editingId.value)
        } catch {
          serverGrant.value = null
        }
      }
      ElMessage.error('授权版本或当前状态已变化，列表已重新加载；当前未提交内容保留，请对比后处理')
    } else {
      ElMessage.error(errorMessage(error))
    }
  } finally {
    saving.value = false
  }
}

async function revoke(row) {
  try {
    await ElMessageBox.confirm(
      `撤销用户「${row.username}」在数据源「${row.dataSourceName}」的授权吗？撤销后当前指针移除、关联 USER Token 立即失效，旧 Token 不会恢复。`,
      '撤销授权确认',
      { type: 'warning', confirmButtonText: '确认撤销', cancelButtonText: '取消' }
    )
    const result = await api.revokeGrant(row.id, row.version)
    ElMessage.success(`授权已撤销；服务端本次撤销关联 USER Token ${result.userTokensRevoked ?? 0} 个`)
    await reloadListLegalPage()
  } catch (error) {
    if (error === 'cancel' || error === 'close') {
      return
    }
    if (errorStatus(error) === 409) {
      await load(page.value)
      ElMessage.error('授权版本或当前状态已变化，列表已重新加载，请重新确认')
    } else {
      ElMessage.error(errorMessage(error))
    }
  }
}

onMounted(async () => {
  await Promise.all([loadDatasources(), loadUsers()])
})
</script>

<style scoped>
.header-actions {
  display: flex;
  gap: 8px;
}

.filter-card {
  margin-bottom: 16px;
}

.notice {
  margin-bottom: 12px;
}

.pager {
  margin-top: 12px;
  justify-content: flex-end;
}

.strong {
  font-weight: 600;
}

.capability-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 2px;
  margin: 2px 0;
}

.capability-label {
  color: #909399;
  font-size: 12px;
  margin-right: 4px;
}

.status-reason {
  margin-top: 4px;
  line-height: 1.4;
}

.wrap-tag {
  white-space: normal;
  height: auto;
  max-width: 100%;
}

.metadata-alert {
  margin-top: 8px;
}

.warning-text {
  color: #e6a23c;
}

.server-button {
  margin-top: 8px;
}
</style>
