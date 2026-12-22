<template>
  <div>
    <div class="page-header">
      <h2>审计日志</h2>
    </div>

    <el-card shadow="never" class="filter-card">
      <el-form :inline="true" :model="filters">
        <el-form-item label="操作者">
          <el-input v-model="filters.actor" clearable placeholder="用户名" style="width: 160px" />
        </el-form-item>
        <el-form-item label="动作">
          <el-input v-model="filters.action" clearable placeholder="如 settings 或 POST" style="width: 220px" />
        </el-form-item>
        <el-form-item label="结果">
          <el-select v-model="filters.result" clearable placeholder="全部" style="width: 120px">
            <el-option label="成功" value="SUCCESS" />
            <el-option label="失败" value="FAILED" />
          </el-select>
        </el-form-item>
        <el-form-item label="对象">
          <el-input v-model="filters.objectType" clearable placeholder="如 datasources" style="width: 180px" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="load">查询</el-button>
          <el-button @click="reset">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border>
        <el-table-column prop="id" label="ID" width="80" />
        <el-table-column label="时间" width="180">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column prop="actorUsername" label="操作者" width="130" />
        <el-table-column prop="action" label="动作" min-width="240" show-overflow-tooltip />
        <el-table-column label="对象" width="180">
          <template #default="{ row }">
            {{ row.objectType || '-' }}<span v-if="row.objectId"> / {{ row.objectId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="结果" width="90">
          <template #default="{ row }">
            <el-tag :type="row.result === 'SUCCESS' ? 'success' : 'danger'">{{ row.result }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="sourceIp" label="来源 IP" width="140" />
        <el-table-column prop="traceId" label="Trace ID" min-width="220" show-overflow-tooltip />
        <el-table-column prop="summary" label="摘要" min-width="280" show-overflow-tooltip />
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const loading = ref(false)
const filters = reactive({ actor: '', action: '', result: '', objectType: '' })

function formatTime(value) {
  if (!value) {
    return '-'
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

async function load() {
  loading.value = true
  try {
    items.value = await api.listAuditLogs({
      limit: 200,
      actor: filters.actor || undefined,
      action: filters.action || undefined,
      result: filters.result || undefined,
      objectType: filters.objectType || undefined,
    })
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function reset() {
  Object.assign(filters, { actor: '', action: '', result: '', objectType: '' })
  load()
}

onMounted(load)
</script>

<style scoped>
.filter-card {
  margin-bottom: 16px;
}
</style>
