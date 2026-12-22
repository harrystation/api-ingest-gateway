<template>
  <div>
    <div class="page-header">
      <h2>清理记录</h2>
      <div>
        <el-button :loading="loading" @click="load(page)">刷新</el-button>
        <el-button type="primary" :loading="running" @click="run">立即清理</el-button>
      </div>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="每日 UTC 02:30 执行（首版固定调度，重启生效）；调用日志保留 30 天，审计日志保留 90 天，每批 1000 条；达到批次/时间预算的任务标记为 PARTIAL，下次继续。清理记录保留 365 天。"
      class="cleanup-note"
    />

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
        <el-form-item label="任务">
          <el-select v-model="filters.taskCode" clearable placeholder="全部" style="width: 170px">
            <el-option label="data_call_log" value="data_call_log" />
            <el-option label="ingest_log" value="ingest_log" />
            <el-option label="admin_audit_log" value="admin_audit_log" />
            <el-option label="cleanup_run" value="cleanup_run" />
          </el-select>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="filters.status" clearable placeholder="全部" style="width: 130px">
            <el-option label="SUCCESS" value="SUCCESS" />
            <el-option label="PARTIAL" value="PARTIAL" />
            <el-option label="FAILED" value="FAILED" />
            <el-option label="RUNNING" value="RUNNING" />
          </el-select>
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
        <el-table-column prop="taskCode" label="任务" min-width="170" />
        <el-table-column label="开始" width="175">
          <template #default="{ row }">{{ formatTime(row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="结束" width="175">
          <template #default="{ row }">{{ formatTime(row.finishedAt) }}</template>
        </el-table-column>
        <el-table-column prop="deletedRows" label="删除行数" width="100" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)">{{ row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="safeErrorMessage" label="安全错误/预算信息" min-width="240" show-overflow-tooltip />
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
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const loading = ref(false)
const running = ref(false)
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const filters = reactive({ timeRange: [], taskCode: '', status: '' })

function formatTime(value) {
  if (!value) {
    return '-'
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function statusType(status) {
  if (status === 'SUCCESS') {
    return 'success'
  }
  if (status === 'FAILED') {
    return 'danger'
  }
  if (status === 'PARTIAL') {
    return 'warning'
  }
  return 'info'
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
      sort: 'id',
      direction: 'desc',
      taskCode: compact(filters.taskCode),
      status: compact(filters.status),
    }
    if (filters.timeRange?.length === 2) {
      params.from = filters.timeRange[0]
      params.to = filters.timeRange[1]
    }
    const result = await api.listCleanupRuns(params)
    items.value = result.items || []
    total.value = result.total || 0
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

async function run() {
  try {
    await ElMessageBox.confirm(
      '将按当前保留天数立即清理过期调用日志、审计日志及旧清理记录，是否继续？',
      '立即清理',
      { type: 'warning', confirmButtonText: '清理', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  running.value = true
  try {
    const runs = await api.runCleanup()
    const deleted = runs.reduce((sum, item) => sum + Number(item.deletedRows || 0), 0)
    const partial = runs.filter((item) => item.status !== 'SUCCESS').length
    ElMessage.success(`清理完成，共删除 ${deleted} 行${partial ? `，${partial} 个任务未全部完成` : ''}`)
    await load(1)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    running.value = false
  }
}

function reset() {
  Object.assign(filters, { timeRange: [], taskCode: '', status: '' })
  load(1)
}

onMounted(() => load(1))
</script>

<style scoped>
.cleanup-note {
  margin-bottom: 12px;
}

.filter-card {
  margin-bottom: 16px;
}

.pager {
  margin-top: 12px;
  justify-content: flex-end;
}
</style>
