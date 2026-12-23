export const CRUD_OPERATIONS = ['INSERT', 'SELECT', 'UPDATE', 'DELETE']
export const ADMIN_HOME = '/datasources'
export const USER_HOME = '/me/data-sources'

export function homeForRole(role) {
  return role === 'USER' ? USER_HOME : ADMIN_HOME
}

export function canAccessRoute(role, meta) {
  const roles = meta?.roles
  return !roles || roles.includes(role)
}
