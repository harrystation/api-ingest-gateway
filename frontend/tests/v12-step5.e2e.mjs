import assert from 'node:assert/strict'
import fs from 'node:fs'
import path from 'node:path'
import { chromium } from 'playwright-core'

const baseUrl = process.env.BASE_URL
const h2JarPath = process.env.H2_JAR_PATH
const targetUrl = process.env.TARGET_H2_URL
const targetPassword = process.env.TARGET_H2_PASSWORD
const screenshotDir = process.env.SCREENSHOT_DIR
const edgePath = process.env.EDGE_PATH

if (!baseUrl || !h2JarPath || !targetUrl || !targetPassword || !screenshotDir || !edgePath) {
  throw new Error('Missing Step 5 browser environment')
}
fs.mkdirSync(screenshotDir, { recursive: true })

const browser = await chromium.launch({
  executablePath: edgePath,
  headless: true,
  args: ['--no-sandbox', '--disable-dev-shm-usage'],
})
const adminContext = await browser.newContext({
  baseURL: baseUrl,
  viewport: { width: 1500, height: 1000 },
})
const pageErrors = []
const adminPage = await adminContext.newPage()
adminPage.setDefaultTimeout(20000)
adminPage.on('pageerror', (error) => pageErrors.push(String(error)))

const apiContext = await browser.newContext({ baseURL: baseUrl })
const request = apiContext.request

const suffix = Date.now().toString(36)
const driverCode = `step5h2${suffix}`
const driverName = `Step5 H2 ${suffix}`
const mainDataSourceName = `Step5 主数据源 ${suffix}`
const brokenDataSourceName = `Step5 故障数据源 ${suffix}`
const userA = `step5-a-${suffix}`
const userB = `step5-b-${suffix}`
const userAPassword = 'Step5UserA-9!'
const userBPassword = 'Step5UserB-9!'
const userANewPassword = 'Step5UserA-9!x'
const userBNewPassword = 'Step5UserB-9!x'
const adminPassword = 'Step5Admin-9!'

const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

async function shot(page, name) {
  await page.screenshot({ path: path.join(screenshotDir, name), fullPage: true })
}

async function waitForMessagesGone(page) {
  await page.waitForFunction(
    () => document.querySelectorAll('.el-message').length === 0,
    null,
    { timeout: 8000 }
  ).catch(() => {})
}

function dialogWithText(page, text) {
  return page.locator('.el-dialog').filter({ hasText: text }).last()
}

function field(scope, label) {
  return scope.getByLabel(label, { exact: true }).first()
}

function formItem(scope, label) {
  return scope.locator('.el-form-item').filter({ hasText: label }).first()
}

function menu(page, label) {
  return page.locator('.el-menu-item').filter({ hasText: label }).first()
}

async function navigate(page, label, heading) {
  await menu(page, label).click()
  if (heading) {
    await page.getByRole('heading', { name: heading }).waitFor()
  }
}

async function confirmMessageBox(page) {
  const box = page.locator('.el-message-box').last()
  await box.waitFor()
  await box.locator('.el-button--primary').click()
  await box.waitFor({ state: 'hidden' })
}

function raceGate() {
  let resolve
  const promise = new Promise((done) => { resolve = done })
  return { promise, resolve }
}
async function verifyDelayedRotationLogout(page, rowName, apiPrefix) {
  const arrived = raceGate()
  const releaseRotation = raceGate()
  const logoutArrived = raceGate()
  const releaseLogout = raceGate()
  let returnedToken = ''
  const rotatePattern = '**' + apiPrefix + '/*/rotate'
  const logoutPattern = '**/api/auth/logout'
  await page.route(rotatePattern, async (route) => {
    const response = await route.fetch()
    assert.equal(response.status(), 200)
    returnedToken = (await response.json()).token
    arrived.resolve()
    await releaseRotation.promise
    await route.fulfill({ response })
  })
  await page.route(logoutPattern, async (route) => {
    logoutArrived.resolve()
    await releaseLogout.promise
    await route.continue()
  })
  try {
    const row = page.locator('.el-table__row').filter({ hasText: rowName }).first()
    await row.waitFor()
    await row.getByRole('button', { name: '轮换', exact: true }).click()
    await confirmMessageBox(page)
    await arrived.promise
    await page.getByRole('button', { name: '退出登录' }).click()
    await logoutArrived.promise
    const seen = page.waitForResponse((response) => response.url().endsWith('/rotate'))
    releaseRotation.resolve()
    await seen
    // Logout is deliberately held so the old component remains mounted.
    await delay(150)
    assert.equal(await page.getByRole('dialog', { name: 'Token 已生成', exact: true }).isVisible(), false)
    const values = await page.locator('input').evaluateAll((inputs) => inputs.map((input) => input.value))
    assert.equal(values.includes(returnedToken), false)
  } finally {
    releaseRotation.resolve()
    releaseLogout.resolve()
    await page.waitForURL('**/#/login')
    await page.unroute(rotatePattern)
    await page.unroute(logoutPattern)
  }
}
async function verifyDelayedMetadataSwitch(page) {
  const arrived = raceGate()
  const release = raceGate()
  const source = (id, name, table) => ({
    dataSourceId: id, dataSourceName: name, grantVersion: 1,
    allowedTables: [{ table }], effectiveAllowedOperations: ['SELECT'],
    effectiveAllowTableInfo: true,
  })
  const pattern = '**/api/me/data-sources**'
  await page.route(pattern, async (route) => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/columns') && url.pathname.includes('/99001/')) {
      arrived.resolve()
      await release.promise
      await route.fulfill({ json: { columns: [{ columnName: 'RACE_A_ONLY', typeName: 'INT' }] } })
    } else if (url.pathname.endsWith('/columns')) {
      await route.fulfill({ json: { columns: [{ columnName: 'RACE_B_ONLY', typeName: 'INT' }] } })
    } else if (url.pathname.endsWith('/tables')) {
      await route.fulfill({ json: { tables: [{ table: url.pathname.includes('/99001/') ? 'RACE_A' : 'RACE_B' }] } })
    } else {
      await route.fulfill({ json: { items: [
        source('99001', 'Race source A', 'RACE_A'), source('99002', 'Race source B', 'RACE_B'),
      ] } })
    }
  })
  try {
    await page.goto(baseUrl + '/#/me/data-sources')
    await page.reload()
    const rowA = page.locator('.el-table__row').filter({ hasText: 'Race source A' })
    await rowA.getByRole('button', { name: '表 / 列', exact: true }).click()
    const popupA = page.getByRole('dialog', { name: '表 / 列：Race source A', exact: true })
    await popupA.locator('.el-table__row').filter({ hasText: 'RACE_A' }).click()
    await arrived.promise
    await popupA.locator('.el-dialog__headerbtn').click()
    await popupA.waitFor({ state: 'hidden' })
    await page.locator('.el-table__row').filter({ hasText: 'Race source B' })
      .getByRole('button', { name: '表 / 列', exact: true }).click()
    const popupB = page.getByRole('dialog', { name: '表 / 列：Race source B', exact: true })
    const seen = page.waitForResponse((response) => response.url().includes('/99001/columns'))
    release.resolve()
    await seen
    await delay(150)
    assert.equal((await popupB.textContent()).includes('RACE_A_ONLY'), false)
    await popupB.locator('.el-table__row').filter({ hasText: 'RACE_B' }).click()
    await popupB.getByText('RACE_B_ONLY', { exact: true }).waitFor()
    await popupB.locator('.el-dialog__headerbtn').click()
    await popupB.waitFor({ state: 'hidden' })
  } finally {
    release.resolve()
    await page.unroute(pattern)
  }
}
async function login(page, username, password) {
  await page.goto(`${baseUrl}/#/login`)
  await page.getByPlaceholder('请输入用户名').fill(username)
  await page.getByPlaceholder('请输入密码').fill(password)
  const responsePromise = page.waitForResponse(
    (response) => response.url().endsWith('/api/auth/login') && response.request().method() === 'POST'
  )
  await page.getByRole('button', { name: '登录' }).click()
  const response = await responsePromise
  const body = await response.json()
  assert.equal(response.status(), 200, `login failed: ${JSON.stringify(body)}`)
  return body
}

async function changePassword(page, oldPassword, newPassword) {
  const inputs = page.locator('.login-card input')
  await inputs.nth(0).fill(oldPassword)
  await inputs.nth(1).fill(newPassword)
  await inputs.nth(2).fill(newPassword)
  await page.getByRole('button', { name: '修改密码' }).click()
  await page.waitForURL('**/#/login')
}

async function apiLogin(username, password) {
  const response = await request.post('/api/auth/login', { data: { username, password } })
  const body = await response.json()
  assert.equal(response.status(), 200, `API login failed: ${JSON.stringify(body)}`)
  return body
}

function auth(token) {
  return { Authorization: `Bearer ${token}` }
}

async function expectStatus(response, expected, label) {
  const text = await response.text()
  assert.equal(response.status(), expected, `${label}: ${text}`)
  return text ? JSON.parse(text) : null
}

async function selectOption(page, scope, label, optionName) {
  const item = formItem(scope, label)
  await item.locator('.el-select').click()
  const option = page.getByRole('option', { name: optionName }).last()
  await option.waitFor()
  await option.click()
  await page.keyboard.press('Escape')
}

async function dataCall(token, payload) {
  return request.post('/api/v1/data', {
    headers: { ...auth(token), 'Content-Type': 'application/json' },
    data: payload,
  })
}

try {
  // 1. ADMIN first login, password change, and Step 5 menus.
  await adminPage.goto(`${baseUrl}/#/login`)
  await adminPage.getByPlaceholder('请输入用户名').waitFor()
  const adminFirst = await login(adminPage, 'admin', 'admin')
  assert.equal(adminFirst.user.mustChangePassword, true)
  await adminPage.waitForURL('**/#/change-password')
  await changePassword(adminPage, 'admin', adminPassword)
  const adminSession = await login(adminPage, 'admin', adminPassword)
  assert.equal(adminSession.user.role, 'ADMIN')
  await adminPage.waitForURL('**/#/datasources')
  await adminPage.getByRole('heading', { name: '数据源' }).waitFor()
  await shot(adminPage, '01-admin-datasources.png')

  const adminApiSession = await apiLogin('admin', adminPassword)
  const adminAccessToken = adminApiSession.accessToken
  await expectStatus(
    await request.get('/api/admin/users', { headers: auth(adminAccessToken) }),
    200,
    'admin API'
  )

  // 2. H2 driver upload via API, A/B USER accounts via API.
  const upload = await request.post('/api/admin/jdbc-drivers/upload', {
    headers: auth(adminAccessToken),
    multipart: {
      file: {
        name: 'h2.jar',
        mimeType: 'application/java-archive',
        buffer: fs.readFileSync(h2JarPath),
      },
      code: driverCode,
      name: driverName,
      driverClass: 'org.h2.Driver',
      versionLabel: 'step5-browser',
    },
  })
  const uploaded = await expectStatus(upload, 200, 'driver upload')
  assert.ok(uploaded.id)
  await adminPage.reload()
  await adminPage.getByRole('heading', { name: '数据源' }).waitFor()

  const createdA = await expectStatus(
    await request.post('/api/admin/users', {
      headers: auth(adminAccessToken),
      data: { username: userA, password: userAPassword, role: 'USER', enabled: true },
    }),
    200,
    'create user A'
  )
  const createdB = await expectStatus(
    await request.post('/api/admin/users', {
      headers: auth(adminAccessToken),
      data: { username: userB, password: userBPassword, role: 'USER', enabled: true },
    }),
    200,
    'create user B'
  )
  assert.equal(createdA.role, 'USER')
  assert.equal(createdB.role, 'USER')

  // 3. ADMIN data-source form: independent CRUD/label capabilities.
  await navigate(adminPage, '数据源', '数据源')
  await adminPage.getByRole('button', { name: '新增数据源' }).click()
  const dsDialog = dialogWithText(adminPage, '新增数据源')
  await field(dsDialog, '名称').fill(mainDataSourceName)
  await formItem(dsDialog, 'JDBC 驱动').locator('.el-select').click()
  await adminPage.getByRole('option', { name: new RegExp(driverName) }).first().click()
  await field(dsDialog, 'JDBC URL').fill(targetUrl)
  await field(dsDialog, '用户名').fill('sa')
  await field(dsDialog, '密码').fill(targetPassword)
  const dsCapabilities = formItem(dsDialog, 'CRUD 上限')
  await dsCapabilities.locator('.el-checkbox').filter({ hasText: 'SELECT' }).click()
  await dsCapabilities.locator('.el-checkbox').filter({ hasText: 'UPDATE' }).click()
  assert.equal(await dsCapabilities.locator('.el-checkbox').filter({ hasText: 'INSERT' }).isChecked(), true)
  assert.equal(await dsCapabilities.locator('.el-checkbox').filter({ hasText: 'DELETE' }).isChecked(), true)
  await formItem(dsDialog, '查看表结构').locator('.el-switch').click()
  await dsDialog.getByRole('button', { name: '测试连接' }).click()
  await adminPage.locator('.el-message--success').last().waitFor()
  await shot(adminPage, '02-admin-datasource-capabilities.png')
  await dsDialog.getByRole('button', { name: '保存' }).click()
  await adminPage.locator('.el-message--success').last().waitFor()
  const mainDsRow = adminPage.locator('.el-table__row').filter({ hasText: mainDataSourceName }).first()
  await mainDsRow.waitFor()
  await shot(adminPage, '03-admin-datasource-list.png')
  const adminDataSources = await expectStatus(
    await request.get('/api/admin/datasources', { headers: auth(adminAccessToken) }),
    200,
    'list data sources'
  )
  const mainDataSource = adminDataSources.find((item) => item.name === mainDataSourceName)
  assert.ok(mainDataSource)
  assert.deepEqual([...mainDataSource.allowedOperations].sort(), ['DELETE', 'INSERT'])
  assert.equal(mainDataSource.allowTableInfo, true)

  // 4. ADMIN grant page: create A grant using only the data-source ceiling.
  await navigate(adminPage, '用户授权', '用户授权')
  await adminPage.getByRole('heading', { name: '用户授权' }).waitFor()
  await adminPage.locator('.el-form-item').filter({ hasText: '用户' }).locator('.el-select').click()
  await adminPage.getByRole('option', { name: new RegExp(userA) }).last().click()
  await adminPage.getByRole('button', { name: '查询', exact: true }).click()
  await adminPage.getByRole('button', { name: '新增授权' }).click()
  const grantDialog = dialogWithText(adminPage, '新增用户授权')
  await selectOption(adminPage, grantDialog, '数据源', new RegExp(mainDataSourceName))
  await formItem(grantDialog, '授权表').locator('.el-select').click()
  await adminPage.getByRole('option', { name: /AI_SCORE/ }).last().click()
  await adminPage.keyboard.press('Escape')
  const grantOps = formItem(grantDialog, 'CRUD 权限')
  await grantOps.locator('.el-checkbox').filter({ hasText: 'INSERT' }).click()
  await grantOps.locator('.el-checkbox').filter({ hasText: 'DELETE' }).click()
  assert.equal(await grantOps.locator('.el-checkbox').filter({ hasText: 'SELECT' }).count(), 0)
  assert.equal(await grantOps.locator('.el-checkbox').filter({ hasText: 'UPDATE' }).count(), 0)
  await formItem(grantDialog, '查看表结构').locator('.el-switch').click()
  await shot(adminPage, '04-admin-grant-dialog.png')
  await grantDialog.getByRole('button', { name: '保存' }).click()
  await adminPage.locator('.el-message--success').last().waitFor()
  const grantRow = adminPage.locator('.el-table__row').filter({ hasText: mainDataSourceName }).first()
  await grantRow.waitFor()
  await shot(adminPage, '05-admin-grant-list.png')

  const tablesForMain = await expectStatus(
    await request.get(`/api/admin/datasources/${mainDataSource.id}/tables`, {
      headers: auth(adminAccessToken),
    }),
    200,
    'main tables'
  )
  const aiTable = tablesForMain.tables.find((table) => table.table === 'AI_SCORE')
  assert.ok(aiTable)
  const grantsA = await expectStatus(
    await request.get(`/api/admin/users/${createdA.id}/data-source-grants?status=active`, {
      headers: auth(adminAccessToken),
    }),
    200,
    'list grants A'
  )
  const grantA = grantsA.items[0]
  assert.ok(grantA)
  assert.equal(grantA.allowTableInfo, true)
  assert.deepEqual([...grantA.allowedOperations].sort(), ['DELETE', 'INSERT'])

  const grantBCreate = await expectStatus(
    await request.post(`/api/admin/users/${createdB.id}/data-source-grants`, {
      headers: { ...auth(adminAccessToken), 'Content-Type': 'application/json' },
      data: {
        dataSourceId: Number(mainDataSource.id),
        allowedTables: [aiTable],
        allowedOperations: ['INSERT', 'DELETE'],
        allowTableInfo: true,
      },
    }),
    200,
    'create grant B'
  )
  assert.equal(grantBCreate.userTokensRevoked, 0)

  // 5. A first login, password change, role-safe menus and direct route guard.
  const aContext = await browser.newContext({
    baseURL: baseUrl,
    viewport: { width: 1280, height: 900 },
  })
  const aPage = await aContext.newPage()
  aPage.setDefaultTimeout(20000)
  aPage.on('pageerror', (error) => pageErrors.push(String(error)))
  const aFirst = await login(aPage, userA, userAPassword)
  assert.equal(aFirst.user.mustChangePassword, true)
  await aPage.waitForURL('**/#/change-password')
  await changePassword(aPage, userAPassword, userANewPassword)
  await login(aPage, userA, userANewPassword)
  await aPage.waitForURL('**/#/me/data-sources')
  await aPage.getByRole('heading', { name: '我的数据源' }).waitFor()
  const aSession = await apiLogin(userA, userANewPassword)
  await menu(aPage, '我的 Token').waitFor()
  assert.equal(await menu(aPage, '用户管理').count(), 0)
  await aPage.goto(`${baseUrl}/#/users`)
  await aPage.waitForURL('**/#/me/data-sources')
  await aPage.getByRole('heading', { name: '我的数据源' }).waitFor()
  await shot(aPage, '06-user-a-datasources.png')
  assert.equal((await aPage.content()).includes('jdbc:h2'), false)

  // 6. A self-service table-info-only token, no-sample and no-SELECT sample boundaries.
  await navigate(aPage, '我的 Token', '我的 Token')
  await aPage.getByRole('button', { name: '创建 Token' }).click()
  const tokenDialog = dialogWithText(aPage, '创建 Token')
  await field(tokenDialog, '名称').fill(`ti-only-${suffix}`)
  await selectOption(aPage, tokenDialog, '允许表', /AI_SCORE/)
  const opsItem = formItem(tokenDialog, '允许操作')
  await opsItem.locator('.el-checkbox').filter({ hasText: 'INSERT' }).click()
  assert.equal(await opsItem.locator('.el-checkbox').filter({ hasText: 'SELECT' }).count(), 0)
  await formItem(tokenDialog, '查看表结构').locator('.el-switch').click()
  await shot(aPage, '07-user-token-tableinfo-only.png')
  await tokenDialog.getByRole('button', { name: '保存' }).click()
  const rawDialog = dialogWithText(aPage, 'Token 已生成')
  await rawDialog.waitFor()
  const tableInfoOnlyRaw = await rawDialog.locator('input').first().inputValue()
  assert.ok(tableInfoOnlyRaw)
  assert.equal((await aPage.evaluate(() => JSON.stringify(localStorage))).includes(tableInfoOnlyRaw), false)
  assert.equal(aPage.url().includes(tableInfoOnlyRaw), false)
  await rawDialog.getByRole('button', { name: '关闭' }).click()
  await rawDialog.waitFor({ state: 'hidden' })
  await shot(aPage, '08-user-token-list.png')

  const tableInfoDefault = await expectStatus(
    await request.post('/api/v1/table-info', {
      headers: { ...auth(tableInfoOnlyRaw), 'Content-Type': 'application/json' },
      data: { table: 'AI_SCORE' },
    }),
    200,
    'table-info default'
  )
  assert.equal(tableInfoDefault.data.operation, 'TABLE_INFO')
  assert.ok(tableInfoDefault.data.primaryKeys.includes('ID'))
  const tableInfoSample = await request.post('/api/v1/table-info', {
    headers: { ...auth(tableInfoOnlyRaw), 'Content-Type': 'application/json' },
    data: { table: 'AI_SCORE', includeSample: true },
  })
  assert.equal(tableInfoSample.status(), 403, 'no-SELECT sample must be rejected before target access')
  const tableInfoOnlyInsert = await dataCall(tableInfoOnlyRaw, {
    operation: 'INSERT',
    table: 'AI_SCORE',
    rows: [{ CODE: 'ti-only-denied', USER_ID: 1 }],
  })
  assert.equal(tableInfoOnlyInsert.status(), 403)

  // 7. A CRUD token without table-info still executes; SELECT and out-of-grant writes are rejected.
  await navigate(aPage, '我的 Token', '我的 Token')
  await aPage.getByRole('button', { name: '创建 Token' }).click()
  const crudDialog = dialogWithText(aPage, '创建 Token')
  await field(crudDialog, '名称').fill(`crud-only-${suffix}`)
  await selectOption(aPage, crudDialog, '允许表', /AI_SCORE/)
  await shot(aPage, '09-user-token-crud-only.png')
  await crudDialog.getByRole('button', { name: '保存' }).click()
  const crudRawDialog = dialogWithText(aPage, 'Token 已生成')
  await crudRawDialog.waitFor()
  const crudRaw = await crudRawDialog.locator('input').first().inputValue()
  await crudRawDialog.getByRole('button', { name: '关闭' }).click()
  await crudRawDialog.waitFor({ state: 'hidden' })

  assert.equal((await dataCall(crudRaw, {
    operation: 'SELECT',
    table: 'AI_SCORE',
    columns: ['ID'],
    limit: 10,
  })).status(), 403)
  assert.equal((await dataCall(crudRaw, {
    operation: 'INSERT',
    table: 'OTHER_TABLE',
    rows: [{ CODE: 'out-of-grant' }],
  })).status(), 403)
  const insertCrud = await dataCall(crudRaw, {
    operation: 'INSERT',
    table: 'AI_SCORE',
    rows: [{ CODE: `a-crud-${suffix}`, USER_ID: 1 }],
  })
  await expectStatus(insertCrud, 200, 'A CRUD insert')
  const tableInfoCrud = await request.post('/api/v1/table-info', {
    headers: { ...auth(crudRaw), 'Content-Type': 'application/json' },
    data: { table: 'AI_SCORE', includeSample: false },
  })
  assert.equal(tableInfoCrud.status(), 403)

  // 8. Rotate creates a new token and immediately invalidates the old token.
  await navigate(aPage, '我的 Token', '我的 Token')
  await aPage.getByRole('button', { name: '创建 Token' }).click()
  const rotateDialog = dialogWithText(aPage, '创建 Token')
  await field(rotateDialog, '名称').fill(`rotate-${suffix}`)
  await selectOption(aPage, rotateDialog, '允许表', /AI_SCORE/)
  await rotateDialog.getByRole('button', { name: '保存' }).click()
  const rotateRawDialog = dialogWithText(aPage, 'Token 已生成')
  await rotateRawDialog.waitFor()
  const rotateOldRaw = await rotateRawDialog.locator('input').first().inputValue()
  await rotateRawDialog.getByRole('button', { name: '关闭' }).click()
  await rotateRawDialog.waitFor({ state: 'hidden' })
  const rotateRow = aPage.locator('.el-table__row').filter({ hasText: `rotate-${suffix}` }).first()
  await rotateRow.waitFor()
  await rotateRow.getByRole('button', { name: '轮换' }).click()
  await confirmMessageBox(aPage)
  const rotateNewDialog = dialogWithText(aPage, 'Token 已生成')
  await rotateNewDialog.waitFor()
  const rotateNewRaw = await rotateNewDialog.locator('input').first().inputValue()
  assert.notEqual(rotateOldRaw, rotateNewRaw)
  await rotateNewDialog.getByRole('button', { name: '关闭' }).click()
  await rotateNewDialog.waitFor({ state: 'hidden' })
  assert.equal((await dataCall(rotateOldRaw, {
    operation: 'INSERT',
    table: 'AI_SCORE',
    rows: [{ CODE: `old-token-${suffix}`, USER_ID: 1 }],
  })).status(), 401)
  await expectStatus(await dataCall(rotateNewRaw, {
    operation: 'INSERT',
    table: 'AI_SCORE',
    rows: [{ CODE: `new-token-${suffix}`, USER_ID: 1 }],
  }), 200, 'rotated token insert')

  // 8b. Self-service revoke and single delete, without leaving a plaintext residue.
  await navigate(aPage, '我的 Token', '我的 Token')
  await aPage.getByRole('button', { name: '创建 Token' }).click()
  const revokeDialog = dialogWithText(aPage, '创建 Token')
  await field(revokeDialog, '名称').fill(`revoke-me-${suffix}`)
  await selectOption(aPage, revokeDialog, '允许表', /AI_SCORE/)
  await revokeDialog.getByRole('button', { name: '保存' }).click()
  const revokeRawDialog = dialogWithText(aPage, 'Token 已生成')
  await revokeRawDialog.waitFor()
  await revokeRawDialog.getByRole('button', { name: '关闭' }).click()
  await revokeRawDialog.waitFor({ state: 'hidden' })
  const revokeRow = aPage.locator('.el-table__row').filter({ hasText: `revoke-me-${suffix}` }).first()
  await revokeRow.waitFor()
  await revokeRow.getByRole('button', { name: '撤销' }).click()
  await confirmMessageBox(aPage)
  await aPage.locator('.el-message--success').last().waitFor()
  await aPage.locator('.el-form-item').filter({ hasText: '状态' }).locator('.el-select').click()
  await aPage.getByRole('option', { name: '已撤销', exact: true }).last().click()
  await aPage.getByRole('button', { name: '查询', exact: true }).click()
  const revokedRow = aPage.locator('.el-table__row').filter({ hasText: `revoke-me-${suffix}` }).first()
  await revokedRow.waitFor()
  await revokedRow.locator('.el-tag').filter({ hasText: '已撤销' }).waitFor()
  await revokedRow.getByRole('button', { name: '删除' }).click()
  await confirmMessageBox(aPage)
  await aPage.locator('.el-message--success').last().waitFor()
  await aPage.locator('.el-table__row').filter({ hasText: `revoke-me-${suffix}` }).waitFor({ state: 'detached' })
  await shot(aPage, '09b-user-token-revoke-delete.png')

  // 9. B login and isolation: no A tokens/plaintext, safe 404 for another owner's ID.
  const bContext = await browser.newContext({
    baseURL: baseUrl,
    viewport: { width: 1280, height: 900 },
  })
  const bPage = await bContext.newPage()
  bPage.setDefaultTimeout(20000)
  bPage.on('pageerror', (error) => pageErrors.push(String(error)))
  await login(bPage, userB, userBPassword)
  await bPage.waitForURL('**/#/change-password')
  await changePassword(bPage, userBPassword, userBNewPassword)
  await login(bPage, userB, userBNewPassword)
  await bPage.waitForURL('**/#/me/data-sources')
  await bPage.getByRole('heading', { name: '我的数据源' }).waitFor()
  await navigate(bPage, '我的 Token', '我的 Token')
  await bPage.getByRole('heading', { name: '我的 Token' }).waitFor()
  assert.equal((await bPage.content()).includes(tableInfoOnlyRaw), false)
  assert.equal((await bPage.content()).includes(crudRaw), false)
  assert.equal((await bPage.content()).includes('ti-only-' + suffix), false)
  await bPage.goto(`${baseUrl}/#/users`)
  await bPage.waitForURL('**/#/me/data-sources')
  const bSession = await apiLogin(userB, userBNewPassword)
  const aTokens = await expectStatus(
    await request.get('/api/me/tokens/page?pageSize=100&status=all', {
      headers: auth(aSession.accessToken),
    }),
    200,
    'A tokens'
  )
  const someAToken = aTokens.items.find((item) => item.name === `crud-only-${suffix}`)
  assert.ok(someAToken)
  assert.equal((await request.get(`/api/me/tokens/${someAToken.id}`, {
    headers: auth(bSession.accessToken),
  })).status(), 404)

  // 10. B can insert with its own token while A cannot use B's token.
  const bToken = await expectStatus(
    await request.post('/api/me/tokens', {
      headers: { ...auth(bSession.accessToken), 'Content-Type': 'application/json' },
      data: {
        name: `b-token-${suffix}`,
        dataSourceId: Number(mainDataSource.id),
        allowedTables: [aiTable],
        allowedOperations: ['INSERT'],
        allowTableInfo: false,
        enabled: true,
        expiresAt: null,
      },
    }),
    200,
    'create B token'
  )
  await expectStatus(await dataCall(bToken.token, {
    operation: 'INSERT',
    table: 'AI_SCORE',
    rows: [{ CODE: `b-${suffix}`, USER_ID: 2 }],
  }), 200, 'B token insert')
  assert.equal((await dataCall(bToken.token, {
    operation: 'INSERT',
    table: 'AI_SCORE',
    rows: [{ CODE: `b-second-${suffix}`, USER_ID: 2 }],
  })).status(), 200)
  assert.equal((await request.get(`/api/me/tokens/${someAToken.id}`, {
    headers: auth(aSession.accessToken),
  })).status(), 200)

  // 11. Admin token ownership filters and read-only USER token edit surface.
  await navigate(adminPage, '访问 Token', '访问 Token')
  await formItem(adminPage.locator('.filter-card'), '归属').locator('.el-select').click()
  await adminPage.getByRole('option', { name: 'USER', exact: true }).click()
  const ownerFilter = adminPage.locator('.el-form-item').filter({ hasText: '归属用户' })
  await ownerFilter.locator('.el-select').click()
  await adminPage.getByRole('option', { name: new RegExp(userA) }).last().click()
  await adminPage.getByRole('button', { name: '查询', exact: true }).click()
  const adminUserRow = adminPage.locator('.el-table__row').filter({ hasText: `crud-only-${suffix}` }).first()
  await adminUserRow.waitFor()
  assert.match(await adminUserRow.textContent(), new RegExp(userA))
  await adminUserRow.getByRole('button', { name: '编辑' }).click()
  const adminEditDialog = dialogWithText(adminPage, '编辑 Token')
  await adminEditDialog.waitFor()
  assert.match(await adminEditDialog.textContent(), /归属用户、授权和数据源只读/)
  assert.equal(await adminEditDialog.locator('.el-form-item').filter({ hasText: '数据源' }).locator('.el-select.is-disabled, .el-select__wrapper.is-disabled').count() > 0, true)
  await adminEditDialog.locator('.el-dialog__headerbtn').click()

  // 12. Admin grant edit invalidates A tokens and reports the server count.
  await navigate(adminPage, '用户授权', '用户授权')
  await adminPage.locator('.el-form-item').filter({ hasText: '用户' }).locator('.el-select').click()
  await adminPage.getByRole('option', { name: new RegExp(userA) }).last().click()
  await adminPage.getByRole('button', { name: '查询', exact: true }).click()
  const editGrantRow = adminPage.locator('.el-table__row').filter({ hasText: mainDataSourceName }).first()
  await editGrantRow.waitFor()
  await editGrantRow.getByRole('button', { name: '编辑' }).click()
  const editGrantDialog = dialogWithText(adminPage, '编辑用户授权')
  await editGrantDialog.waitFor()
  await editGrantDialog.getByRole('button', { name: '保存' }).click()
  await confirmMessageBox(adminPage)
  const grantSuccess = adminPage.locator('.el-message--success').filter({ hasText: '授权已更新' }).last()
  await grantSuccess.waitFor()
  assert.match(await grantSuccess.textContent(), /服务端本次撤销关联 USER Token [1-9]/)
  await shot(adminPage, '10-admin-grant-edit-invalidates.png')
  assert.equal((await dataCall(crudRaw, {
    operation: 'INSERT',
    table: 'AI_SCORE',
    rows: [{ CODE: `after-grant-edit-${suffix}`, USER_ID: 1 }],
  })).status(), 401)
  assert.equal((await request.post('/api/v1/table-info', {
    headers: { ...auth(tableInfoOnlyRaw), 'Content-Type': 'application/json' },
    data: { table: 'AI_SCORE' },
  })).status(), 401)

  // 13. TABLE_INFO logs are visible with the new operation filter and no sample values.
  await navigate(adminPage, '调用日志', '调用日志')
  await adminPage.locator('.el-form-item').filter({ hasText: '操作' }).locator('.el-select').click()
  await adminPage.getByRole('option', { name: 'TABLE_INFO', exact: true }).last().click()
  await adminPage.getByRole('button', { name: '查询', exact: true }).click()
  await adminPage.locator('.el-table__row').filter({ hasText: 'TABLE_INFO' }).first().waitFor()
  await shot(adminPage, '11-table-info-logs.png')

  // 14. Data-source pause/restore and user disable/restore.
  const pauseToken = await expectStatus(
    await request.post('/api/me/tokens', {
      headers: { ...auth(aSession.accessToken), 'Content-Type': 'application/json' },
      data: {
        name: `pause-token-${suffix}`,
        dataSourceId: Number(mainDataSource.id),
        allowedTables: [aiTable],
        allowedOperations: [],
        allowTableInfo: true,
        enabled: true,
        expiresAt: null,
      },
    }),
    200,
    'create pause token'
  )
  const pauseRaw = pauseToken.token
  await navigate(adminPage, '数据源', '数据源')
  const mainDsRowForPause = adminPage.locator('.el-table__row').filter({ hasText: mainDataSourceName }).first()
  await mainDsRowForPause.getByRole('button', { name: '编辑' }).click()
  const dsEditDialog = dialogWithText(adminPage, '编辑数据源')
  await formItem(dsEditDialog, '启用').locator('.el-switch').click()
  await dsEditDialog.getByRole('button', { name: '保存' }).click()
  await adminPage.locator('.el-message--success').filter({ hasText: '保存成功' }).last().waitFor()
  assert.equal((await request.post('/api/v1/table-info', {
    headers: { ...auth(pauseRaw), 'Content-Type': 'application/json' },
    data: { table: 'AI_SCORE' },
  })).status(), 503)
  await navigate(aPage, '我的数据源', '我的数据源')
  assert.equal((await aPage.content()).includes(mainDataSourceName), false)
  await navigate(aPage, '我的 Token', '我的 Token')
  const pausedTokenRow = aPage.locator('.el-table__row').filter({ hasText: `pause-token-${suffix}` }).first()
  await pausedTokenRow.waitFor()
  assert.match(await pausedTokenRow.textContent(), /当前不可用/)
  await shot(aPage, '13-user-token-source-paused.png')
  await navigate(adminPage, '数据源', '数据源')
  await mainDsRowForPause.getByRole('button', { name: '编辑' }).click()
  const dsRestoreDialog = dialogWithText(adminPage, '编辑数据源')
  await formItem(dsRestoreDialog, '启用').locator('.el-switch').click()
  await dsRestoreDialog.getByRole('button', { name: '保存' }).click()
  let restored = false
  for (let i = 0; i < 30; i++) {
    const list = await expectStatus(
      await request.get('/api/admin/datasources', { headers: auth(adminAccessToken) }),
      200,
      'poll restored data source'
    )
    if (list.find((item) => item.id === mainDataSource.id)?.enabled) {
      restored = true
      break
    }
    await delay(200)
  }
  assert.equal(restored, true, 'data source restore did not persist')
  assert.equal((await request.post('/api/v1/table-info', {
    headers: { ...auth(pauseRaw), 'Content-Type': 'application/json' },
    data: { table: 'AI_SCORE' },
  })).status(), 200)

  await navigate(adminPage, '用户管理', '用户管理')
  const aUserRow = adminPage.locator('.el-table__row').filter({ hasText: userA }).first()
  await aUserRow.getByRole('button', { name: '编辑' }).click()
  const userEditDialog = dialogWithText(adminPage, '编辑用户')
  await formItem(userEditDialog, '启用').locator('.el-switch').click()
  await userEditDialog.getByRole('button', { name: '保存' }).click()
  await adminPage.locator('.el-message--success').filter({ hasText: '用户已更新' }).last().waitFor()
  assert.equal((await request.get('/api/auth/me', { headers: auth(aSession.accessToken) })).status(), 401)
  assert.equal((await request.post('/api/v1/table-info', {
    headers: { ...auth(pauseRaw), 'Content-Type': 'application/json' },
    data: { table: 'AI_SCORE' },
  })).status(), 401)
  await aPage.reload()
  await aPage.waitForURL('**/#/login')
  await navigate(adminPage, '用户管理', '用户管理')
  await aUserRow.getByRole('button', { name: '编辑' }).click()
  const userRestoreDialog = dialogWithText(adminPage, '编辑用户')
  await formItem(userRestoreDialog, '启用').locator('.el-switch').click()
  await userRestoreDialog.getByRole('button', { name: '保存' }).click()
  await adminPage.locator('.el-message--success').filter({ hasText: '用户已更新' }).last().waitFor()
  await login(aPage, userA, userANewPassword)
  await aPage.waitForURL('**/#/me/data-sources')
  const aSession2 = await apiLogin(userA, userANewPassword)
  assert.equal((await request.post('/api/v1/table-info', {
    headers: { ...auth(pauseRaw), 'Content-Type': 'application/json' },
    data: { table: 'AI_SCORE' },
  })).status(), 401)

  // 15. Revoke and reauthorize: old tokens stay revoked; a new grant is a new authorization.
  const afterRestoreToken = await expectStatus(
    await request.post('/api/me/tokens', {
      headers: { ...auth(aSession2.accessToken), 'Content-Type': 'application/json' },
      data: {
        name: `after-restore-${suffix}`,
        dataSourceId: Number(mainDataSource.id),
        allowedTables: [aiTable],
        allowedOperations: [],
        allowTableInfo: true,
        enabled: true,
        expiresAt: null,
      },
    }),
    200,
    'token after restore'
  )
  await navigate(adminPage, '用户授权', '用户授权')
  await adminPage.locator('.el-form-item').filter({ hasText: '用户' }).locator('.el-select').click()
  await adminPage.getByRole('option', { name: new RegExp(userA) }).last().click()
  await adminPage.getByRole('button', { name: '查询', exact: true }).click()
  const revokeGrantRow = adminPage.locator('.el-table__row').filter({ hasText: mainDataSourceName }).first()
  await revokeGrantRow.waitFor()
  await revokeGrantRow.getByRole('button', { name: '撤销' }).click()
  await confirmMessageBox(adminPage)
  const revokeGrantMessage = adminPage.locator('.el-message--success').filter({ hasText: '授权已撤销' }).last()
  await revokeGrantMessage.waitFor()
  assert.match(await revokeGrantMessage.textContent(), /服务端本次撤销关联 USER Token 1 个/)
  assert.equal((await request.post('/api/v1/table-info', {
    headers: { ...auth(afterRestoreToken.token), 'Content-Type': 'application/json' },
    data: { table: 'AI_SCORE' },
  })).status(), 401)
  await navigate(aPage, '我的数据源', '我的数据源')
  await aPage.getByRole('button', { name: '刷新' }).click()
  await aPage.waitForFunction(
    (name) => !document.body.innerText.includes(name),
    mainDataSourceName
  )
  assert.equal((await aPage.content()).includes(mainDataSourceName), false)
  assert.equal((await request.post('/api/me/tokens', {
    headers: { ...auth(aSession2.accessToken), 'Content-Type': 'application/json' },
    data: {
      name: `without-grant-${suffix}`,
      dataSourceId: Number(mainDataSource.id),
      allowedTables: [aiTable],
      allowedOperations: [],
      allowTableInfo: true,
      enabled: true,
      expiresAt: null,
    },
  })).status() >= 400, true)
  const cleanupTokens = await request.get('/api/me/tokens/page?pageSize=100&status=revoked', {
    headers: auth(aSession2.accessToken),
  })
  assert.equal(cleanupTokens.status(), 200)
  const cleanupList = await cleanupTokens.json()
  assert.ok(cleanupList.items.length > 0)

  await navigate(adminPage, '用户授权', '用户授权')
  await adminPage.getByRole('button', { name: '新增授权' }).click()
  const reauthDialog = dialogWithText(adminPage, '新增用户授权')
  await selectOption(adminPage, reauthDialog, '数据源', new RegExp(mainDataSourceName))
  await formItem(reauthDialog, '授权表').locator('.el-select').click()
  await adminPage.getByRole('option', { name: /AI_SCORE/ }).last().click()
  await adminPage.keyboard.press('Escape')
  const reauthOps = formItem(reauthDialog, 'CRUD 权限')
  await reauthOps.locator('.el-checkbox').filter({ hasText: 'INSERT' }).click()
  await reauthOps.locator('.el-checkbox').filter({ hasText: 'DELETE' }).click()
  await formItem(reauthDialog, '查看表结构').locator('.el-switch').click()
  await reauthDialog.getByRole('button', { name: '保存' }).click()
  await adminPage.locator('.el-message--success').filter({ hasText: '授权已创建' }).last().waitFor()
  const reauthorizedA = await expectStatus(
    await request.get(`/api/admin/users/${createdA.id}/data-source-grants?status=active`, {
      headers: auth(adminAccessToken),
    }),
    200,
    'reauthorized A grant'
  )
  const reauthorizedGrant = reauthorizedA.items[0]
  assert.ok(reauthorizedGrant)
  assert.notEqual(reauthorizedGrant.id, grantA.id)
  assert.equal((await request.post('/api/v1/table-info', {
    headers: { ...auth(afterRestoreToken.token), 'Content-Type': 'application/json' },
    data: { table: 'AI_SCORE' },
  })).status(), 401)
  await login(aPage, userA, userANewPassword)
  await aPage.waitForURL('**/#/me/data-sources')
  const aSession3 = await apiLogin(userA, userANewPassword)
  const freshToken = await expectStatus(
    await request.post('/api/me/tokens', {
      headers: { ...auth(aSession3.accessToken), 'Content-Type': 'application/json' },
      data: {
        name: `fresh-grant-${suffix}`,
        dataSourceId: Number(mainDataSource.id),
        allowedTables: [aiTable],
        allowedOperations: [],
        allowTableInfo: true,
        enabled: true,
        expiresAt: null,
      },
    }),
    200,
    'fresh grant token'
  )
  await expectStatus(await request.post('/api/v1/table-info', {
    headers: { ...auth(freshToken.token), 'Content-Type': 'application/json' },
    data: { table: 'AI_SCORE' },
  }), 200, 'fresh grant table-info')

  // 16. Batch deletion: 21 revoked tokens span two pages; deleting the last page falls back to page 1.
  for (let index = 0; index < 21; index++) {
    const batchToken = await expectStatus(
      await request.post('/api/me/tokens', {
        headers: { ...auth(aSession3.accessToken), 'Content-Type': 'application/json' },
        data: {
          name: `batch-${index}-${suffix}`,
          dataSourceId: Number(mainDataSource.id),
          allowedTables: [aiTable],
          allowedOperations: [],
          allowTableInfo: true,
          enabled: true,
          expiresAt: null,
        },
      }),
      200,
      `create batch token ${index}`
    )
    await expectStatus(
      await request.post(`/api/me/tokens/${batchToken.tokenInfo.id}/revoke`, {
        headers: auth(aSession3.accessToken),
      }),
      200,
      `revoke batch token ${index}`
    )
  }
  await navigate(aPage, '我的 Token', '我的 Token')
  await aPage.locator('.el-form-item').filter({ hasText: '状态' }).locator('.el-select').click()
  await aPage.getByRole('option', { name: '已撤销', exact: true }).last().click()
  await aPage.getByRole('button', { name: '查询', exact: true }).click()
  await aPage.locator('.el-pagination .btn-next').click()
  await aPage.waitForFunction(
    () => document.querySelectorAll('.el-table__body-wrapper .el-table__row').length <= 20
  )
  const pageTwoRows = await aPage.locator('.el-table__body-wrapper .el-table__row').count()
  assert.ok(pageTwoRows > 0 && pageTwoRows <= 20)
  await aPage.locator('.el-table__header .el-checkbox').click()
  await shot(aPage, '14-user-revoked-tokens-page2.png')
  await aPage.getByRole('button', { name: /批量删除已撤销 Token/ }).click()
  await confirmMessageBox(aPage)
  await aPage.locator('.el-message--success').last().waitFor()
  await aPage.waitForFunction(
    () => document.querySelector('.el-pager li.is-active')?.textContent?.trim() === '1'
  )
  await shot(aPage, '15-user-batch-delete-page-fallback.png')

  // 17. 409 conflict keeps unsaved form content and reloads the authoritative grant.
  await navigate(adminPage, '用户授权', '用户授权')
  await adminPage.locator('.el-form-item').filter({ hasText: '用户' }).locator('.el-select').click()
  await adminPage.getByRole('option', { name: new RegExp(userB) }).last().click()
  await adminPage.getByRole('button', { name: '查询', exact: true }).click()
  const bGrantRow = adminPage.locator('.el-table__row').filter({ hasText: mainDataSourceName }).filter({ hasText: userB }).first()
  await bGrantRow.waitFor()
  await bGrantRow.getByRole('button', { name: '编辑' }).click()
  const conflictDialog = dialogWithText(adminPage, '编辑用户授权')
  await conflictDialog.waitFor()
  const bGrant = grantBCreate
  await expectStatus(await request.put(`/api/admin/data-source-grants/${bGrant.id}`, {
    headers: { ...auth(adminAccessToken), 'Content-Type': 'application/json' },
    data: {
      allowedTables: [aiTable],
      allowedOperations: ['INSERT', 'DELETE'],
      allowTableInfo: true,
      version: 0,
    },
  }), 200, 'bump grant B')

  await conflictDialog.getByRole('button', { name: '保存' }).click()
  await confirmMessageBox(adminPage)
  await adminPage.getByText('服务端最新版本').waitFor()
  await shot(adminPage, '16-grant-409.png')
  assert.match(await conflictDialog.textContent(), /授权已被其他操作修改/)
  await conflictDialog.locator('.el-dialog__headerbtn').click()
  assert.equal((await dataCall(bToken.token, {
    operation: 'INSERT',
    table: 'AI_SCORE',
    rows: [{ CODE: `b-after-409-${suffix}`, USER_ID: 2 }],
  })).status(), 401)

  // 18. Metadata failure is shown as an error, not an empty-table success.
  const brokenDs = await expectStatus(
    await request.post('/api/admin/datasources', {
      headers: { ...auth(adminAccessToken), 'Content-Type': 'application/json' },
      data: {
        name: brokenDataSourceName,
        driverId: Number(uploaded.id),
        jdbcUrl: 'jdbc:h2:tcp://127.0.0.1:1/step5broken;IFEXISTS=TRUE',
        username: 'sa',
        password: targetPassword,
        writePolicy: 'REQUIRE_TRANSACTION',
        poolMax: 2,
        poolMin: 0,
        maxConcurrency: 2,
        connectionTimeoutMs: 1000,
        timezone: null,
        enabled: true,
        allowedOperations: ['SELECT'],
        allowTableInfo: true,
      },
    }),
    200,
    'create broken data source'
  )
  await adminPage.reload()
  await navigate(adminPage, '用户授权', '用户授权')
  await adminPage.locator('.el-form-item').filter({ hasText: '用户' }).locator('.el-select').click()
  await adminPage.getByRole('option', { name: new RegExp(userB) }).last().click()
  await adminPage.getByRole('button', { name: '新增授权' }).click()
  const brokenGrantDialog = dialogWithText(adminPage, '新增用户授权')
  await selectOption(adminPage, brokenGrantDialog, '数据源', new RegExp(brokenDataSourceName))
  await brokenGrantDialog.getByText(/表元数据加载失败/).waitFor()
  await shot(adminPage, '17-metadata-failure.png')
  await brokenGrantDialog.locator('.el-dialog__headerbtn').click()

  // 19. Verification admin data source/token confirms authorized rows and no out-of-grant side effect.
  const verifyDs = await expectStatus(
    await request.post('/api/admin/datasources', {
      headers: { ...auth(adminAccessToken), 'Content-Type': 'application/json' },
      data: {
        name: `Step5 校验数据源 ${suffix}`,
        driverId: Number(uploaded.id),
        jdbcUrl: targetUrl,
        username: 'sa',
        password: targetPassword,
        writePolicy: 'REQUIRE_TRANSACTION',
        poolMax: 5,
        poolMin: 0,
        maxConcurrency: 5,
        connectionTimeoutMs: 3000,
        timezone: null,
        enabled: true,
        allowedOperations: ['INSERT', 'SELECT', 'UPDATE', 'DELETE'],
        allowTableInfo: true,
      },
    }),
    200,
    'create verification data source'
  )
  const verifyTables = await expectStatus(
    await request.get(`/api/admin/datasources/${verifyDs.id}/tables`, {
      headers: auth(adminAccessToken),
    }),
    200,
    'verification tables'
  )
  const aiVerifyTable = verifyTables.tables.find((table) => table.table === 'AI_SCORE')
  const otherVerifyTable = verifyTables.tables.find((table) => table.table === 'OTHER_TABLE')
  const verifyToken = await expectStatus(
    await request.post('/api/admin/tokens', {
      headers: { ...auth(adminAccessToken), 'Content-Type': 'application/json' },
      data: {
        name: `step5-verify-${suffix}`,
        dataSourceId: Number(verifyDs.id),
        inputPluginCode: 'json',
        allowedTables: [aiVerifyTable, otherVerifyTable],
        allowedOperations: ['SELECT', 'INSERT'],
        allowTableInfo: true,
        enabled: true,
        expiresAt: null,
      },
    }),
    200,
    'create verification token'
  )
  assert.equal(verifyToken.tokenInfo.ownerType, 'ADMIN')
  const aiCount = await expectStatus(await dataCall(verifyToken.token, {
    operation: 'SELECT',
    table: 'AI_SCORE',
    columns: ['ID', 'CODE'],
    limit: 100,
  }), 200, 'verify AI_SCORE count')
  const otherCount = await expectStatus(await dataCall(verifyToken.token, {
    operation: 'SELECT',
    table: 'OTHER_TABLE',
    columns: ['ID'],
    limit: 100,
  }), 200, 'verify OTHER_TABLE count')
  assert.equal(aiCount.data.returnedRows, 15)
  assert.equal(otherCount.data.returnedRows, 0)

  // 15. Narrow viewport remains usable and long content stays inside table scroll containers.
  await adminPage.setViewportSize({ width: 1024, height: 800 })
  await navigate(adminPage, '访问 Token', '访问 Token')
  await shot(adminPage, '12-narrow-layout.png')
  await adminPage.setViewportSize({ width: 1500, height: 1000 })

  // 20. Same-context account switch removes the previous user's token plaintext and data.
  await navigate(aPage, '我的 Token', '我的 Token')
  await aPage.getByRole('button', { name: '退出登录' }).click()
  await aPage.waitForURL('**/#/login')
  await login(aPage, userB, userBNewPassword)
  await aPage.waitForURL('**/#/me/data-sources')
  await aPage.getByRole('heading', { name: '我的数据源' }).waitFor()
  const switchedContent = await aPage.content()
  assert.equal(switchedContent.includes(freshToken.token), false)
  assert.equal(switchedContent.includes(`fresh-grant-${suffix}`), false)
  assert.equal((await aPage.evaluate(() => JSON.stringify(localStorage))).includes(freshToken.token), false)
  await shot(aPage, '18-account-switch.png')

  // Review regressions: real browser responses deliberately arrive after scope changes.
  await verifyDelayedMetadataSwitch(aPage)
  const raceUserSession = await apiLogin(userB, userBNewPassword)
  const raceUserToken = await expectStatus(await request.post('/api/me/tokens', {
    headers: { ...auth(raceUserSession.accessToken), 'Content-Type': 'application/json' },
    data: {
      name: 'race-user-' + suffix, dataSourceId: Number(mainDataSource.id),
      allowedTables: [aiTable], allowedOperations: ['INSERT'], allowTableInfo: false,
      enabled: true, expiresAt: null,
    },
  }), 200, 'create delayed-rotation USER fixture')
  assert.ok(raceUserToken.tokenInfo.id)
  await navigate(aPage, '我的 Token', '我的 Token')
  await verifyDelayedRotationLogout(aPage, 'race-user-' + suffix, '/api/me/tokens')
  await verifyDelayedRotationLogout(adminPage, 'step5-verify-' + suffix, '/api/admin/tokens')
  console.log('V12_STEP5_DELAYED_RACES_OK')
  assert.deepEqual(pageErrors, [])
  console.log('V12_STEP5_BROWSER_OK')
} finally {
  await adminContext.close()
  await apiContext.close()
  await browser.close()
}
