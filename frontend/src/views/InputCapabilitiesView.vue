<template>
  <div>
    <div class="page-header">
      <h2>输入能力</h2>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="展示当前进程真实已安装的输入插件；首版仅提供 JSON。Token 只能绑定这里声明的插件，客户端不能在请求中切换插件。"
      class="note"
    />

    <el-card shadow="never">
      <el-table :data="items" v-loading="loading" stripe border empty-text="当前没有已安装输入插件">
        <el-table-column prop="code" label="Code" width="120" />
        <el-table-column prop="name" label="名称" min-width="160" />
        <el-table-column prop="version" label="版本" width="100" />
        <el-table-column label="Content-Type" min-width="180">
          <template #default="{ row }">
            <el-tag v-for="type in row.contentTypes" :key="type" size="small" class="tag">{{ type }}</el-tag>
            <span v-if="!row.contentTypes?.length" class="muted">未声明</span>
          </template>
        </el-table-column>
        <el-table-column label="支持操作" min-width="240">
          <template #default="{ row }">
            <el-tag v-for="op in row.operations" :key="op" size="small" class="tag">{{ op }}</el-tag>
            <span v-if="!row.operations?.length" class="muted">未声明</span>
          </template>
        </el-table-column>
        <el-table-column prop="source" label="来源" min-width="160" />
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api, errorMessage } from '../api'

const items = ref([])
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    items.value = await api.listInputPlugins()
  } catch (error) {
    ElMessage.error(errorMessage(error))
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.note {
  margin-bottom: 12px;
}

.tag {
  margin: 2px 4px 2px 0;
}
</style>
