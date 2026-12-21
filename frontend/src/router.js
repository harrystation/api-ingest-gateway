import { createRouter, createWebHashHistory } from 'vue-router'
import { api } from './api'
import LoginView from './views/LoginView.vue'
import AdminLayout from './layout/AdminLayout.vue'
import DataSourcesView from './views/DataSourcesView.vue'
import ApiKeysView from './views/ApiKeysView.vue'
import LogsView from './views/LogsView.vue'

const routes = [
  { path: '/login', component: LoginView, meta: { public: true } },
  {
    path: '/',
    component: AdminLayout,
    redirect: '/datasources',
    children: [
      { path: 'datasources', component: DataSourcesView },
      { path: 'api-keys', component: ApiKeysView },
      { path: 'logs', component: LogsView },
    ],
  },
  { path: '/:pathMatch(.*)*', redirect: '/datasources' },
]

const router = createRouter({
  history: createWebHashHistory(),
  routes,
})

router.beforeEach(async (to) => {
  if (to.meta.public) {
    return true
  }
  try {
    await api.me()
    return true
  } catch {
    return '/login'
  }
})

export default router
