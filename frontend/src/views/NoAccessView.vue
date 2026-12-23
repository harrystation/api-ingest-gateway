<template>
  <div class="login-page">
    <el-card class="login-card" shadow="always">
      <div class="brand">API 数据网关</div>
      <div class="subtitle">无管理权限</div>
      <el-alert
        type="info"
        :closable="false"
        show-icon
        :title="`当前账号：${user?.username || '-'}（${user?.role || '-'}）`"
        description="该账号没有管理 API 的权限。你仍可以修改自己的密码或退出登录。"
      />
      <div class="actions">
        <el-button type="primary" @click="goChangePassword">修改密码</el-button>
        <el-button @click="logout">退出登录</el-button>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api, errorMessage, getCurrentUser } from '../api'

const router = useRouter()
const user = ref(getCurrentUser())

async function logout() {
  try {
    await api.logout()
  } catch {
    // Clear the local state even if the refresh cookie is already gone.
  }
  await router.replace('/login')
}

function goChangePassword() {
  router.push('/change-password')
}

onMounted(async () => {
  if (!user.value) {
    try {
      user.value = await api.me()
    } catch (error) {
      ElMessage.error(errorMessage(error))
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
  width: 460px;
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

.actions {
  margin-top: 20px;
  display: flex;
  justify-content: center;
  gap: 12px;
}
</style>
