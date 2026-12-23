export const CRUD_OPERATIONS = ['INSERT', 'SELECT', 'UPDATE', 'DELETE']

export function tableKey(table) {
  return JSON.stringify([table?.catalog || '', table?.schema || '', table?.table || ''])
}

export function tableFromKey(key) {
  const [catalog, schema, table] = JSON.parse(key)
  return {
    catalog: catalog || null,
    schema: schema || null,
    table: table || null,
  }
}

export function tableLabel(table) {
  return [table?.catalog, table?.schema, table?.table].filter(Boolean).join(' / ')
}

export function hasAnyCapability(operations, allowTableInfo) {
  return (operations?.length || 0) > 0 || Boolean(allowTableInfo)
}

export function withinAllowed(operations, allowed) {
  const allowedSet = new Set(allowed || [])
  return (operations || []).filter((operation) => allowedSet.has(operation))
}

export function mergeTableOptions(metadata, extraTables) {
  const merged = new Map()
  for (const table of [...(metadata || []), ...(extraTables || [])]) {
    merged.set(tableKey(table), table)
  }
  return [...merged.values()]
}

export function tokenCapabilityError(tableKeys, operations, allowTableInfo) {
  if (!tableKeys?.length) {
    return '至少选择一个表'
  }
  if (!hasAnyCapability(operations, allowTableInfo)) {
    return '至少选择一项能力：CRUD 操作或查看表结构'
  }
  return ''
}
