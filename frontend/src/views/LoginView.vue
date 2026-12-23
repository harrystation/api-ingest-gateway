<template>
  <div class="login-page">
    <el-card class="login-card" shadow="always">
      <div class="brand">API 数据网关</div>
      <div class="subtitle">账号登录</div>
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="用户名">
          <el-input
            v-model="form.username"
            autocomplete="username"
            placeholder="请输入用户名"
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            autocomplete="current-password"
            placeholder="请输入密码"
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-button type="primary" class="submit" :loading="loading" @click="submit">登录</el-button>
      </el-form>
      <div v-if="registrationEnabled" class="register-link">
        还没有账号？
        <router-link to="/register">注册</router-link>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const router = useRouter()
const form = reactive({ username: '', password: '' })
const loading = ref(false)
const registrationEnabled = ref(false)

async function submit() {
  if (!form.username || !form.password) {
    ElMessage.warning('请输入用户名和密码')
    return
  }
  loading.value = true
  try {
    const data = await api.login(form.username, form.password)
    if (data.user?.mustChangePassword) {
      await router.push('/change-password')
    } else if (data.user?.role !== 'ADMIN') {
      await router.push('/no-access')
    } else {
      await router.push('/datasources')
    }
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  try {
    const config = await api.publicConfig()
    registrationEnabled.value = Boolean(config.registrationEnabled)
  } catch {
    registrationEnabled.value = false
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

.submit {
  width: 100%;
}

.register-link {
  margin-top: 18px;
  text-align: center;
  color: #909399;
  font-size: 14px;
}

.register-link a {
  color: #409eff;
  text-decoration: none;
}
</style>
