import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import { createAsyncScope, createLifecycleScope } from '../src/asyncScope.js'
import * as capabilities from '../src/capabilities.js'

// Execute the actual SFC setup functions with deterministic promises.
// This exercises component wiring, not only the standalone scope helper.
function deferred() {
  let resolve
  const promise = new Promise((done) => { resolve = done })
  return { promise, resolve }
}
function component(name, api, confirm = async () => {}) {
  let generation = 1
  let unmount = () => {}
  const bindings = {
    ref: (value) => ({ value }),
    reactive: (value) => value,
    computed: (read) => ({ get value() { return read() } }),
    onMounted: () => {},
    onBeforeUnmount: (fn) => { unmount = fn },
    useRoute: () => ({ query: {} }),
    useRouter: () => ({ replace: async () => {}, push: () => {} }),
    ElMessage: { success() {}, error() {}, warning() {} },
    ElMessageBox: { confirm },
    errorMessage: (error) => String(error),
    errorStatus: () => 0,
    getSessionGeneration: () => generation,
    createAsyncScope, createLifecycleScope, ...capabilities, api,
  }
  const source = fs.readFileSync(new URL('../src/views/' + name, import.meta.url), 'utf8')
    .match(/<script setup>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm, '')
  const exports = name === 'MyDataSourcesView.vue'
    ? 'openMetadata, selectTable, closeMetadata, columns, tables, columnsLoading, metadataSource'
    : 'rotate, save, form, onSessionCleared, rawToken, rawDialogVisible'
  const view = new Function(...Object.keys(bindings), source + '\nreturn {' + exports + '}')
    (...Object.values(bindings))
  return {
    view,
    clearSession() { generation++; view.onSessionCleared() },
    unmount() { unmount() },
  }
}
globalThis.window = { removeEventListener() {} }
const emptyApi = {
  listDatasources: async () => [],
  listInputPlugins: async () => [],
  listUsers: async () => [],
  listTokensPage: async () => ({ items: [], total: 0 }),
  listMyTokensPage: async () => ({ items: [], total: 0 }),
}
for (const [name, rotateMethod, createMethod] of [
  ['MyTokensView.vue', 'rotateMyToken', 'createMyToken'],
  ['TokensView.vue', 'rotateToken', 'createToken'],
]) {
  test(name + ': delayed rotation cannot restore plaintext after session clear', async () => {
    const response = deferred()
    const app = component(name, { ...emptyApi, [rotateMethod]: () => response.promise })
    const pending = app.view.rotate({ id: '1', name: 'test' })
    await Promise.resolve()
    app.clearSession()
    response.resolve({ token: 'test-only-secret' })
    await pending
    assert.equal(app.view.rawToken.value, '')
    assert.equal(app.view.rawDialogVisible.value, false)
  })
  test(name + ': confirmation from an old session sends no rotation', async () => {
    const confirmation = deferred()
    let calls = 0
    const app = component(name, { ...emptyApi, [rotateMethod]: async () => { calls++; return {} } },
      () => confirmation.promise)
    const pending = app.view.rotate({ id: '1', name: 'test' })
    app.clearSession()
    confirmation.resolve()
    await pending
    assert.equal(calls, 0)
  })
  test(name + ': leaving the component invalidates pending rotation', async () => {
    const response = deferred()
    const app = component(name, { ...emptyApi, [rotateMethod]: () => response.promise })
    const pending = app.view.rotate({ id: '1', name: 'test' })
    await Promise.resolve()
    app.unmount()
    response.resolve({ token: 'test-only-secret' })
    await pending
    assert.equal(app.view.rawToken.value, '')
    assert.equal(app.view.rawDialogVisible.value, false)
  })
  test(name + ': double rotation makes one request and current response still works', async () => {
    const response = deferred()
    let calls = 0
    const app = component(name, { ...emptyApi, [rotateMethod]: () => { calls++; return response.promise } })
    const first = app.view.rotate({ id: '1', name: 'test' })
    const second = app.view.rotate({ id: '1', name: 'test' })
    await Promise.resolve()
    assert.equal(calls, 1)
    response.resolve({ token: 'test-only-secret' })
    await Promise.all([first, second])
    assert.equal(app.view.rawToken.value, 'test-only-secret')
    assert.equal(app.view.rawDialogVisible.value, true)
  })
  test(name + ': creation response after leaving cannot retain plaintext', async () => {
    const response = deferred()
    const app = component(name, { ...emptyApi, [createMethod]: () => response.promise })
    Object.assign(app.view.form, {
      name: 'test', dataSourceId: '1',
      allowedTables: [capabilities.tableKey({ table: 'T' })], allowedOperations: ['INSERT'],
    })
    const pending = app.view.save()
    app.unmount()
    response.resolve({ token: 'test-only-secret' })
    await pending
    assert.equal(app.view.rawToken.value, '')
    assert.equal(app.view.rawDialogVisible.value, false)
  })
}
test('metadata: delayed A columns cannot render under source B', async () => {
  const old = deferred()
  const app = component('MyDataSourcesView.vue', {
    listMyTables: async () => ({ tables: [] }), listMyColumns: () => old.promise,
  })
  await app.view.openMetadata({ dataSourceId: '1', dataSourceName: 'A' })
  const pending = app.view.selectTable({ table: 'A_TABLE' })
  await app.view.openMetadata({ dataSourceId: '2', dataSourceName: 'B' })
  old.resolve([{ columnName: 'A_ONLY' }])
  await pending
  assert.equal(app.view.metadataSource.value.dataSourceName, 'B')
  assert.deepEqual(app.view.columns.value, [])
  assert.equal(app.view.columnsLoading.value, false)
})
test('metadata: closing invalidates delayed table and column requests', async () => {
  const tables = deferred()
  const app = component('MyDataSourcesView.vue', { listMyTables: () => tables.promise })
  const pending = app.view.openMetadata({ dataSourceId: '1' })
  app.view.closeMetadata()
  tables.resolve({ tables: [{ table: 'OLD_TABLE' }] })
  await pending
  assert.deepEqual(app.view.tables.value, [])
})
test('metadata: a new valid column query still succeeds', async () => {
  const app = component('MyDataSourcesView.vue', {
    listMyTables: async () => ({ tables: [{ table: 'B_TABLE' }] }),
    listMyColumns: async () => [{ columnName: 'B_COLUMN' }],
  })
  await app.view.openMetadata({ dataSourceId: '2' })
  await app.view.selectTable({ table: 'B_TABLE' })
  assert.equal(app.view.columns.value[0].columnName, 'B_COLUMN')
})