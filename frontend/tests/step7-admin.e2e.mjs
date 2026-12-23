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
  throw new Error('Missing BASE_URL, H2_JAR_PATH, TARGET_H2_URL, TARGET_H2_PASSWORD, SCREENSHOT_DIR or EDGE_PATH')
}
fs.mkdirSync(screenshotDir, { recursive: true })

const browser = await chromium.launch({
  executablePath: edgePath,
  headless: true,
  args: ['--no-sandbox', '--disable-dev-shm-usage'],
})
const context = await browser.newContext({
  baseURL: baseUrl,
  viewport: { width: 1500, height: 1000 },
})
const page = await context.newPage()
page.setDefaultTimeout(20000)
const pageErrors = []
page.on('pageerror', (error) => pageErrors.push(String(error)))

const suffix = Date.now().toString(36)
const driverCode = `browser${suffix}`
const driverName = `浏览器验证驱动 ${suffix}`
const dataSourceName = `浏览器验证数据源 ${suffix}`
const tokenName = `浏览器验证 Token ${suffix}`
const userUsername = `browser-user-${suffix}`
const userPassword = 'BrowserUserPassword-9!'
const adminPassword = 'BrowserAdminPassword-9!'

const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

async function waitForMessagesGone() {
  await page.waitForFunction(
    () => document.querySelectorAll('.el-message').length === 0,
    null,
    { timeout: 8000 }
  ).catch(() => {})
}

async function shot(name) {
  await page.screenshot({
    path: path.join(screenshotDir, name),
    fullPage: true,
  })
}

function menu(label) {
  return page.locator('.el-menu-item').filter({ hasText: label }).first()
}

async function navigate(label, heading) {
  await menu(label).click()
  if (heading) {
    await page.getByRole('heading', { name: heading }).waitFor()
  }
}

function dialogWithText(text) {
  return page.locator('.el-dialog').filter({ hasText: text }).last()
}

function field(scope, label) {
  return scope.getByLabel(label, { exact: true }).first()
}

async function confirmMessageBox() {
  const box = page.locator('.el-message-box').last()
  await box.waitFor()
  await box.locator('.el-button--primary').click()
  await box.waitFor({ state: 'hidden' })
}

async function login(username, password) {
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

async function changePassword(oldPassword, newPassword) {
  const inputs = page.locator('.login-card input')
  await inputs.nth(0).fill(oldPassword)
  await inputs.nth(1).fill(newPassword)
  await inputs.nth(2).fill(newPassword)
  await page.getByRole('button', { name: '修改密码' }).click()
  await page.waitForURL('**/#/login')
}

try {
  await page.goto(`${baseUrl}/#/login`)
  await page.getByPlaceholder('请输入用户名').waitFor()
  await shot('01-login.png')

  const firstLogin = await login('admin', 'admin')
  assert.equal(firstLogin.user.mustChangePassword, true)
  await page.waitForURL('**/#/change-password')
  await shot('02-first-password-change.png')
  await changePassword('admin', adminPassword)

  const adminLogin = await login('admin', adminPassword)
  const adminAccessToken = adminLogin.accessToken
  assert.equal(adminLogin.user.mustChangePassword, false)
  await page.waitForURL('**/#/datasources')
  await page.getByRole('heading', { name: '数据源' }).waitFor()
  await shot('03-datasource-list.png')

  await page.reload()
  await page.getByRole('heading', { name: '数据源' }).waitFor()
  await menu('驱动管理').waitFor()
  assert.match(page.url(), /#\/datasources$/)
  await shot('04-after-refresh-session.png')

  // Drivers: list, upload, detail, disable/enable, delete.
  await navigate('驱动管理', 'JDBC 驱动')
  await page.getByRole('button', { name: '上传驱动' }).click()
  const uploadDialog = dialogWithText('上传 JDBC 驱动')
  await uploadDialog.locator('input[type=file]').setInputFiles(h2JarPath)
  await field(uploadDialog, 'Code').fill(driverCode)
  await field(uploadDialog, '名称').fill(driverName)
  await field(uploadDialog, '驱动类').fill('org.h2.Driver')
  await shot('05-driver-upload-dialog.png')
  await uploadDialog.getByRole('button', { name: '上传' }).click()
  await page.locator('.el-message--success').last().waitFor()
  const driverRow = page.locator('.el-table__row').filter({ hasText: driverCode }).first()
  await driverRow.waitFor()
  await driverRow.getByRole('button', { name: '详情' }).click()
  const driverDetail = dialogWithText('驱动详情')
  await driverDetail.waitFor()
  assert.match(await driverDetail.textContent(), /引用数据源/)
  await shot('06-driver-detail.png')
  await driverDetail.locator('.el-dialog__headerbtn').click()

  await driverRow.locator('.el-switch').click()
  await confirmMessageBox()
  await page.locator('.el-message--success').last().waitFor()
  await driverRow.locator('.el-switch').click()
  await page.locator('.el-message--success').last().waitFor()

  await driverRow.getByRole('button', { name: '删除' }).click()
  await confirmMessageBox()
  await page.locator('.el-message--success').last().waitFor()

  // Data source: create, test connection, table/column browser, KEEP edit.
  await navigate('数据源', '数据源')
  await page.getByRole('button', { name: '新增数据源' }).click()
  const dsDialog = dialogWithText('新增数据源')
  await field(dsDialog, '名称').fill(dataSourceName)
  await dsDialog.locator('.el-form-item').filter({ hasText: 'JDBC 驱动' }).locator('.el-select').click()
  await page.getByRole('option', { name: /H2/ }).first().click()
  await field(dsDialog, 'JDBC URL').fill(targetUrl)
  await field(dsDialog, '用户名').fill('sa')
  await field(dsDialog, '密码').fill(targetPassword)
  await dsDialog.getByRole('button', { name: '测试连接' }).click()
  await page.locator('.el-message--success').last().waitFor()
  await shot('07-datasource-create-dialog.png')
  await dsDialog.getByRole('button', { name: '保存' }).click()
  await page.locator('.el-message--success').last().waitFor()
  const dsRow = page.locator('.el-table__row').filter({ hasText: dataSourceName }).first()
  await dsRow.waitFor()
  await shot('08-datasource-list.png')

  await dsRow.getByRole('button', { name: '表/列' }).click()
  const metadataDialog = dialogWithText('表 / 列浏览')
  await metadataDialog.waitFor()
  const tableRow = metadataDialog.locator('.el-table__row').filter({ hasText: 'BROWSER_T' }).first()
  await tableRow.waitFor()
  await tableRow.click()
  await metadataDialog.getByText('ID', { exact: true }).waitFor()
  await shot('09-table-column-browser.png')
  await metadataDialog.locator('.el-dialog__headerbtn').click()

  await dsRow.getByRole('button', { name: '编辑' }).click()
  const editDialog = dialogWithText('编辑数据源')
  await editDialog.waitFor()
  assert.equal(await editDialog.getByRole('radio', { name: /KEEP/ }).isChecked(), true)
  await editDialog.getByRole('button', { name: '保存' }).click()
  await page.locator('.el-message--success').last().waitFor()

  await shot('10-datasource-after-edit.png')

  const dataSourceId = await page.evaluate(async ({ token, name }) => {
    const response = await fetch('/api/admin/datasources', {
      headers: { Authorization: `Bearer ${token}` },
    })
    const items = await response.json()
    return items.find((item) => item.name === name)?.id
  }, { token: adminAccessToken, name: dataSourceName })
  assert.ok(dataSourceId, 'created data source not found through the admin API')

  // Create a legacy API Key, call /api/insert, and remove the key. The raw key
  // stays in this test's memory only.
  const legacyRequestId = `browser-legacy-${suffix}`
  const legacyApiKeyName = `browser-legacy-key-${suffix}`
  const legacyKeyCreate = await page.evaluate(async ({ token, name, dataSourceIdValue }) => {
    const response = await fetch('/api/admin/api-keys', {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        name,
        dataSourceId: Number(dataSourceIdValue),
        allowedTables: ['BROWSER_T'],
      }),
    })
    return { status: response.status, body: await response.json() }
  }, { token: adminAccessToken, name: legacyApiKeyName, dataSourceIdValue: dataSourceId })
  assert.equal(legacyKeyCreate.status, 200, JSON.stringify(legacyKeyCreate.body))
  const legacyRawKey = legacyKeyCreate.body.key
  assert.ok(legacyRawKey)
  const legacyInsert = await page.evaluate(async ({ apiKey, requestId }) => {
    const response = await fetch('/api/insert', {
      method: 'POST',
      headers: {
        'X-API-Key': apiKey,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        table: 'BROWSER_T',
        requestId,
        insert_data: [{ ID: 2, CODE: 'legacy', NAME: 'legacy' }],
      }),
    })
    return { status: response.status, body: await response.text() }
  }, { apiKey: legacyRawKey, requestId: legacyRequestId })
  assert.equal(legacyInsert.status, 200, legacyInsert.body)
  await page.evaluate(async ({ token, id }) => {
    await fetch(`/api/admin/api-keys/${id}`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${token}` },
    })
  }, { token: adminAccessToken, id: legacyKeyCreate.body.id })

  // Token: create with all operations, one-time display, INSERT, rotate,
  // old-token rejection, CRUD with the rotated token, then revoke.
  await navigate('访问 Token', '访问 Token')
  await page.locator('.el-form-item').filter({ hasText: '状态' }).locator('.el-select').click()
  await page.locator('.el-select-dropdown__item').filter({ hasText: /^全部$/ }).click()
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await page.getByRole('button', { name: '创建 Token' }).click()
  const tokenDialog = dialogWithText('创建 Token')
  await field(tokenDialog, '名称').fill(tokenName)
  await tokenDialog.locator('.el-form-item').filter({ hasText: '数据源' }).locator('.el-select').click()
  await page.getByRole('option', { name: new RegExp(dataSourceName) }).first().click()
  for (const operation of ['SELECT', 'UPDATE', 'DELETE']) {
    await tokenDialog.locator('.el-checkbox').filter({ hasText: operation }).click()
  }
  const allowedTableSelect = tokenDialog.locator('.el-form-item').filter({ hasText: '允许表' }).locator('.el-select')
  await allowedTableSelect.click()
  await page.getByRole('option', { name: /BROWSER_T/ }).first().waitFor()
  await page.getByRole('option', { name: /BROWSER_T/ }).first().click()
  await page.keyboard.press('Escape')
  await tokenDialog.getByRole('button', { name: '保存' }).click()
  const rawTokenDialog = dialogWithText('Token 已生成')
  await rawTokenDialog.waitFor()
  const rawToken = await rawTokenDialog.locator('input').first().inputValue()
  assert.ok(rawToken)
  const storageAtToken = await page.evaluate(() => JSON.stringify(localStorage))
  assert.equal(storageAtToken.includes(rawToken), false)
  assert.equal(page.url().includes(rawToken), false)
  await rawTokenDialog.getByRole('button', { name: '关闭' }).click()
  await rawTokenDialog.waitFor({ state: 'hidden' })
  const tokenRow = page.locator('.el-table__row').filter({ hasText: tokenName }).first()
  await tokenRow.waitFor()

  const dataApiRequestId = `browser-data-${suffix}`
  const dataInsert = await page.evaluate(async ({ token, requestId }) => {
    const response = await fetch('/api/v1/data', {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        requestId,
        operation: 'INSERT',
        table: 'BROWSER_T',
        rows: [{ ID: 1, CODE: 'browser', NAME: 'browser' }],
      }),
    })
    return { status: response.status, body: await response.text() }
  }, { token: rawToken, requestId: dataApiRequestId })
  assert.equal(dataInsert.status, 200, dataInsert.body)

  await tokenRow.getByRole('button', { name: '轮换' }).click()
  await confirmMessageBox()
  const rotatedDialog = dialogWithText('Token 已生成')
  await rotatedDialog.waitFor()
  const rotatedToken = await rotatedDialog.locator('input').first().inputValue()
  assert.ok(rotatedToken)
  assert.notEqual(rotatedToken, rawToken)
  const storageAtRotated = await page.evaluate(() => JSON.stringify(localStorage))
  assert.equal(storageAtRotated.includes(rotatedToken), false)
  assert.equal(page.url().includes(rotatedToken), false)
  await rotatedDialog.getByRole('button', { name: '关闭' }).click()
  await rotatedDialog.waitFor({ state: 'hidden' })

  const oldTokenResult = await page.evaluate(async ({ token }) => {
    const response = await fetch('/api/v1/data', {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        operation: 'SELECT',
        table: 'BROWSER_T',
        columns: ['ID'],
        limit: 1,
      }),
    })
    return response.status
  }, { token: rawToken })
  assert.equal(oldTokenResult, 401)

  const crudRequestId = `browser-crud-${suffix}`
  const crud = await page.evaluate(async ({ token, requestId }) => {
    const results = []
    const call = async (body) => {
      const response = await fetch('/api/v1/data', {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${token}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({ requestId, ...body }),
      })
      results.push({ status: response.status, body: await response.text() })
    }
    await call({
      operation: 'INSERT',
      table: 'BROWSER_T',
      rows: [{ ID: 3, CODE: 'rotated', NAME: 'v1' }],
    })
    await call({
      operation: 'SELECT',
      table: 'BROWSER_T',
      columns: ['ID', 'CODE', 'NAME'],
      limit: 10,
    })
    await call({
      operation: 'UPDATE',
      table: 'BROWSER_T',
      values: { NAME: 'updated' },
      where: [{ column: 'ID', op: 'eq', value: 1 }],
    })
    await call({
      operation: 'DELETE',
      table: 'BROWSER_T',
      where: [{ column: 'ID', op: 'eq', value: 3 }],
    })
    return results
  }, { token: rotatedToken, requestId: crudRequestId })
  for (const result of crud) {
    assert.equal(result.status, 200, result.body)
  }

  await tokenRow.getByRole('button', { name: '撤销' }).click()
  await confirmMessageBox()
  await tokenRow.getByText('已撤销').waitFor()
  await shot('11-token-list.png')
  await tokenRow.getByRole('button', { name: '删除', exact: true }).click()
  await confirmMessageBox()
  await page.waitForFunction(name => [...document.querySelectorAll('.el-table__row')].filter(row => row.textContent.includes(name)).length === 1, tokenName)
  await tokenRow.locator('.el-checkbox').click()
  await page.getByRole('button', { name: /批量删除已撤销\s*Token/ }).click()
  await confirmMessageBox()
  await page.waitForFunction(name => ![...document.querySelectorAll('.el-table__row')].some(row => row.textContent.includes(name)), tokenName)
  await shot('11b-token-deleted.png')

  // Settings: invalid value is an error; dynamic save; restart-required hint.
  await navigate('设置中心', '设置中心')
  await page.getByRole('tab', { name: '认证' }).click()
  const authTabPane = page.locator('#pane-认证')
  const maxFailuresRow = authTabPane
    .locator('.el-table__row')
    .filter({ hasText: 'auth.login.max-failures' })
    .first()
  await maxFailuresRow.waitFor()
  await maxFailuresRow.locator('input').fill('0')
  await page.getByRole('button', { name: /保存修改/ }).click()
  await page.locator('.el-message--error').filter({ hasText: '范围为' }).waitFor()
  await maxFailuresRow.locator('input').fill('6')
  await page.getByRole('button', { name: /保存修改/ }).click()
  await page.locator('.el-message--success').last().waitFor()
  await page.getByRole('tab', { name: '并发' }).click()
  const queueRow = page.locator('#pane-并发')
    .locator('.el-table__row')
    .filter({ hasText: 'data.execution.queue-capacity' })
    .first()
  await queueRow.waitFor()
  await queueRow.locator('input').fill('50')
  await page.getByRole('button', { name: /保存修改/ }).click()
  await page.locator('.el-message--success').last().waitFor()
  const updatedQueueRow = page.locator('#pane-并发')
    .locator('.el-table__row')
    .filter({ hasText: 'data.execution.queue-capacity' })
    .first()
  await updatedQueueRow.getByText('待重启').waitFor()
  await waitForMessagesGone()
  await shot('12-settings-pending-restart.png')

  // Runtime: poll with a delayed first request, then a simulated failure;
  // verify no overlapping requests and no polling after leaving the page.
  let runtimeRequests = 0
  let runtimeActive = 0
  let maxRuntimeActive = 0
  let firstRuntimeCompleted
  const firstRuntimePromise = new Promise((resolve) => { firstRuntimeCompleted = resolve })
  await page.route('**/api/admin/runtime', async (route) => {
    runtimeRequests += 1
    runtimeActive += 1
    maxRuntimeActive = Math.max(maxRuntimeActive, runtimeActive)
    try {
      if (runtimeRequests === 1) {
        await delay(6000)
        await route.continue()
        firstRuntimeCompleted()
      } else if (runtimeRequests === 2) {
        await route.fulfill({
          status: 500,
          contentType: 'application/json',
          body: JSON.stringify({ code: 'INTERNAL_ERROR', message: 'simulated runtime failure' }),
        })
      } else {
        await route.continue()
      }
    } finally {
      runtimeActive -= 1
    }
  })
  await navigate('运行状态', '运行状态')
  await firstRuntimePromise
  await page.locator('.last-updated').filter({ hasNotText: '尚未成功刷新' }).waitFor()
  await page.getByText('刷新失败').waitFor()
  const runtimeRequestsAtError = runtimeRequests
  assert.equal(maxRuntimeActive, 1)
  await shot('13-runtime-error.png')
  await page.locator('.main').evaluate((element) => element.scrollTo(0, element.scrollHeight))
  await delay(400)
  await shot('13b-runtime-connection-pools.png')
  await navigate('调用日志', '调用日志')
  await delay(6500)
  assert.equal(runtimeRequests, runtimeRequestsAtError)
  await page.unroute('**/api/admin/runtime')

  // New data call log: filter by requestId and inspect the safe detail.
  const dataPane = page.locator('#pane-data')
  await dataPane.getByLabel('requestId', { exact: true }).fill(dataApiRequestId)
  await dataPane.getByRole('button', { name: '查询' }).click()
  const dataLogRow = dataPane.locator('.el-table__row').filter({ hasText: dataApiRequestId }).first()
  await dataLogRow.waitFor()
  await dataLogRow.getByRole('button', { name: '详情' }).click()
  const dataLogDetail = dialogWithText('调用日志详情')
  await dataLogDetail.waitFor()
  assert.match(await dataLogDetail.textContent(), /排队耗时/)
  assert.match(await dataLogDetail.textContent(), /脱敏错误/)
  await waitForMessagesGone()
  await delay(700)
  await shot('14-log-detail.png')
  await dataLogDetail.locator('.el-dialog__headerbtn').click()

  // Legacy call log: switch tab, filter by requestId, inspect compatibility detail.
  await page.getByRole('tab', { name: '旧 /api/insert' }).click()
  const legacyPane = page.locator('#pane-legacy')
  await legacyPane.getByLabel('requestId', { exact: true }).fill(legacyRequestId)
  await legacyPane.getByRole('button', { name: '查询' }).click()
  const legacyLogRow = legacyPane.locator('.el-table__row').filter({ hasText: legacyRequestId }).first()
  await legacyLogRow.waitFor()
  await legacyLogRow.getByRole('button', { name: '详情' }).click()
  const legacyDetail = dialogWithText('调用日志详情')
  await legacyDetail.waitFor()
  assert.match(await legacyDetail.textContent(), /未记录/)
  await waitForMessagesGone()
  await delay(700)
  await shot('15-legacy-log-detail.png')
  await legacyDetail.locator('.el-dialog__headerbtn').click()

  // Audit query and safe summary.
  await navigate('审计日志', '审计日志')
  await page.getByLabel('动作', { exact: true }).fill('SETTINGS_UPDATE')
  await page.getByRole('button', { name: '查询' }).click()
  const auditRow = page.locator('.el-table__row').filter({ hasText: 'SETTINGS_UPDATE' }).first()
  await auditRow.waitFor()
  await auditRow.getByRole('button', { name: '详情' }).click()
  const auditDetail = dialogWithText('审计详情')
  await auditDetail.waitFor()
  assert.match(await auditDetail.textContent(), /安全摘要/)
  await waitForMessagesGone()
  await delay(700)
  await shot('16-audit-detail.png')
  await auditDetail.locator('.el-dialog__headerbtn').click()

  // Manual cleanup and history.
  await navigate('清理记录', '清理记录')
  await page.getByRole('button', { name: '立即清理' }).click()
  await confirmMessageBox()
  await page.locator('.el-message--success').last().waitFor()
  const cleanupRow = page.locator('.el-table__row').filter({ hasText: 'cleanup_run' }).first()
  await cleanupRow.waitFor()
  await shot('17-cleanup-runs.png')

  // Users: create a USER, then verify refresh restoration was already done for admin.
  await navigate('用户管理', '用户管理')
  await page.getByRole('button', { name: '新增用户' }).click()
  const userDialog = dialogWithText('新增用户')
  await field(userDialog, '用户名').fill(userUsername)
  await field(userDialog, '初始密码').fill(userPassword)
  await userDialog.getByRole('button', { name: '保存' }).click()
  await page.locator('.el-message--success').last().waitFor()
  await page.locator('.el-table__row').filter({ hasText: userUsername }).first().waitFor()
  await shot('18-users.png')

  // Logout admin, then exercise the USER first-login and V1.2 role boundary.
  await page.getByRole('button', { name: '退出登录' }).click()
  await page.waitForURL('**/#/login')
  const userFirst = await login(userUsername, userPassword)
  assert.equal(userFirst.user.mustChangePassword, true)
  await page.waitForURL('**/#/change-password')
  await changePassword(userPassword, userPassword + '!')
  const userLogin = await login(userUsername, userPassword + '!')
  assert.equal(userLogin.user.role, 'USER')
  await page.waitForURL('**/#/me/data-sources')
  const userToken = userLogin.accessToken
  const denied = await page.evaluate(async (token) => {
    const response = await fetch('/api/admin/settings', {
      headers: { Authorization: `Bearer ${token}` },
    })
    return response.status
  }, userToken)
  assert.equal(denied, 403)
  await page.goto(`${baseUrl}/#/datasources`)
  await page.waitForURL('**/#/me/data-sources')
  await shot('19-user-role-boundary.png')
  await page.getByRole('button', { name: '退出登录' }).click()
  await page.waitForURL('**/#/login')

  assert.deepEqual(pageErrors, [])
  console.log('STEP7_BROWSER_OK')
} finally {
  await context.close()
  await browser.close()
}
