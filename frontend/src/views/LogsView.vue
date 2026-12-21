<template>
  <div>
    <div class="page-header">
      <h2>调用日志</h2>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border>
        <el-table-column label="时间" width="180">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column prop="requestId" label="requestId" min-width="180" />
        <el-table-column prop="tableName" label="目标表" min-width="160" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.status === 'SUCCESS' ? 'success' : 'danger'">{{ row.status }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="rowCount" label="行数" width="70" />
        <el-table-column prop="affectedRows" label="影响行数" width="90" />
        <el-table-column prop="durationMs" label="耗时(ms)" width="90" />
        <el-table-column prop="errorMessage" label="错误信息" min-width="240" show-overflow-tooltip />
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const loading = ref(false)

function formatTime(value) {
  if (!value) {
    return ''
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

async function load() {
  loading.value = true
  try {
    items.value = await api.listLogs(200)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>
