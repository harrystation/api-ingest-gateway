import { createRouter, createWebHashHistory } from 'vue-router'
import { api } from './api'
import LoginView from './views/LoginView.vue'
import RegisterView from './views/RegisterView.vue'
import ChangePasswordView from './views/ChangePasswordView.vue'
import NoAccessView from './views/NoAccessView.vue'
import AdminLayout from './layout/AdminLayout.vue'
import DataSourcesView from './views/DataSourcesView.vue'
import DriversView from './views/DriversView.vue'
import TokensView from './views/TokensView.vue'
import ApiKeysView from './views/ApiKeysView.vue'
import LogsView from './views/LogsView.vue'
import UsersView from './views/UsersView.vue'
import SettingsView from './views/SettingsView.vue'
import RuntimeStatusView from './views/RuntimeStatusView.vue'
import AuditLogsView from './views/AuditLogsView.vue'
import CleanupRunsView from './views/CleanupRunsView.vue'
import InputCapabilitiesView from './views/InputCapabilitiesView.vue'

const routes = [
  { path: '/login', component: LoginView, meta: { public: true } },
  { path: '/register', component: RegisterView, meta: { public: true } },
  { path: '/change-password', component: ChangePasswordView },
  { path: '/no-access', component: NoAccessView },
  {
    path: '/',
    component: AdminLayout,
    redirect: '/datasources',
    children: [
      { path: 'datasources', component: DataSourcesView },
      { path: 'drivers', component: DriversView },
      { path: 'tokens', component: TokensView },
      { path: 'api-keys', component: ApiKeysView },
      { path: 'logs', component: LogsView },
      { path: 'users', component: UsersView },
      { path: 'settings', component: SettingsView },
      { path: 'input-plugins', component: InputCapabilitiesView },
      { path: 'runtime', component: RuntimeStatusView },
      { path: 'audit-logs', component: AuditLogsView },
      { path: 'cleanup-runs', component: CleanupRunsView },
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
  let user
  try {
    user = await api.me()
  } catch {
    return '/login'
  }
  if (user.mustChangePassword) {
    return to.path === '/change-password' ? true : '/change-password'
  }
  if (to.path === '/change-password' || to.path === '/no-access') {
    return true
  }
  if (user.role !== 'ADMIN') {
    return '/no-access'
  }
  return true
})

export default router
