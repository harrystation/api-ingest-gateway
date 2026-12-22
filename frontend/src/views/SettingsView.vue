<template>
  <div>
    <div class="page-header">
      <h2>设置中心</h2>
      <div>
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" :disabled="changedChanges.length === 0" :loading="saving" @click="save">
          保存修改（{{ changedChanges.length }}）
        </el-button>
      </div>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="敏感配置只来自环境变量，不在此展示或编辑；标记为“重启生效”的配置保存后需重启进程。"
      class="settings-note"
    />

    <el-card v-loading="loading" shadow="never">
      <el-tabs v-model="activeGroup">
        <el-tab-pane v-for="group in groups" :key="group" :label="group" :name="group">
          <el-table :data="rowsByGroup[group]" stripe border>
            <el-table-column label="设置项" min-width="260">
              <template #default="{ row }">
                <div class="setting-title">{{ row.description || row.key }}</div>
                <div class="setting-key">{{ row.key }}</div>
              </template>
            </el-table-column>
            <el-table-column label="持久化值" min-width="210">
              <template #default="{ row }">
                <el-switch
                  v-if="row.valueType === 'BOOL'"
                  :model-value="values[row.key] === 'true'"
                  @update:model-value="setBool(row, $event)"
                />
                <el-input v-else v-model="values[row.key]" />
              </template>
            </el-table-column>
            <el-table-column prop="effectiveValue" label="当前生效" width="110" />
            <el-table-column prop="defaultValue" label="默认值" width="110" />
            <el-table-column label="生效语义" width="150">
              <template #default="{ row }">
                <el-tag :type="row.restartRequired ? 'warning' : 'success'">
                  {{ row.restartRequired ? '重启生效' : '动态/新请求' }}
                </el-tag>
                <el-tag v-if="row.pendingRestart" type="danger" class="pending-tag">待重启</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="version" label="版本" width="70" />
            <el-table-column label="最近修改" width="190">
              <template #default="{ row }">
                <div>{{ row.updatedBy || '-' }}</div>
                <div class="muted">{{ formatTime(row.updatedAt) }}</div>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const values = ref({})
const originals = ref({})
const settingsVersion = ref(0)
const activeGroup = ref('')
const loading = ref(false)
const saving = ref(false)

const groups = computed(() => {
  const result = []
  for (const row of items.value) {
    if (!result.includes(row.groupName)) {
      result.push(row.groupName)
    }
  }
  return result
})

const rowsByGroup = computed(() => Object.fromEntries(
  groups.value.map((group) => [group, items.value.filter((row) => row.groupName === group)])
))

const changedChanges = computed(() => items.value
  .filter((row) => values.value[row.key] !== originals.value[row.key])
  .map((row) => ({ key: row.key, value: values.value[row.key], version: row.version })))

function formatTime(value) {
  if (!value) {
    return '-'
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function setBool(row, value) {
  values.value[row.key] = value ? 'true' : 'false'
}

async function load() {
  loading.value = true
  try {
    const snapshot = await api.listSettings()
    settingsVersion.value = snapshot.version
    items.value = snapshot.items || []
    const next = {}
    for (const row of items.value) {
      next[row.key] = row.value
    }
    values.value = next
    originals.value = { ...next }
    if (!groups.value.includes(activeGroup.value)) {
      activeGroup.value = groups.value[0] || ''
    }
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

async function save() {
  if (changedChanges.value.length === 0) {
    return
  }
  saving.value = true
  try {
    const changeCount = changedChanges.value.length
    await api.updateSettings(settingsVersion.value, changedChanges.value)
    ElMessage.success(`已保存 ${changeCount} 项配置`)
    await load()
  } catch (error) {
    ElMessage.error(errorMessage(error))
    if (error?.response?.status === 409) {
      await load()
    }
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.settings-note {
  margin-bottom: 12px;
}

.setting-title {
  font-weight: 600;
}

.setting-key {
  color: #909399;
  font-size: 12px;
  margin-top: 2px;
}

.pending-tag {
  margin-left: 6px;
}
</style>
