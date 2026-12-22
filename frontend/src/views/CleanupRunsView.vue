<template>
  <div>
    <div class="page-header">
      <h2>清理记录</h2>
      <div>
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" :loading="running" @click="run">立即清理</el-button>
      </div>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="清理按 log.call.retention-days / log.audit.retention-days 分批删除过期调用日志与审计日志；保留天数与批大小来自设置中心。"
      class="cleanup-note"
    />

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border>
        <el-table-column prop="id" label="ID" width="80" />
        <el-table-column prop="taskCode" label="任务" min-width="180" />
        <el-table-column label="开始" width="180">
          <template #default="{ row }">{{ formatTime(row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="结束" width="180">
          <template #default="{ row }">{{ formatTime(row.finishedAt) }}</template>
        </el-table-column>
        <el-table-column prop="deletedRows" label="删除行数" width="100" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="statusType(row.status)">{{ row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="safeErrorMessage" label="安全错误信息" min-width="240" show-overflow-tooltip />
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const loading = ref(false)
const running = ref(false)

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
  return 'warning'
}

async function load() {
  loading.value = true
  try {
    items.value = await api.listCleanupRuns(200)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

async function run() {
  try {
    await ElMessageBox.confirm(
      '将按当前保留天数立即清理过期调用日志和审计日志，是否继续？',
      '立即清理',
      { type: 'warning', confirmButtonText: '清理', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  running.value = true
  try {
    const runs = await api.runCleanup()
    const deleted = runs.reduce((total, run) => total + Number(run.deletedRows || 0), 0)
    ElMessage.success(`清理完成，共删除 ${deleted} 行`)
    await load()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    running.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.cleanup-note {
  margin-bottom: 12px;
}
</style>
