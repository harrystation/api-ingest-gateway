<template>
  <div class="login-page">
    <el-card class="login-card" shadow="always">
      <div class="brand">API 数据网关</div>
      <div class="subtitle">注册账号</div>
      <el-alert
        v-if="!loadingConfig && !registrationEnabled"
        type="warning"
        :closable="false"
        show-icon
        title="注册未开放"
        description="当前未开放自助注册，请联系管理员创建账号。"
      />
      <el-form v-else-if="registrationEnabled" label-position="top" @submit.prevent>
        <el-form-item label="用户名">
          <el-input v-model="form.username" autocomplete="username" placeholder="3-64 位字母、数字、点、下划线或短横线" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="至少8个字符，UTF-8不超过72字节"
          />
        </el-form-item>
        <el-form-item label="确认密码">
          <el-input
            v-model="form.confirm"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="再次输入密码"
          />
        </el-form-item>
        <el-button type="primary" class="submit" :loading="saving" :disabled="!registrationEnabled" @click="submit">
          注册
        </el-button>
      </el-form>
      <div class="back-link">
        <router-link to="/login">返回登录</router-link>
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
const form = reactive({ username: '', password: '', confirm: '' })
const saving = ref(false)
const loadingConfig = ref(true)
const registrationEnabled = ref(false)

async function submit() {
  if (!registrationEnabled.value) {
    ElMessage.warning('注册未开放')
    return
  }
  if (!form.username.trim()) {
    ElMessage.warning('请输入用户名')
    return
  }
  if (!form.password || form.password.length < 8 || new TextEncoder().encode(form.password).length > 72) {
    ElMessage.warning('密码至少8个字符，UTF-8不超过72字节')
    return
  }
  if (form.password !== form.confirm) {
    ElMessage.warning('两次输入的密码不一致')
    return
  }
  saving.value = true
  try {
    await api.register(form.username.trim(), form.password)
    ElMessage.success('注册成功，请登录')
    await router.replace('/login')
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  try {
    const config = await api.publicConfig()
    registrationEnabled.value = Boolean(config.registrationEnabled)
  } catch (error) {
    registrationEnabled.value = false
    ElMessage.error(errorMessage(error))
  } finally {
    loadingConfig.value = false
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

.back-link {
  margin-top: 18px;
  text-align: center;
  font-size: 14px;
}

.back-link a {
  color: #409eff;
  text-decoration: none;
}
</style>
