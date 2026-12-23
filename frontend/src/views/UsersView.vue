<template>
  <div>
    <div class="page-header">
      <h2>用户管理</h2>
      <el-button type="primary" @click="openCreate">新增用户</el-button>
    </div>

    <el-card shadow="never" class="filter-card">
      <el-form :inline="true" :model="filters">
        <el-form-item label="用户名">
          <el-input v-model="filters.username" clearable placeholder="包含匹配" style="width: 160px" />
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="filters.role" clearable placeholder="全部" style="width: 120px">
            <el-option label="USER" value="USER" />
            <el-option label="ADMIN" value="ADMIN" />
          </el-select>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="filters.enabled" clearable placeholder="全部" style="width: 120px">
            <el-option label="启用" :value="true" />
            <el-option label="停用" :value="false" />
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
        <el-table-column prop="username" label="用户名" min-width="160" />
        <el-table-column label="角色" width="110">
          <template #default="{ row }">
            <el-tag :type="row.role === 'ADMIN' ? 'danger' : 'info'">{{ row.role }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="首次改密" width="100">
          <template #default="{ row }">
            {{ row.mustChangePassword ? '需要' : '已完成' }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="220" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button link type="warning" @click="openReset(row)">重置密码</el-button>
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

    <el-dialog v-model="createVisible" title="新增用户" width="440px" destroy-on-close>
      <el-form :model="createForm" label-width="90px">
        <el-form-item label="用户名" required>
          <el-input v-model="createForm.username" maxlength="64" />
        </el-form-item>
        <el-form-item label="初始密码" required>
          <el-input v-model="createForm.password" type="password" show-password maxlength="72" placeholder="至少8个字符，UTF-8不超过72字节" />
          <div class="field-hint">至少 8 位；用户首次登录后需要修改。</div>
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="createForm.role" style="width: 100%">
            <el-option label="USER" value="USER" />
            <el-option label="ADMIN" value="ADMIN" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="createForm.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="create">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editVisible" title="编辑用户" width="420px" destroy-on-close>
      <el-form :model="editForm" label-width="90px">
        <el-form-item label="用户名">
          <el-input :model-value="editForm.username" disabled />
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="editForm.role" style="width: 100%">
            <el-option label="USER" value="USER" />
            <el-option label="ADMIN" value="ADMIN" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="editForm.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="update">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="resetVisible" title="重置密码" width="420px" destroy-on-close>
      <el-form :model="resetForm" label-width="90px">
        <el-form-item label="用户名">
          <el-input :model-value="resetForm.username" disabled />
        </el-form-item>
        <el-form-item label="新密码" required>
          <el-input v-model="resetForm.newPassword" type="password" show-password maxlength="72" placeholder="至少8个字符，UTF-8不超过72字节" />
          <div class="field-hint">至少 8 位；重置后旧会话失效。</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="resetVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="resetPassword">重置</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const loading = ref(false)
const saving = ref(false)
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const filters = reactive({ username: '', role: '', enabled: '' })
const createVisible = ref(false)
const editVisible = ref(false)
const resetVisible = ref(false)
const createForm = reactive({ username: '', password: '', role: 'USER', enabled: true })
const editForm = reactive({ id: '', username: '', role: 'USER', enabled: true })
const resetForm = reactive({ id: '', username: '', newPassword: '' })

async function load(targetPage = page.value) {
  loading.value = true
  page.value = targetPage
  try {
    const result = await api.listUsersPage({
      page: targetPage,
      pageSize: pageSize.value,
      sort: 'id',
      direction: 'asc',
      username: filters.username || undefined,
      role: filters.role || undefined,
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

function reset() {
  Object.assign(filters, { username: '', role: '', enabled: '' })
  load(1)
}

function openCreate() {
  Object.assign(createForm, { username: '', password: '', role: 'USER', enabled: true })
  createVisible.value = true
}

function openEdit(row) {
  Object.assign(editForm, { id: row.id, username: row.username, role: row.role, enabled: row.enabled })
  editVisible.value = true
}

function openReset(row) {
  Object.assign(resetForm, { id: row.id, username: row.username, newPassword: '' })
  resetVisible.value = true
}

async function create() {
  saving.value = true
  try {
    await api.createUser({ ...createForm })
    ElMessage.success('用户已创建')
    createVisible.value = false
    await load()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function update() {
  saving.value = true
  try {
    await api.updateUser(editForm.id, { role: editForm.role, enabled: editForm.enabled })
    ElMessage.success('用户已更新')
    editVisible.value = false
    await load()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function resetPassword() {
  saving.value = true
  try {
    await api.resetUserPassword(resetForm.id, resetForm.newPassword)
    ElMessage.success('密码已重置')
    resetVisible.value = false
    await load()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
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
</style>
