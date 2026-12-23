import test from 'node:test'
import assert from 'node:assert/strict'
import { ADMIN_HOME, USER_HOME, canAccessRoute, homeForRole } from '../src/access.js'
import {
  hasAnyCapability,
  mergeTableOptions,
  tableFromKey,
  tableKey,
  tableLabel,
  tokenCapabilityError,
  withinAllowed,
} from '../src/capabilities.js'
import { createAsyncScope } from '../src/asyncScope.js'

test('role homes and route meta isolate ADMIN and USER pages', () => {
  assert.equal(homeForRole('ADMIN'), ADMIN_HOME)
  assert.equal(homeForRole('USER'), USER_HOME)
  assert.equal(canAccessRoute('ADMIN', { roles: ['ADMIN'] }), true)
  assert.equal(canAccessRoute('USER', { roles: ['ADMIN'] }), false)
  assert.equal(canAccessRoute('USER', { roles: ['USER'] }), true)
  assert.equal(canAccessRoute('ADMIN', { roles: ['USER'] }), false)
  assert.equal(canAccessRoute('USER', undefined), true)
})

test('table identity keeps same-name tables in different schemas distinct', () => {
  const first = { catalog: 'CAT', schema: 'A', table: 'ITEM' }
  const second = { catalog: 'CAT', schema: 'B', table: 'ITEM' }
  assert.notEqual(tableKey(first), tableKey(second))
  assert.equal(tableKey(tableFromKey(tableKey(first))), tableKey(first))
  assert.equal(tableLabel(first), 'CAT / A / ITEM')
})

test('capability check allows table-info-only and rejects no-capability tokens', () => {
  assert.equal(hasAnyCapability([], true), true)
  assert.equal(hasAnyCapability([], false), false)
  assert.equal(hasAnyCapability(['INSERT'], false), true)
  assert.equal(tokenCapabilityError([], [], true), '至少选择一个表')
  assert.equal(tokenCapabilityError(['k'], [], false), '至少选择一项能力：CRUD 操作或查看表结构')
  assert.equal(tokenCapabilityError(['k'], [], true), '')
})

test('capability intersection never adds permissions outside the grant', () => {
  assert.deepEqual(withinAllowed(['INSERT', 'SELECT'], ['SELECT']), ['SELECT'])
  assert.deepEqual(withinAllowed(['DELETE'], []), [])
})

test('table option merge deduplicates identities and preserves physical labels', () => {
  const one = { catalog: null, schema: 'PUBLIC', table: 'T' }
  const duplicate = { catalog: null, schema: 'PUBLIC', table: 'T' }
  const other = { catalog: null, schema: 'OTHER', table: 'T' }
  const result = mergeTableOptions([one], [duplicate, other])
  assert.equal(result.length, 2)
  assert.deepEqual(result.map(tableLabel).sort(), ['OTHER / T', 'PUBLIC / T'])
})

test('async scope only lets the newest load apply a result', async () => {
  const scope = createAsyncScope()
  const first = scope.next()
  const second = scope.next()
  assert.equal(scope.isCurrent(first), false)
  assert.equal(scope.isCurrent(second), true)
  scope.invalidate()
  assert.equal(scope.isCurrent(second), false)
  const third = scope.next()
  assert.equal(scope.isCurrent(third), true)
})
