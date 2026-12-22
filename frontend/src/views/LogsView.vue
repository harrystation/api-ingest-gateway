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
            <el-form-item label="requestId">
              <el-input v-model="dataFilters.requestId" clearable placeholder="精确匹配" style="width: 220px" />
            </el-form-item>
            <el-form-item label="操作">
              <el-select v-model="dataFilters.operation" clearable placeholder="全部" style="width: 130px">
                <el-option v-for="op in operations" :key="op" :label="op" :value="op" />
              </el-select>
            </el-form-item>
            <el-form-item label="状态">
              <el-select v-model="dataFilters.status" clearable placeholder="全部" style="width: 130px">
                <el-option label="SUCCESS" value="SUCCESS" />
                <el-option label="FAILED" value="FAILED" />
                <el-option label="TIMEOUT" value="TIMEOUT" />
              </el-select>
            </el-form-item>
            <el-form-item>
              <el-button type="primary" @click="loadData">查询</el-button>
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
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="statusType(row.status)">{{ row.status }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="inputRows" label="输入行" width="80" />
            <el-table-column prop="returnedRows" label="返回行" width="80" />
            <el-table-column prop="affectedRows" label="影响行" width="80" />
            <el-table-column prop="queueWaitMs" label="排队(ms)" width="90" />
            <el-table-column prop="executionMs" label="执行(ms)" width="90" />
            <el-table-column prop="durationMs" label="总耗时(ms)" width="100" />
            <el-table-column prop="errorCode" label="错误码" width="160" />
            <el-table-column prop="safeErrorMessage" label="安全错误信息" min-width="240" show-overflow-tooltip />
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="旧 /api/insert" name="legacy">
          <el-table :data="legacyItems" v-loading="loadingLegacy" stripe border>
            <el-table-column label="时间" width="180">
              <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column prop="requestId" label="requestId" min-width="180" />
            <el-table-column prop="tableName" label="目标表" min-width="160" />
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="statusType(row.status)">{{ row.status }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="rowCount" label="行数" width="70" />
            <el-table-column prop="affectedRows" label="影响行数" width="90" />
            <el-table-column prop="durationMs" label="耗时(ms)" width="90" />
            <el-table-column prop="errorMessage" label="错误信息" min-width="240" show-overflow-tooltip />
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const activeTab = ref('data')
const dataItems = ref([])
const legacyItems = ref([])
const loadingData = ref(false)
const loadingLegacy = ref(false)
const operations = ['INSERT', 'SELECT', 'UPDATE', 'DELETE']
const dataFilters = reactive({ requestId: '', operation: '', status: '' })

function formatTime(value) {
  if (!value) {
    return '-'
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function statusType(status) {
  return status === 'SUCCESS' ? 'success' : 'danger'
}

async function loadData() {
  loadingData.value = true
  try {
    dataItems.value = await api.listDataCallLogs({
      limit: 200,
      requestId: dataFilters.requestId || undefined,
      operation: dataFilters.operation || undefined,
      status: dataFilters.status || undefined,
    })
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loadingData.value = false
  }
}

async function loadLegacy() {
  loadingLegacy.value = true
  try {
    legacyItems.value = await api.listLogs(200)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loadingLegacy.value = false
  }
}

function loadAll() {
  loadData()
  loadLegacy()
}

function resetData() {
  Object.assign(dataFilters, { requestId: '', operation: '', status: '' })
  loadData()
}

onMounted(loadAll)
</script>

<style scoped>
.filter-row {
  margin-bottom: 4px;
}
</style>
