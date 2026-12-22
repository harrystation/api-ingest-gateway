<template>
  <div>
    <div class="page-header">
      <h2>运行状态</h2>
      <el-button :loading="loading" @click="load(true)">刷新</el-button>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="以下指标为当前网关实例的进程内快照，不是集群总量；页面每 5 秒刷新，离开页面后停止。"
      class="status-note"
    />
    <el-alert
      v-if="snapshot?.draining"
      type="warning"
      :closable="false"
      show-icon
      title="服务正在停机排空，新的数据请求会被拒绝。"
      class="status-note"
    />
    <el-alert
      v-if="error"
      type="error"
      :closable="false"
      show-icon
      :title="`刷新失败：${error}。下方为最后一次成功数据，更新时间 ${formatTime(lastUpdated)}。`"
      class="status-note"
    />

    <el-row :gutter="12">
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
          <div class="metric-label">排队字节</div>
          <div class="metric-value">{{ formatBytes(metrics.queueBytes) }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">Retained 原始请求体预算</div>
          <div class="metric-value">{{ formatBytes(metrics.retainedBodyBytes) }} / {{ formatBytes(metrics.queueMemoryLimitBytes) }}</div>
        </el-card>
      </el-col>
      <el-col :span="6">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">接收字节</div>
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
    </el-row>

    <el-card shadow="never" class="status-card">
      <template #header>拒绝、超时与取消（按原因）</template>
      <el-descriptions :column="4" border>
        <el-descriptions-item label="接收并发拒绝">{{ metrics.intakeBusyRejections ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="接收内存拒绝">{{ metrics.intakeMemoryRejections ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="请求体过大">{{ metrics.payloadTooLargeRejections ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="队列满拒绝">{{ metrics.queueFullRejections ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="排队内存拒绝">{{ metrics.queueMemoryRejections ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="排队超时">{{ metrics.queueTimeoutCount ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="执行超时">{{ metrics.executionTimeoutCount ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="取消次数">{{ metrics.cancellationCount ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="数据源停用队列取消">{{ metrics.sourceQueueCancelCount ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="停机队列取消">{{ metrics.shutdownQueueCancelCount ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="停机剩余队列">{{ metrics.shutdownRemainingQueue ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="停机剩余在途">{{ metrics.shutdownRemainingActive ?? 0 }}</el-descriptions-item>
      </el-descriptions>
    </el-card>

    <el-card shadow="never" class="status-card">
      <template #header>数据源执行</template>
      <el-table :data="sourceRows" stripe border empty-text="当前没有数据源执行状态">
        <el-table-column prop="dataSourceId" label="数据源 ID" width="140" />
        <el-table-column prop="active" label="当前执行数" width="130" />
        <el-table-column prop="limit" label="单源执行上限" width="130" />
      </el-table>
    </el-card>

    <el-card shadow="never" class="status-card">
      <template #header>数据面配置</template>
      <el-table :data="configRows" stripe border>
        <el-table-column prop="key" label="配置项" min-width="260" />
        <el-table-column prop="value" label="持久化值" width="140" />
        <el-table-column label="生效语义" width="120">
          <template #default="{ row }">
            <el-tag :type="row.restartRequired ? 'warning' : 'success'">
              {{ row.restartRequired ? '重启生效' : '动态/新事件' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="待重启" width="90">
          <template #default="{ row }">
            <el-tag v-if="row.pendingRestart" type="danger">是</el-tag>
            <span v-else class="muted">否</span>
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
    <div class="muted last-updated">最后更新时间：{{ formatTime(lastUpdated) }}</div>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const snapshot = ref(null)
const loading = ref(false)
const error = ref('')
const lastUpdated = ref(null)
let inFlight = false
let timer = null

const metrics = computed(() => snapshot.value?.metrics || {})
const configRows = computed(() => {
  const configuration = snapshot.value?.configuration || {}
  const restart = snapshot.value?.restartRequired || {}
  const pending = snapshot.value?.pendingRestart || {}
  return Object.entries(configuration).map(([key, value]) => ({
    key,
    value: value === null || value === undefined ? '-' : String(value),
    restartRequired: Boolean(restart[key]),
    pendingRestart: Boolean(pending[key]),
  }))
})
const poolRows = computed(() => {
  const pools = snapshot.value?.connectionPools || {}
  return Object.entries(pools).map(([dataSourceId, pool]) => ({ dataSourceId, ...pool }))
})
const sourceRows = computed(() => {
  const active = metrics.value.sourceActive || {}
  const limits = metrics.value.sourceLimits || {}
  const ids = new Set([...Object.keys(active), ...Object.keys(limits)])
  return [...ids].map((dataSourceId) => ({
    dataSourceId,
    active: active[dataSourceId] ?? 0,
    limit: limits[dataSourceId] ?? '-',
  }))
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

function formatTime(value) {
  if (!value) {
    return '尚未成功刷新'
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

async function load(manual = false) {
  if (inFlight) {
    return
  }
  inFlight = true
  if (manual) {
    loading.value = true
  }
  try {
    snapshot.value = await api.getDataRuntime()
    lastUpdated.value = new Date()
    error.value = ''
  } catch (requestError) {
    error.value = errorMessage(requestError)
    if (manual) {
      ElMessage.error(error.value)
    }
  } finally {
    inFlight = false
    if (manual) {
      loading.value = false
    }
  }
}

onMounted(() => {
  load(true)
  timer = window.setInterval(() => {
    load(false)
  }, 5000)
})

onBeforeUnmount(() => {
  if (timer) {
    window.clearInterval(timer)
    timer = null
  }
})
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
  font-size: 20px;
  font-weight: 600;
  margin-top: 8px;
}

.status-card {
  margin-bottom: 16px;
}

.last-updated {
  margin-top: 4px;
  text-align: right;
}
</style>
