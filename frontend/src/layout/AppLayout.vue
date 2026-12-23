<template>
  <el-container class="layout">
    <el-aside width="220px" class="aside">
      <div class="logo">API 数据网关</div>
      <el-menu
        :default-active="route.path"
        :default-openeds="['user-access']"
        router
        class="menu"
        background-color="#1f2d3d"
        text-color="#c0c4cc"
        active-text-color="#409eff"
      >
        <template v-if="role !== 'USER'">
          <el-menu-item index="/datasources">数据源</el-menu-item>
          <el-menu-item index="/drivers">驱动管理</el-menu-item>
          <el-menu-item index="/tokens">访问 Token</el-menu-item>
          <el-menu-item index="/input-plugins">输入能力</el-menu-item>
          <el-menu-item index="/api-keys">旧 API Key</el-menu-item>
          <el-menu-item index="/logs">调用日志</el-menu-item>
          <el-sub-menu index="user-access">
            <template #title>用户与授权</template>
            <el-menu-item index="/users">用户管理</el-menu-item>
            <el-menu-item index="/grants">用户授权</el-menu-item>
          </el-sub-menu>
          <el-menu-item index="/settings">设置中心</el-menu-item>
          <el-menu-item index="/runtime">运行状态</el-menu-item>
          <el-menu-item index="/audit-logs">审计日志</el-menu-item>
          <el-menu-item index="/cleanup-runs">清理记录</el-menu-item>
        </template>
        <template v-else>
          <el-menu-item index="/me/data-sources">我的数据源</el-menu-item>
          <el-menu-item index="/me/tokens">我的 Token</el-menu-item>
        </template>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <span class="title">{{ role === 'USER' ? '我的数据访问' : '数据写入管理' }}</span>
        <div class="user-box">
          <span class="username">{{ username }}</span>
          <el-tag size="small" type="info">{{ role }}</el-tag>
          <el-button link type="primary" @click="changePassword">修改密码</el-button>
          <el-button link type="primary" :loading="loggingOut" @click="logout">退出登录</el-button>
        </div>
      </el-header>
      <el-main class="main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, getCurrentUser } from '../api'

const route = useRoute()
const router = useRouter()
const current = getCurrentUser()
const username = ref(current?.username || '')
const role = ref(current?.role || '')
const loggingOut = ref(false)

onMounted(async () => {
  if (username.value) {
    return
  }
  try {
    const data = await api.me()
    username.value = data.username
    role.value = data.role
  } catch {
    // The route guard handles expired sessions.
  }
})

function changePassword() {
  router.push('/change-password')
}

async function logout() {
  if (loggingOut.value) {
    return
  }
  loggingOut.value = true
  try {
    await api.logout()
  } catch {
    // Ignore logout errors; api.logout clears the local session in finally.
  } finally {
    loggingOut.value = false
  }
  await router.replace('/login')
}
</script>

<style scoped>
.layout {
  height: 100vh;
}

.aside {
  background: #1f2d3d;
  overflow-y: auto;
}

.logo {
  height: 60px;
  line-height: 60px;
  padding: 0 20px;
  color: #fff;
  font-size: 18px;
  font-weight: 600;
  box-sizing: border-box;
}

.menu {
  border-right: none;
}

.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: #fff;
  border-bottom: 1px solid #ebeef5;
}

.title {
  font-size: 16px;
  font-weight: 600;
}

.user-box {
  display: flex;
  align-items: center;
  gap: 10px;
}

.username {
  color: #606266;
  font-size: 14px;
}

.main {
  padding: 20px;
  background: #f5f7fa;
  overflow: auto;
}
</style>
