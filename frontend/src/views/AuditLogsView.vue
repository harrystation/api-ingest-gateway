<template>
  <div>
    <div class="page-header">
      <h2>审计日志</h2>
      <el-button :loading="loading" @click="load(page)">刷新</el-button>
    </div>

    <el-card shadow="never" class="filter-card">
      <el-form :inline="true" :model="filters">
        <el-form-item label="时间">
          <el-date-picker
            v-model="filters.timeRange"
            type="datetimerange"
            range-separator="至"
            start-placeholder="开始"
            end-placeholder="结束"
            value-format="YYYY-MM-DDTHH:mm:ss.SSSZ"
          />
        </el-form-item>
        <el-form-item label="操作者">
          <el-input v-model="filters.actor" clearable placeholder="用户名" style="width: 150px" />
        </el-form-item>
        <el-form-item label="动作">
          <el-input v-model="filters.action" clearable placeholder="如 SETTINGS_UPDATE" style="width: 200px" />
        </el-form-item>
        <el-form-item label="结果">
          <el-select v-model="filters.result" clearable placeholder="全部" style="width: 120px">
            <el-option label="成功" value="SUCCESS" />
            <el-option label="失败" value="FAILED" />
          </el-select>
        </el-form-item>
        <el-form-item label="对象类型">
          <el-input v-model="filters.objectType" clearable placeholder="如 settings" style="width: 160px" />
        </el-form-item>
        <el-form-item label="对象 ID">
          <el-input v-model="filters.objectId" clearable placeholder="内部 ID" style="width: 130px" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="load(1)">查询</el-button>
          <el-button @click="reset">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border>
        <el-table-column prop="id" label="ID" width="80" />
        <el-table-column label="时间" width="175">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column prop="actorUsername" label="操作者" width="120" />
        <el-table-column prop="action" label="动作" min-width="210" show-overflow-tooltip />
        <el-table-column label="对象" width="170">
          <template #default="{ row }">
            {{ row.objectType || '-' }}<span v-if="row.objectId"> / {{ row.objectId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="结果" width="90">
          <template #default="{ row }">
            <el-tag :type="row.result === 'SUCCESS' ? 'success' : 'danger'">{{ row.result }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="summary" label="安全摘要" min-width="260" show-overflow-tooltip />
        <el-table-column label="操作" width="80" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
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

    <el-dialog v-model="detailVisible" title="审计详情" width="720px" destroy-on-close>
      <el-descriptions :column="2" border>
        <el-descriptions-item label="时间">{{ formatTime(detail?.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="操作者">{{ display(detail?.actorUsername) }}</el-descriptions-item>
        <el-descriptions-item label="动作">{{ display(detail?.action) }}</el-descriptions-item>
        <el-descriptions-item label="结果">{{ display(detail?.result) }}</el-descriptions-item>
        <el-descriptions-item label="对象类型">{{ display(detail?.objectType) }}</el-descriptions-item>
        <el-descriptions-item label="对象 ID">{{ display(detail?.objectId) }}</el-descriptions-item>
        <el-descriptions-item label="来源 IP">{{ display(detail?.sourceIp) }}</el-descriptions-item>
        <el-descriptions-item label="traceId">{{ display(detail?.traceId) }}</el-descriptions-item>
        <el-descriptions-item label="安全摘要" :span="2">{{ display(detail?.summary) }}</el-descriptions-item>
      </el-descriptions>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const loading = ref(false)
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const detailVisible = ref(false)
const detail = ref(null)
const filters = reactive({
  timeRange: [],
  actor: '',
  action: '',
  result: '',
  objectType: '',
  objectId: '',
})

function formatTime(value) {
  if (!value) {
    return '-'
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function display(value) {
  return value === null || value === undefined || value === '' ? '未记录' : String(value)
}

function compact(value) {
  return value === null || value === undefined || value === '' ? undefined : value
}

async function load(targetPage = page.value) {
  loading.value = true
  page.value = targetPage
  try {
    const params = {
      page: targetPage,
      pageSize: pageSize.value,
      sort: 'createdAt',
      direction: 'desc',
      actor: compact(filters.actor),
      action: compact(filters.action),
      result: compact(filters.result),
      objectType: compact(filters.objectType),
      objectId: compact(filters.objectId),
    }
    if (filters.timeRange?.length === 2) {
      params.from = filters.timeRange[0]
      params.to = filters.timeRange[1]
    }
    const result = await api.listAuditLogs(params)
    items.value = result.items || []
    total.value = result.total || 0
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function reset() {
  Object.assign(filters, {
    timeRange: [],
    actor: '',
    action: '',
    result: '',
    objectType: '',
    objectId: '',
  })
  load(1)
}

function openDetail(row) {
  detail.value = row
  detailVisible.value = true
}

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
</style>
