<template>
  <div class="login-page">
    <el-card class="login-card" shadow="always">
      <div class="brand">API 数据网关</div>
      <div class="subtitle">修改密码</div>
      <el-alert
        v-if="user?.mustChangePassword"
        type="warning"
        :closable="false"
        show-icon
        title="首次登录需要修改密码"
        class="notice"
      />
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="当前密码">
          <el-input v-model="form.oldPassword" type="password" show-password autocomplete="current-password" />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input
            v-model="form.newPassword"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="至少8个字符，UTF-8不超过72字节"
          />
        </el-form-item>
        <el-form-item label="确认新密码">
          <el-input v-model="form.confirm" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-button type="primary" class="submit" :loading="saving" @click="submit">修改密码</el-button>
      </el-form>
      <div class="back-link">
        <el-button link type="primary" @click="logout">退出登录</el-button>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api, errorMessage, getCurrentUser } from '../api'

const router = useRouter()
const form = reactive({ oldPassword: '', newPassword: '', confirm: '' })
const saving = ref(false)
const user = ref(getCurrentUser())

async function submit() {
  if (!form.oldPassword || !form.newPassword) {
    ElMessage.warning('请输入当前密码和新密码')
    return
  }
  if (form.newPassword.length < 8 || new TextEncoder().encode(form.newPassword).length > 72) {
    ElMessage.warning('新密码至少8个字符，UTF-8不超过72字节')
    return
  }
  if (form.newPassword !== form.confirm) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  saving.value = true
  try {
    await api.changePassword(form.oldPassword, form.newPassword)
    ElMessage.success('密码已修改，请重新登录')
    await router.replace('/login')
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function logout() {
  try {
    await api.logout()
  } catch {
    // The local session is cleared even if the server session is already gone.
  }
  await router.replace('/login')
}

onMounted(async () => {
  if (!user.value) {
    try {
      user.value = await api.me()
    } catch {
      // The route guard handles expired sessions.
    }
  }
})
</script>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, #e8f0ff 0%, #f5f7fa 100%);
}

.login-card {
  width: 380px;
  border-radius: 10px;
}

.brand {
  font-size: 24px;
  font-weight: 600;
  text-align: center;
  margin-bottom: 6px;
}

.subtitle {
  text-align: center;
  color: #909399;
  margin-bottom: 20px;
}

.notice {
  margin-bottom: 16px;
}

.submit {
  width: 100%;
}

.back-link {
  margin-top: 14px;
  text-align: center;
}
</style>
