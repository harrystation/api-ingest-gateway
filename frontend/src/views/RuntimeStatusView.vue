<template>
  <div>
    <div class="page-header">
      <h2>运行状态</h2>
      <el-button @click="load">刷新</el-button>
    </div>

    <el-alert
      v-if="snapshot?.draining"
      type="warning"
      :closable="false"
      show-icon
      title="服务正在停机排空，新的数据请求会被拒绝。"
      class="status-note"
    />

    <el-row :gutter="12" v-loading="loading">
      <el-col :span="6">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">全局执行</div>
          <div class="metric-value">{{ metrics.globalActive ?? 0 }} / {{ metrics.globalMaxConcurrency ?? 0 }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">接收并发</div>
          <div class="metric-value">{{ metrics.intakeActive ?? 0 }} / {{ metrics.intakeMaxConcurrent ?? 0 }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">排队任务</div>
          <div class="metric-value">{{ metrics.queueSize ?? 0 }} / {{ metrics.queueCapacity ?? 0 }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">排队内存</div>
          <div class="metric-value">{{ formatBytes(metrics.retainedBodyBytes) }} / {{ formatBytes(metrics.queueMemoryLimitBytes) }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">接收内存</div>
          <div class="metric-value">{{ formatBytes(metrics.intakeBytes) }} / {{ formatBytes(metrics.intakeMemoryLimitBytes) }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">已完成执行</div>
          <div class="metric-value">{{ metrics.executedCount ?? 0 }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">排队超时 / 执行超时</div>
          <div class="metric-value">{{ metrics.queueTimeoutCount ?? 0 }} / {{ metrics.executionTimeoutCount ?? 0 }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">排队/接收拒绝</div>
          <div class="metric-value">{{ rejections }}</div>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" class="status-card">
      <template #header>数据面配置</template>
      <el-table :data="configRows" stripe border>
        <el-table-column prop="key" label="配置项" min-width="260" />
        <el-table-column prop="value" label="当前值" width="140" />
        <el-table-column label="生效语义" width="130">
          <template #default="{ row }">
            <el-tag :type="row.restartRequired ? 'warning' : 'success'">
              {{ row.restartRequired ? '重启生效' : '动态/新事件' }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-card shadow="never" class="status-card">
      <template #header>目标连接池</template>
      <el-table :data="poolRows" stripe border empty-text="当前没有已打开的目标连接池">
        <el-table-column prop="dataSourceId" label="数据源 ID" width="110" />
        <el-table-column prop="activeConnections" label="活跃" width="80" />
        <el-table-column prop="idleConnections" label="空闲" width="80" />
        <el-table-column prop="totalConnections" label="总数" width="80" />
        <el-table-column prop="threadsAwaitingConnection" label="等待" width="80" />
        <el-table-column prop="acquireTimeouts" label="获取超时" width="100" />
        <el-table-column prop="leases" label="租约" width="80" />
        <el-table-column prop="poolMax" label="池上限" width="80" />
      </el-table>
    </el-card>

    <el-card v-if="sourceRows.length" shadow="never" class="status-card">
      <template #header>数据源活跃执行</template>
      <el-table :data="sourceRows" stripe border>
        <el-table-column prop="dataSourceId" label="数据源 ID" width="140" />
        <el-table-column prop="active" label="活跃执行" width="120" />
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const snapshot = ref(null)
const loading = ref(false)

const metrics = computed(() => snapshot.value?.metrics || {})
const rejections = computed(() => {
  const m = metrics.value
  return (m.intakeBusyRejections ?? 0)
    + (m.intakeMemoryRejections ?? 0)
    + (m.payloadTooLargeRejections ?? 0)
    + (m.queueFullRejections ?? 0)
    + (m.queueMemoryRejections ?? 0)
})
const configRows = computed(() => {
  const configuration = snapshot.value?.configuration || {}
  const restart = snapshot.value?.restartRequired || {}
  return Object.entries(configuration).map(([key, value]) => ({
    key,
    value: value === null || value === undefined ? '-' : String(value),
    restartRequired: Boolean(restart[key]),
  }))
})
const poolRows = computed(() => {
  const pools = snapshot.value?.connectionPools || {}
  return Object.entries(pools).map(([dataSourceId, pool]) => ({ dataSourceId, ...pool }))
})
const sourceRows = computed(() => {
  const active = metrics.value.sourceActive || {}
  return Object.entries(active).map(([dataSourceId, count]) => ({ dataSourceId, active: count }))
})

function formatBytes(value) {
  const bytes = Number(value || 0)
  if (bytes < 1024) {
    return `${bytes} B`
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KiB`
  }
  return `${(bytes / 1024 / 1024).toFixed(1)} MiB`
}

async function load() {
  loading.value = true
  try {
    snapshot.value = await api.getDataRuntime()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.status-note {
  margin-bottom: 12px;
}

.metric-card {
  margin-bottom: 12px;
}

.metric-label {
  color: #909399;
  font-size: 13px;
}

.metric-value {
  font-size: 22px;
  font-weight: 600;
  margin-top: 8px;
}

.status-card {
  margin-bottom: 16px;
}
</style>
