<template>
  <div>
    <div class="page-header">
      <h2>我的数据源</h2>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      show-icon
      class="notice"
      :title="`数据源加载失败：${loadError}`"
    >
      <template #default>
        <el-button size="small" @click="load">重试</el-button>
      </template>
    </el-alert>

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border empty-text="当前没有可用的数据源授权">
        <el-table-column label="数据源" min-width="180">
          <template #default="{ row }">
            <div class="strong">{{ row.dataSourceName }}</div>
            <div class="muted">数据源 #{{ row.dataSourceId }} · 授权 v{{ row.grantVersion }}</div>
          </template>
        </el-table-column>
        <el-table-column label="授权表" min-width="260">
          <template #default="{ row }">
            <el-tag v-for="table in row.allowedTables" :key="tableKey(table)" size="small" class="tag wrap-tag">
              {{ tableLabel(table) }}
            </el-tag>
            <span v-if="!row.allowedTables?.length" class="muted">暂无表</span>
          </template>
        </el-table-column>
        <el-table-column label="当前有效 CRUD" min-width="180">
          <template #default="{ row }">
            <el-tag
              v-for="operation in row.effectiveAllowedOperations"
              :key="operation"
              size="small"
              type="success"
              class="tag"
            >
              {{ operation }}
            </el-tag>
            <span v-if="!row.effectiveAllowedOperations?.length" class="muted">无</span>
          </template>
        </el-table-column>
        <el-table-column label="查看表结构" width="115">
          <template #default="{ row }">
            <el-tag :type="row.effectiveAllowTableInfo ? 'success' : 'info'" size="small">
              {{ row.effectiveAllowTableInfo ? '允许' : '不允许' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right">
          <template #default="{ row }">
            <el-tooltip
              :disabled="row.effectiveAllowTableInfo"
              content="当前授权不允许查看表结构"
              placement="top"
            >
              <span>
                <el-button
                  link
                  type="primary"
                  :disabled="!row.effectiveAllowTableInfo"
                  @click="openMetadata(row)"
                >
                  表 / 列
                </el-button>
              </span>
            </el-tooltip>
            <el-button link type="primary" @click="createToken(row)">创建 Token</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="muted hint">
        这里只展示当前授权的安全投影，不包含 JDBC URL、数据库用户名、密码、驱动路径或连接池配置。
        失去授权后旧 Token 仍可在“我的 Token”中清理。
      </div>
    </el-card>

    <el-dialog
      v-model="metadataVisible"
      :title="`表 / 列：${metadataSource?.dataSourceName || ''}`"
      width="980px"
      @close="closeMetadata"
      destroy-on-close
    >
      <el-row :gutter="16">
        <el-col :span="11">
          <h4>授权表</h4>
          <el-table
            :data="tables"
            v-loading="tablesLoading"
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
          <el-alert
            v-if="tablesError"
            type="error"
            :closable="false"
            show-icon
            :title="`表元数据加载失败：${tablesError}`"
            class="metadata-alert"
          />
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
              <template #default="{ row }">
                {{ row.autoIncrement ? '自增' : row.generated ? '生成' : row.primaryKey ? '主键' : '-' }}
              </template>
            </el-table-column>
          </el-table>
          <el-alert
            v-if="columnsError"
            type="error"
            :closable="false"
            show-icon
            :title="`列元数据加载失败：${columnsError}`"
            class="metadata-alert"
          />
        </el-col>
      </el-row>
    </el-dialog>
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, errorMessage } from '../api'
import { createAsyncScope } from '../asyncScope'
import { tableLabel } from '../capabilities'

const router = useRouter()
const items = ref([])
const loading = ref(false)
const loadError = ref('')
const metadataVisible = ref(false)
const metadataSource = ref(null)
const tables = ref([])
const columns = ref([])
const selectedTable = ref(null)
const tablesLoading = ref(false)
const columnsLoading = ref(false)
const tablesError = ref('')
const columnsError = ref('')

const loadScope = createAsyncScope()
const tablesScope = createAsyncScope()
const columnsScope = createAsyncScope()

function tableKey(table) {
  return JSON.stringify([table?.catalog || '', table?.schema || '', table?.table || ''])
}

async function load() {
  const request = loadScope.next()
  loading.value = true
  loadError.value = ''
  try {
    const result = await api.listMyDataSources()
    if (loadScope.isCurrent(request)) {
      items.value = result
    }
  } catch (error) {
    if (loadScope.isCurrent(request)) {
      loadError.value = errorMessage(error)
    }
  } finally {
    if (loadScope.isCurrent(request)) {
      loading.value = false
    }
  }
}

function createToken(row) {
  router.push({ path: '/me/tokens', query: { create: '1', dataSourceId: String(row.dataSourceId) } })
}

function closeMetadata() {
  tablesScope.invalidate()
  columnsScope.invalidate()
  tablesLoading.value = false
  columnsLoading.value = false
  tables.value = []
  columns.value = []
  selectedTable.value = null
  tablesError.value = ''
  columnsError.value = ''
}

async function openMetadata(row) {
  closeMetadata()
  metadataSource.value = row
  metadataVisible.value = true
  selectedTable.value = null
  tables.value = []
  columns.value = []
  tablesError.value = ''
  columnsError.value = ''
  const request = tablesScope.next()
  tablesLoading.value = true
  try {
    const result = await api.listMyTables(Number(row.dataSourceId))
    if (tablesScope.isCurrent(request)) {
      tables.value = result.tables || []
    }
  } catch (error) {
    if (tablesScope.isCurrent(request)) {
      tablesError.value = errorMessage(error)
    }
  } finally {
    if (tablesScope.isCurrent(request)) {
      tablesLoading.value = false
    }
  }
}

async function selectTable(table) {
  if (!table || !metadataSource.value) {
    return
  }
  const request = columnsScope.next()
  selectedTable.value = table
  columns.value = []
  columnsError.value = ''
  columnsLoading.value = true
  try {
    const result = await api.listMyColumns(Number(metadataSource.value.dataSourceId), table.table, {
      catalog: table.catalog,
      schema: table.schema,
    })
    if (columnsScope.isCurrent(request)) {
      columns.value = result
    }
  } catch (error) {
    if (columnsScope.isCurrent(request)) {
      columnsError.value = errorMessage(error)
    }
  } finally {
    if (columnsScope.isCurrent(request)) {
      columnsLoading.value = false
    }
  }
}

onBeforeUnmount(() => {
  loadScope.invalidate()
  closeMetadata()
})

onMounted(load)
</script>

<style scoped>
.notice {
  margin-bottom: 16px;
}

.strong {
  font-weight: 600;
}

.wrap-tag {
  white-space: normal;
  height: auto;
  max-width: 100%;
}

.hint {
  margin-top: 12px;
  line-height: 1.6;
}

.metadata-alert {
  margin-top: 8px;
}
</style>
