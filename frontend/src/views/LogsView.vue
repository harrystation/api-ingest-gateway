<template>
  <div>
    <div class="page-header">
      <h2>调用日志</h2>
      <el-button :loading="loadingData || loadingLegacy" @click="loadAll">刷新</el-button>
    </div>

    <el-card shadow="never">
      <el-tabs v-model="activeTab">
        <el-tab-pane label="机器 Token 数据 API" name="data">
          <el-form :inline="true" :model="dataFilters" class="filter-row">
            <el-form-item label="时间">
              <el-date-picker
                v-model="dataFilters.timeRange"
                type="datetimerange"
                range-separator="至"
                start-placeholder="开始"
                end-placeholder="结束"
                value-format="YYYY-MM-DDTHH:mm:ss.SSSZ"
              />
            </el-form-item>
            <el-form-item label="数据源">
              <el-select v-model="dataFilters.dataSourceId" clearable placeholder="全部" style="width: 160px" filterable>
                <el-option v-for="ds in datasources" :key="ds.id" :label="ds.name" :value="ds.id" />
              </el-select>
            </el-form-item>
            <el-form-item label="操作">
              <el-select v-model="dataFilters.operation" clearable placeholder="全部" style="width: 120px">
                <el-option v-for="op in operations" :key="op" :label="op" :value="op" />
              </el-select>
            </el-form-item>
            <el-form-item label="状态">
              <el-select v-model="dataFilters.status" clearable placeholder="全部" style="width: 130px">
                <el-option label="SUCCESS" value="SUCCESS" />
                <el-option label="FAILED" value="FAILED" />
                <el-option label="UNCERTAIN" value="UNCERTAIN" />
              </el-select>
            </el-form-item>
            <el-form-item label="requestId">
              <el-input v-model="dataFilters.requestId" clearable placeholder="精确匹配" style="width: 180px" />
            </el-form-item>
            <el-form-item label="traceId">
              <el-input v-model="dataFilters.traceId" clearable placeholder="精确匹配" style="width: 180px" />
            </el-form-item>
            <el-form-item label="Token ID">
              <el-input v-model="dataFilters.tokenId" clearable placeholder="数字" style="width: 110px" />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" @click="loadData(1)">查询</el-button>
              <el-button @click="resetData">重置</el-button>
            </el-form-item>
          </el-form>

          <el-table :data="dataItems" v-loading="loadingData" stripe border>
            <el-table-column label="时间" width="175">
              <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column prop="requestId" label="requestId" min-width="180" show-overflow-tooltip />
            <el-table-column prop="traceId" label="traceId" min-width="190" show-overflow-tooltip />
            <el-table-column prop="tokenId" label="Token" width="80" />
            <el-table-column prop="dataSourceId" label="数据源" width="80" />
            <el-table-column prop="operation" label="操作" width="90" />
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <el-tag :type="statusType(row.status)">{{ row.status }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="inputRows" label="输入行" width="80" />
            <el-table-column prop="returnedRows" label="返回行" width="80" />
            <el-table-column prop="affectedRows" label="影响行" width="80" />
            <el-table-column prop="durationMs" label="总耗时(ms)" width="100" />
            <el-table-column label="操作" width="80" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" @click="openDetail(row, 'data')">详情</el-button>
              </template>
            </el-table-column>
          </el-table>

          <el-pagination
            class="pager"
            background
            layout="total, sizes, prev, pager, next"
            :total="dataTotal"
            v-model:current-page="dataPage"
            v-model:page-size="dataPageSize"
            :page-sizes="[20, 50, 100]"
            @current-change="loadData"
            @size-change="loadData(1)"
          />
        </el-tab-pane>

        <el-tab-pane label="旧 /api/insert" name="legacy">
          <el-form :inline="true" :model="legacyFilters" class="filter-row">
            <el-form-item label="时间">
              <el-date-picker
                v-model="legacyFilters.timeRange"
                type="datetimerange"
                range-separator="至"
                start-placeholder="开始"
                end-placeholder="结束"
                value-format="YYYY-MM-DDTHH:mm:ss.SSSZ"
              />
            </el-form-item>
            <el-form-item label="数据源">
              <el-select v-model="legacyFilters.dataSourceId" clearable placeholder="全部" style="width: 160px" filterable>
                <el-option v-for="ds in datasources" :key="ds.id" :label="ds.name" :value="ds.id" />
              </el-select>
            </el-form-item>
            <el-form-item label="状态">
              <el-select v-model="legacyFilters.status" clearable placeholder="全部" style="width: 130px">
                <el-option label="SUCCESS" value="SUCCESS" />
                <el-option label="FAILED" value="FAILED" />
              </el-select>
            </el-form-item>
            <el-form-item label="requestId">
              <el-input v-model="legacyFilters.requestId" clearable placeholder="精确匹配" style="width: 180px" />
            </el-form-item>
            <el-form-item label="API Key ID">
              <el-input v-model="legacyFilters.apiKeyId" clearable placeholder="数字" style="width: 110px" />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" @click="loadLegacy(1)">查询</el-button>
              <el-button @click="resetLegacy">重置</el-button>
            </el-form-item>
          </el-form>

          <el-table :data="legacyItems" v-loading="loadingLegacy" stripe border>
            <el-table-column label="时间" width="175">
              <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column prop="requestId" label="requestId" min-width="180" show-overflow-tooltip />
            <el-table-column prop="apiKeyId" label="API Key" width="90" />
            <el-table-column prop="dataSourceId" label="数据源" width="80" />
            <el-table-column prop="tableName" label="目标表" min-width="150" />
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="statusType(row.status)">{{ row.status }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="rowCount" label="行数" width="70" />
            <el-table-column prop="affectedRows" label="影响行" width="80" />
            <el-table-column prop="durationMs" label="耗时(ms)" width="90" />
            <el-table-column label="操作" width="80" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" @click="openDetail(row, 'legacy')">详情</el-button>
              </template>
            </el-table-column>
          </el-table>

          <el-pagination
            class="pager"
            background
            layout="total, sizes, prev, pager, next"
            :total="legacyTotal"
            v-model:current-page="legacyPage"
            v-model:page-size="legacyPageSize"
            :page-sizes="[20, 50, 100]"
            @current-change="loadLegacy"
            @size-change="loadLegacy(1)"
          />
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog v-model="detailVisible" title="调用日志详情" width="760px" destroy-on-close>
      <el-alert
        v-if="detail?.status === 'UNCERTAIN' || detail?.errorCode === 'TARGET_RESULT_UNCERTAIN'"
        type="warning"
        :closable="false"
        show-icon
        title="该次写入结果不确定，超时或取消不代表已经回滚；请结合目标库和业务键核对。"
        class="detail-note"
      />
      <el-descriptions :column="2" border>
        <el-descriptions-item label="时间">{{ displayTime(detail?.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="requestId">{{ display(detail?.requestId) }}</el-descriptions-item>
        <template v-if="detailType === 'data'">
          <el-descriptions-item label="traceId">{{ display(detail?.traceId) }}</el-descriptions-item>
          <el-descriptions-item label="Token ID">{{ display(detail?.tokenId) }}</el-descriptions-item>
          <el-descriptions-item label="数据源 ID">{{ display(detail?.dataSourceId) }}</el-descriptions-item>
          <el-descriptions-item label="插件">{{ display(detail?.inputPluginCode) }}</el-descriptions-item>
          <el-descriptions-item label="目标表">{{ display(detail?.tableName) }}</el-descriptions-item>
          <el-descriptions-item label="操作">{{ display(detail?.operation) }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ display(detail?.status) }}</el-descriptions-item>
          <el-descriptions-item label="事务模式">{{ boolLabel(detail?.transactional) }}</el-descriptions-item>
          <el-descriptions-item label="输入行数">{{ display(detail?.inputRows) }}</el-descriptions-item>
          <el-descriptions-item label="返回行数">{{ display(detail?.returnedRows) }}</el-descriptions-item>
          <el-descriptions-item label="影响行数">{{ display(detail?.affectedRows) }}</el-descriptions-item>
          <el-descriptions-item label="影响行数可靠">{{ boolLabel(detail?.affectedRowsReliable) }}</el-descriptions-item>
          <el-descriptions-item label="排队耗时(ms)">{{ display(detail?.queueWaitMs) }}</el-descriptions-item>
          <el-descriptions-item label="执行耗时(ms)">{{ display(detail?.executionMs) }}</el-descriptions-item>
          <el-descriptions-item label="总耗时(ms)">{{ display(detail?.durationMs) }}</el-descriptions-item>
          <el-descriptions-item label="错误码">{{ display(detail?.errorCode) }}</el-descriptions-item>
          <el-descriptions-item label="sqlState">{{ display(detail?.sqlState) }}</el-descriptions-item>
          <el-descriptions-item label="vendorCode">{{ display(detail?.vendorCode) }}</el-descriptions-item>
          <el-descriptions-item label="脱敏错误" :span="2">{{ display(detail?.safeErrorMessage) }}</el-descriptions-item>
        </template>
        <template v-else>
          <el-descriptions-item label="API Key ID">{{ display(detail?.apiKeyId) }}</el-descriptions-item>
          <el-descriptions-item label="数据源 ID">{{ display(detail?.dataSourceId) }}</el-descriptions-item>
          <el-descriptions-item label="目标表">{{ display(detail?.tableName) }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ display(detail?.status) }}</el-descriptions-item>
          <el-descriptions-item label="行数">{{ display(detail?.rowCount) }}</el-descriptions-item>
          <el-descriptions-item label="影响行数">{{ display(detail?.affectedRows) }}</el-descriptions-item>
          <el-descriptions-item label="耗时(ms)">{{ display(detail?.durationMs) }}</el-descriptions-item>
          <el-descriptions-item label="脱敏错误" :span="2">{{ display(detail?.errorMessage) }}</el-descriptions-item>
        </template>
      </el-descriptions>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const activeTab = ref('data')
const datasources = ref([])
const operations = ['INSERT', 'SELECT', 'UPDATE', 'DELETE', 'TABLE_INFO']

const dataItems = ref([])
const legacyItems = ref([])
const loadingData = ref(false)
const loadingLegacy = ref(false)
const dataPage = ref(1)
const dataPageSize = ref(20)
const dataTotal = ref(0)
const legacyPage = ref(1)
const legacyPageSize = ref(20)
const legacyTotal = ref(0)
const dataFilters = reactive({
  timeRange: [],
  dataSourceId: '',
  operation: '',
  status: '',
  requestId: '',
  traceId: '',
  tokenId: '',
})
const legacyFilters = reactive({
  timeRange: [],
  dataSourceId: '',
  status: '',
  requestId: '',
  apiKeyId: '',
})
const detailVisible = ref(false)
const detail = ref(null)
const detailType = ref('data')

function formatTime(value) {
  if (!value) {
    return '-'
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function displayTime(value) {
  return value ? formatTime(value) : '未记录'
}

function display(value) {
  return value === null || value === undefined || value === '' ? '未记录' : String(value)
}

function boolLabel(value) {
  if (value === null || value === undefined) {
    return '未记录'
  }
  return value ? '是' : '否'
}

function statusType(status) {
  if (status === 'SUCCESS') {
    return 'success'
  }
  if (status === 'UNCERTAIN') {
    return 'warning'
  }
  return 'danger'
}

function rangeParams(filters) {
  if (!filters.timeRange || filters.timeRange.length !== 2) {
    return {}
  }
  return { from: filters.timeRange[0], to: filters.timeRange[1] }
}

function compact(value) {
  return value === null || value === undefined || value === '' ? undefined : value
}

async function loadData(page = dataPage.value) {
  loadingData.value = true
  dataPage.value = page
  try {
    const result = await api.listDataCallLogs({
      page,
      pageSize: dataPageSize.value,
      sort: 'createdAt',
      direction: 'desc',
      ...rangeParams(dataFilters),
      dataSourceId: compact(dataFilters.dataSourceId),
      operation: compact(dataFilters.operation),
      status: compact(dataFilters.status),
      requestId: compact(dataFilters.requestId),
      traceId: compact(dataFilters.traceId),
      tokenId: compact(dataFilters.tokenId),
    })
    dataItems.value = result.items || []
    dataTotal.value = result.total || 0
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loadingData.value = false
  }
}

async function loadLegacy(page = legacyPage.value) {
  loadingLegacy.value = true
  legacyPage.value = page
  try {
    const result = await api.listLogsPage({
      page,
      pageSize: legacyPageSize.value,
      sort: 'createdAt',
      direction: 'desc',
      ...rangeParams(legacyFilters),
      dataSourceId: compact(legacyFilters.dataSourceId),
      status: compact(legacyFilters.status),
      requestId: compact(legacyFilters.requestId),
      apiKeyId: compact(legacyFilters.apiKeyId),
    })
    legacyItems.value = result.items || []
    legacyTotal.value = result.total || 0
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loadingLegacy.value = false
  }
}

async function loadAll() {
  await Promise.all([loadData(dataPage.value), loadLegacy(legacyPage.value)])
}

function resetData() {
  Object.assign(dataFilters, {
    timeRange: [],
    dataSourceId: '',
    operation: '',
    status: '',
    requestId: '',
    traceId: '',
    tokenId: '',
  })
  loadData(1)
}

function resetLegacy() {
  Object.assign(legacyFilters, {
    timeRange: [],
    dataSourceId: '',
    status: '',
    requestId: '',
    apiKeyId: '',
  })
  loadLegacy(1)
}

function openDetail(row, type) {
  detail.value = row
  detailType.value = type
  detailVisible.value = true
}

onMounted(async () => {
  try {
    datasources.value = await api.listDatasources()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  }
  await loadAll()
})
</script>

<style scoped>
.filter-row {
  margin-bottom: 4px;
}

.pager {
  margin-top: 12px;
  justify-content: flex-end;
}

.detail-note {
  margin-bottom: 12px;
}
</style>
