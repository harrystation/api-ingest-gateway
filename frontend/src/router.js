import { createRouter, createWebHashHistory } from 'vue-router'
import { api, getCurrentUser } from './api'
import { canAccessRoute, homeForRole } from './access'
import LoginView from './views/LoginView.vue'
import RegisterView from './views/RegisterView.vue'
import ChangePasswordView from './views/ChangePasswordView.vue'
import NoAccessView from './views/NoAccessView.vue'
import AppLayout from './layout/AppLayout.vue'
import DataSourcesView from './views/DataSourcesView.vue'
import DriversView from './views/DriversView.vue'
import TokensView from './views/TokensView.vue'
import ApiKeysView from './views/ApiKeysView.vue'
import LogsView from './views/LogsView.vue'
import UsersView from './views/UsersView.vue'
import GrantsView from './views/GrantsView.vue'
import MyDataSourcesView from './views/MyDataSourcesView.vue'
import MyTokensView from './views/MyTokensView.vue'
import SettingsView from './views/SettingsView.vue'
import RuntimeStatusView from './views/RuntimeStatusView.vue'
import AuditLogsView from './views/AuditLogsView.vue'
import CleanupRunsView from './views/CleanupRunsView.vue'
import InputCapabilitiesView from './views/InputCapabilitiesView.vue'

const admin = { roles: ['ADMIN'] }
const user = { roles: ['USER'] }

const routes = [
  { path: '/login', component: LoginView, meta: { public: true } },
  { path: '/register', component: RegisterView, meta: { public: true } },
  { path: '/change-password', component: ChangePasswordView },
  { path: '/no-access', component: NoAccessView },
  {
    path: '/',
    component: AppLayout,
    redirect: () => homeForRole(getCurrentUser()?.role),
    children: [
      { path: 'datasources', component: DataSourcesView, meta: admin },
      { path: 'drivers', component: DriversView, meta: admin },
      { path: 'tokens', component: TokensView, meta: admin },
      { path: 'api-keys', component: ApiKeysView, meta: admin },
      { path: 'logs', component: LogsView, meta: admin },
      { path: 'users', component: UsersView, meta: admin },
      { path: 'grants', component: GrantsView, meta: admin },
      { path: 'settings', component: SettingsView, meta: admin },
      { path: 'input-plugins', component: InputCapabilitiesView, meta: admin },
      { path: 'runtime', component: RuntimeStatusView, meta: admin },
      { path: 'audit-logs', component: AuditLogsView, meta: admin },
      { path: 'cleanup-runs', component: CleanupRunsView, meta: admin },
      { path: 'me/data-sources', component: MyDataSourcesView, meta: user },
      { path: 'me/tokens', component: MyTokensView, meta: user },
    ],
  },
  { path: '/:pathMatch(.*)*', redirect: () => homeForRole(getCurrentUser()?.role) },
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
  if (!canAccessRoute(user.role, to.meta)) {
    return homeForRole(user.role)
  }
  return true
})

export default router
