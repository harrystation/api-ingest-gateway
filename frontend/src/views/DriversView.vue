<template>
  <div>
    <div class="page-header">
      <h2>JDBC 驱动</h2>
      <el-button type="primary" @click="openUpload">上传驱动</el-button>
    </div>

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border>
        <el-table-column prop="code" label="Code" width="130" />
        <el-table-column prop="name" label="名称" min-width="140" />
        <el-table-column prop="driverClass" label="驱动类" min-width="230" />
        <el-table-column prop="versionLabel" label="版本" width="100" />
        <el-table-column label="内置" width="80">
          <template #default="{ row }">
            <el-tag :type="row.builtin ? 'info' : 'success'">{{ row.builtin ? '是' : '否' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="启用" width="90">
          <template #default="{ row }">
            <el-switch v-model="row.enabled" @change="toggle(row)" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right">
          <template #default="{ row }">
            <el-button v-if="!row.builtin" link type="danger" @click="remove(row)">删除</el-button>
            <span v-else class="muted">-</span>
          </template>
        </el-table-column>
      </el-table>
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
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const loading = ref(false)
const dialogVisible = ref(false)
const uploading = ref(false)
const file = ref(null)
const form = reactive({ code: '', name: '', driverClass: '', versionLabel: '' })

async function load() {
  loading.value = true
  try {
    items.value = await api.listDrivers()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

function openUpload() {
  file.value = null
  Object.assign(form, { code: '', name: '', driverClass: '', versionLabel: '' })
  dialogVisible.value = true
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
    ElMessage.success('上传成功')
    dialogVisible.value = false
    await load()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    uploading.value = false
  }
}

async function toggle(row) {
  const desired = row.enabled
  try {
    const updated = await api.updateDriver(row.id, { enabled: desired })
    row.enabled = updated.enabled
    ElMessage.success(updated.enabled ? '已启用' : '已停用')
  } catch (error) {
    row.enabled = !desired
    ElMessage.error(errorMessage(error))
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(`确定删除驱动「${row.name}」吗？`, '删除确认', { type: 'warning' })
    await api.deleteDriver(row.id)
    ElMessage.success('已删除')
    await load()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error))
    }
  }
}

onMounted(load)
</script>
