<template>
  <div>
    <div class="page-header">
      <h2>JDBC 驱动</h2>
      <el-button type="primary" @click="openUpload">上传驱动</el-button>
    </div>

    <el-card shadow="never" class="filter-card">
      <el-form :inline="true" :model="filters">
        <el-form-item label="Code">
          <el-input v-model="filters.code" clearable placeholder="包含匹配" style="width: 150px" />
        </el-form-item>
        <el-form-item label="名称">
          <el-input v-model="filters.name" clearable placeholder="包含匹配" style="width: 150px" />
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="filters.enabled" clearable placeholder="全部" style="width: 120px">
            <el-option label="启用" :value="true" />
            <el-option label="停用" :value="false" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="load(1)">查询</el-button>
          <el-button @click="resetFilter">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border>
        <el-table-column prop="code" label="Code" width="130" />
        <el-table-column prop="name" label="名称" min-width="150" />
        <el-table-column prop="driverClass" label="驱动类" min-width="220" show-overflow-tooltip />
        <el-table-column prop="versionLabel" label="版本" width="100" />
        <el-table-column label="内置" width="70">
          <template #default="{ row }">
            <el-tag :type="row.builtin ? 'info' : 'success'">{{ row.builtin ? '是' : '否' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="引用数据源" width="100">
          <template #default="{ row }">{{ row.dataSourceCount || 0 }}</template>
        </el-table-column>
        <el-table-column label="启用" width="90">
          <template #default="{ row }">
            <el-switch
              v-model="row.enabled"
              :loading="togglingId === row.id"
              @change="toggle(row)"
            />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
            <el-button v-if="!row.builtin" link type="danger" @click="remove(row)">删除</el-button>
            <span v-else class="muted">-</span>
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

    <el-dialog v-model="dialogVisible" title="上传 JDBC 驱动" width="600px" destroy-on-close>
      <el-form label-width="110px">
        <el-form-item label="JAR 文件" required>
          <input type="file" accept=".jar" @change="onFileChange" />
        </el-form-item>
        <el-form-item label="Code" required>
          <el-input v-model="form.code" placeholder="小写字母开头，2-32 位小写字母、数字、_、-" />
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="form.name" maxlength="128" />
        </el-form-item>
        <el-form-item label="驱动类" required>
          <el-input v-model="form.driverClass" placeholder="例如 com.mysql.cj.jdbc.Driver" />
        </el-form-item>
        <el-form-item label="版本说明">
          <el-input v-model="form.versionLabel" maxlength="64" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="uploading" @click="upload">上传</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="驱动详情" width="680px" destroy-on-close>
      <el-alert
        v-if="detail?.dataSourceCount > 0"
        type="warning"
        :closable="false"
        show-icon
        :title="`该驱动被 ${detail.dataSourceCount} 个数据源引用，删除前需要先解除引用。`"
        class="detail-note"
      />
      <el-descriptions :column="2" border>
        <el-descriptions-item label="Code">{{ detail?.code }}</el-descriptions-item>
        <el-descriptions-item label="名称">{{ detail?.name }}</el-descriptions-item>
        <el-descriptions-item label="驱动类" :span="2">{{ detail?.driverClass }}</el-descriptions-item>
        <el-descriptions-item label="版本">{{ detail?.versionLabel || '未记录' }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ detail?.enabled ? '启用' : '停用' }}</el-descriptions-item>
        <el-descriptions-item label="内置">{{ detail?.builtin ? '是' : '否' }}</el-descriptions-item>
        <el-descriptions-item label="生命周期">{{ detail?.lifecycleStatus }}</el-descriptions-item>
        <el-descriptions-item label="JAR 文件">{{ detail?.jarFileName || '未记录' }}</el-descriptions-item>
        <el-descriptions-item label="JAR 大小">{{ formatBytes(detail?.jarSizeBytes) }}</el-descriptions-item>
        <el-descriptions-item label="SHA-256" :span="2">{{ detail?.jarSha256 || '未记录' }}</el-descriptions-item>
        <el-descriptions-item label="引用数据源">{{ detail?.dataSourceCount ?? 0 }}</el-descriptions-item>
        <el-descriptions-item label="创建时间">{{ formatTime(detail?.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="更新时间">{{ formatTime(detail?.updatedAt) }}</el-descriptions-item>
      </el-descriptions>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const loading = ref(false)
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const filters = reactive({ code: '', name: '', enabled: '' })
const dialogVisible = ref(false)
const uploading = ref(false)
const file = ref(null)
const form = reactive({ code: '', name: '', driverClass: '', versionLabel: '' })
const detailVisible = ref(false)
const detail = ref(null)
const togglingId = ref(null)

function formatTime(value) {
  if (!value) {
    return '未记录'
  }
  return new Date(value).toLocaleString('zh-CN', { hour12: false })
}

function formatBytes(value) {
  const bytes = Number(value || 0)
  if (!value) {
    return '未记录'
  }
  if (bytes < 1024) {
    return `${bytes} B`
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KiB`
  }
  return `${(bytes / 1024 / 1024).toFixed(2)} MiB`
}

async function load(targetPage = page.value) {
  loading.value = true
  page.value = targetPage
  try {
    const result = await api.listDriversPage({
      page: targetPage,
      pageSize: pageSize.value,
      sort: 'id',
      direction: 'asc',
      code: filters.code || undefined,
      name: filters.name || undefined,
      enabled: filters.enabled === '' ? undefined : filters.enabled,
    })
    items.value = result.items || []
    total.value = result.total || 0
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function resetFilter() {
  Object.assign(filters, { code: '', name: '', enabled: '' })
  load(1)
}

function openUpload() {
  file.value = null
  Object.assign(form, { code: '', name: '', driverClass: '', versionLabel: '' })
  dialogVisible.value = true
}

function openDetail(row) {
  detail.value = row
  detailVisible.value = true
}

function onFileChange(event) {
  file.value = event.target.files?.[0] || null
}

async function upload() {
  if (!file.value) {
    ElMessage.warning('请选择 .jar 文件')
    return
  }
  if (!form.code.trim() || !form.name.trim() || !form.driverClass.trim()) {
    ElMessage.warning('请填写 Code、名称和驱动类')
    return
  }
  uploading.value = true
  try {
    const data = new FormData()
    data.append('file', file.value)
    data.append('code', form.code.trim())
    data.append('name', form.name.trim())
    data.append('driverClass', form.driverClass.trim())
    if (form.versionLabel.trim()) {
      data.append('versionLabel', form.versionLabel.trim())
    }
    await api.uploadDriver(data)
    ElMessage.success('上传成功（请确认驱动来源可信）')
    dialogVisible.value = false
    await load(1)
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    uploading.value = false
  }
}

async function toggle(row) {
  const desired = row.enabled
  if (!desired) {
    try {
      await ElMessageBox.confirm(
        `停用驱动「${row.name}」后，相关数据源不能新建连接；确认停用吗？`,
        '停用确认',
        { type: 'warning' }
      )
    } catch {
      row.enabled = true
      return
    }
  }
  togglingId.value = row.id
  try {
    const updated = await api.updateDriver(row.id, { enabled: desired })
    row.enabled = updated.enabled
    ElMessage.success(updated.enabled ? '已启用' : '已停用')
  } catch (error) {
    row.enabled = !desired
    ElMessage.error(errorMessage(error))
  } finally {
    togglingId.value = null
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(
      `确定删除驱动「${row.name}」吗？被数据源引用时无法删除。`,
      '删除确认',
      { type: 'warning' }
    )
    await api.deleteDriver(row.id)
    ElMessage.success('已删除')
    await load(page.value)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error))
    }
  }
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

.detail-note {
  margin-bottom: 12px;
}
</style>
