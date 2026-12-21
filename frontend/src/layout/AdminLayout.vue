<template>
  <el-container class="layout">
    <el-aside width="220px" class="aside">
      <div class="logo">AI 写入网关</div>
      <el-menu
        :default-active="route.path"
        router
        class="menu"
        background-color="#1f2d3d"
        text-color="#c0c4cc"
        active-text-color="#409eff"
      >
        <el-menu-item index="/datasources">数据源</el-menu-item>
        <el-menu-item index="/api-keys">API Key</el-menu-item>
        <el-menu-item index="/logs">调用日志</el-menu-item>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <span class="title">数据写入管理</span>
        <div class="user-box">
          <span class="username">{{ username }}</span>
          <el-button link type="primary" @click="logout">退出登录</el-button>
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
import { api } from '../api'

const route = useRoute()
const router = useRouter()
const username = ref('')

onMounted(async () => {
  try {
    const data = await api.me()
    username.value = data.username
  } catch {
    // The route guard handles expired sessions.
  }
})

async function logout() {
  try {
    await api.logout()
  } catch {
    // Ignore logout errors; the session may already be gone.
  }
  await router.push('/login')
}
</script>

<style scoped>
.layout {
  height: 100vh;
}

.aside {
  background: #1f2d3d;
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
  gap: 12px;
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
