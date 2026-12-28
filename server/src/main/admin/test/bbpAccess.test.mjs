import assert from 'node:assert/strict'
import { after, before, beforeEach, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'

const reviewer = 'EMR_QC_REVIEWER'
const inpatient = 'INPATIENT_QC_REVIEWER'
const analyst = 'ORG_ANALYST'
const user = (...roles) => ({ authProvider: 'BBP', bbpOrgId: 'ORG', roles })
const flush = () => new Promise(resolve => setImmediate(resolve))
let server, access, router, app, login, users, auth, http, pageLoad, navigation, sidebar

before(async () => {
  server = await createServer({
    root: fileURLToPath(new URL('..', import.meta.url)),
    server: { middlewareMode: true, hmr: false, ws: false },
    optimizeDeps: { noDiscovery: true }
  })
  const load = async path => (await server.ssrLoadModule('/src/' + path)).default
  access = await server.ssrLoadModule('/src/utils/access.js')
  auth = await server.ssrLoadModule('/src/utils/auth.js')
  pageLoad = await server.ssrLoadModule('/src/utils/pageLoad.js')
  router = await load('router/index.js')
  app = await load('App.vue')
  navigation = await server.ssrLoadModule('/src/router/navigation.js')
  sidebar = await load('components/layout/AdminSidebar.vue')
  login = await load('views/LoginView.vue')
  users = await load('views/UserView.vue')
  http = await load('api/http.js')
})

beforeEach(t => {
  const values = new Map()
  const originalWindow = globalThis.window
  globalThis.window = {
    localStorage: {
      getItem: key => values.get(key),
      setItem: (key, value) => values.set(key, value),
      removeItem: key => values.delete(key)
    },
    dispatchEvent() {}
  }
  t.after(() => {
    if (originalWindow === undefined) delete globalThis.window
    else globalThis.window = originalWindow
  })
})
after(async () => { await server?.close() })

function shell() {
  const vm = { ...app.data(), ...app.methods, $router: router }
  for (const [key, get] of Object.entries(app.computed)) Object.defineProperty(vm, key, { get })
  return vm
}

test('the BBP login posts credentials without a role and resolves the requested route against the grants', async t => {
  const paths = []
  const vm = {
    ...login.methods, form: { username: 'example', password: 'sample', tenantId: 'T' },
    $route: { query: { redirect: '/inpatient-qc' } },
    $router: { match: path => router.match(path), replace: path => paths.push(path) },
    $message: { success() {} }
  }
  t.mock.method(http, 'post', async (path, body) => {
    assert.equal(path, '/admin/api/auth/bbp/login')
    assert.deepEqual(body, vm.form)
    return { token: 'test-token', user: user(reviewer) }
  })
  await vm.submitBbpLogin()
  assert.deepEqual(auth.getAdminUser().roles, [reviewer])
  vm.$route.query.redirect = '/emr-qc-logs?current=2'
  await vm.completeLogin({ token: 'two', user: user(analyst, reviewer) })
  vm.$route.query.redirect = '/users'
  await vm.completeLogin({ token: 'three', user: user(analyst, reviewer) })
  await vm.completeLogin({ token: 'four', user: user('ORG_ADMIN') })
  vm.$route.query.redirect = '/emr-qc-logs'
  await vm.completeLogin({ token: 'five', user: user(inpatient) })
  vm.$route.query.redirect = '/inpatient-qc'
  await vm.completeLogin({ token: 'six', user: user(reviewer, inpatient) })
  assert.deepEqual(paths, ['/emr-qc', '/emr-qc-logs?current=2', '/analytics', '/users', '/inpatient-qc', '/inpatient-qc'])
})

test('menus, landing tabs and probes respect outpatient-only, combined, administrator and local access', async t => {
  const vm = shell()
  const calls = []
  const menus = () => vm.visibleMenuItems.flatMap(item => item.children || [item]).map(item => item.path)
  t.mock.method(http, 'get', async path => { calls.push(path); return { enabled: true } })
  const signIn = async (token, identity) => {
    calls.length = 0
    auth.setAdminAuth({ token, user: identity })
    vm.syncAuthState()
    vm.$route = router.match(vm.landingPath)
    vm.addVisitedTag()
    await flush()
    assert.deepEqual(vm.visitedTags.map(tag => tag.path), [vm.landingPath])
    assert.equal(vm.visitedTags[0].pinned, true)
  }
  await signIn('admin', user('ORG_ADMIN', reviewer))
  assert.equal(calls.length, 2)
  assert.ok(menus().includes('/inpatient-qc'))
  await signIn('reviewer', user(reviewer))
  assert.deepEqual(calls, ['/admin/api/emr-qc/session'])
  assert.deepEqual(menus(), ['/emr-qc', '/emr-qc-logs'])
  assert.equal(vm.landingPath, '/emr-qc')
  assert.equal(vm.visitedTags[0].title, '门诊病历质控')
  assert.equal(access.resolveAdminRouteRedirect(router.match('/inpatient-qc-logs'), vm.currentUser), '/emr-qc')
  await signIn('inpatient', user(inpatient))
  assert.deepEqual(calls, ['/admin/api/emr-qc/inpatient/session'])
  assert.deepEqual(menus(), ['/inpatient-qc', '/inpatient-qc-logs'])
  assert.equal(vm.landingPath, '/inpatient-qc')
  assert.equal(access.resolveAdminRouteRedirect(router.match('/emr-qc-logs'), vm.currentUser), '/inpatient-qc')
  assert.equal(vm.visitedTags[0].title, '住院病历质控')
  await signIn('both', user(inpatient, reviewer))
  assert.deepEqual(calls, ['/admin/api/emr-qc/inpatient/session', '/admin/api/emr-qc/session'])
  assert.deepEqual(menus(), ['/emr-qc', '/inpatient-qc', '/emr-qc-logs', '/inpatient-qc-logs'])
  assert.equal(vm.landingPath, '/emr-qc')
  assert.equal(access.resolveAdminRouteRedirect(router.match('/users'), vm.currentUser), '/emr-qc')
  await signIn('all', user(inpatient, analyst, reviewer))
  assert.equal(vm.landingPath, '/analytics')
  assert.deepEqual(menus(), ['/analytics', '/function-usage', '/user-activity', '/emr-qc', '/inpatient-qc', '/emr-qc-logs', '/inpatient-qc-logs'])
  await signIn('combined', user(analyst, reviewer))
  assert.deepEqual(calls, ['/admin/api/emr-qc/session'])
  assert.deepEqual(menus(), ['/analytics', '/function-usage', '/user-activity', '/emr-qc', '/emr-qc-logs'])
  assert.equal(vm.landingPath, '/analytics')
  for (const path of ['/users', '/inpatient-qc', '/ai-user-permissions', '/configs']) {
    assert.equal(access.resolveAdminRouteRedirect(router.match(path), vm.currentUser), '/analytics')
  }
  await signIn('stats', user(analyst))
  assert.deepEqual(menus(), ['/analytics', '/function-usage', '/user-activity'])
  assert.deepEqual(calls, [])
  await signIn('local', { ...user('SYSTEM_ADMIN'), authProvider: 'LOCAL' })
  assert.deepEqual(calls, [])
  assert.ok(!menus().some(path => path.includes('qc') || path === '/ai-user-permissions'))
})

test('a delayed response from another login never enables a disabled QC menu', async t => {
  const vm = shell()
  let finish
  t.mock.method(http, 'get', () => auth.getAdminToken() === 'old'
    ? new Promise(resolve => { finish = resolve }) : Promise.resolve({ enabled: false }))
  for (const token of ['old', 'new']) {
    auth.setAdminAuth({ token, user: user(reviewer) })
    vm.syncAuthState()
  }
  finish({ enabled: true })
  await flush()
  assert.equal(vm.outpatientQcEnabled, false)
  assert.deepEqual(vm.visibleMenuItems, [])
})

test('the user page grants and revokes the selected role only in the confirmed login and scope', async t => {
  auth.setAdminAuth({ token: 'admin', user: user('SYSTEM_ADMIN') })
  const vm = {
    ...users.data(), ...users.methods, filters: { idOrg: 'ORG' }, accessRoleCode: reviewer,
    accessManageAvailable: true, $confirm: async () => {}, $set: (o, k, v) => { o[k] = v },
    $delete: (o, k) => { delete o[k] }, $message: { success() {} }, loadData: async () => {}
  }
  vm.accessRoleLabel = users.computed.accessRoleLabel.call(vm)
  assert.equal(vm.accessRoleLabel, '门诊病历质控员')
  const calls = []
  t.mock.method(http, 'put', async (url, body) => calls.push([url, body]))
  const row = { idUser: 'BBP/1', idOrg: 'ORG', naUser: '模拟用户' }
  for (const enabled of [true, false]) {
    vm.toggleBbpAdminAccess({ ...row, adminAccessEnabled: !enabled })
    await flush()
    assert.deepEqual(calls.at(-1), ['/admin/api/bbp/admin-access/BBP%2F1', { orgId: 'ORG', roleCode: reviewer, enabled }])
  }
  vm.accessRoleCode = inpatient
  vm.accessRoleLabel = users.computed.accessRoleLabel.call(vm)
  assert.equal(vm.accessRoleLabel, '住院病历质控员')
  for (const enabled of [true, false]) {
    vm.toggleBbpAdminAccess({ ...row, adminAccessEnabled: !enabled })
    await flush()
    assert.deepEqual(calls.at(-1), ['/admin/api/bbp/admin-access/BBP%2F1', { orgId: 'ORG', roleCode: inpatient, enabled }])
  }
  vm.toggleBbpAdminAccess(row)
  vm.accessRoleCode = reviewer
  await flush()
  vm.toggleBbpAdminAccess(row)
  vm.filters.idOrg = 'OTHER'
  await flush()
  vm.filters.idOrg = 'ORG'
  vm.toggleBbpAdminAccess(row)
  auth.clearAdminAuth()
  await flush()
  assert.equal(calls.length, 4)
})

test('only an explicit local administrator switch changes the BBP endpoint and clears credentials', async t => {
  const sent = []
  const vm = {
    ...login.data(), ...login.methods, ready: true,
    capabilities: { mode: 'bbp', tenantId: 'T' },
    $refs: { formRef: { clearValidate() {}, validate: fn => fn(true) } },
    completeLogin: async () => {}, $message: { error() {} }
  }
  for (const [key, get] of Object.entries(login.computed)) Object.defineProperty(vm, key, { get })
  t.mock.method(http, 'post', async (path, body) => {
    sent.push({ path, body })
    if (path.endsWith('/bbp/login')) throw new Error('test failure')
    return { token: 'test' }
  })
  Object.assign(vm.form, { username: 'bbp-test', password: 'sample', tenantId: 'T' })
  vm.switchLogin(true)
  assert.equal(vm.bbpMode, true)
  vm.capabilities.localAdminEnabled = true
  assert.equal(vm.loginLabel, '使用 BBP 登录')
  vm.switchLogin(false)
  assert.equal(vm.form.username, 'bbp-test')
  vm.submitForm()
  vm.switchLogin(true)
  assert.equal(vm.bbpMode, true)
  await new Promise(resolve => setImmediate(resolve))
  assert.deepEqual(sent.map(x => x.path), ['/admin/api/auth/bbp/login'])
  vm.switchLogin(true)
  assert.equal(vm.bbpMode, false)
  assert.equal(vm.loginLabel, '使用本地管理员登录')
  assert.deepEqual(vm.form, { username: '', password: '', tenantId: 'T' })
  Object.assign(vm.form, { username: 'operator', password: 'local-test' })
  vm.submitForm()
  await new Promise(resolve => setImmediate(resolve))
  assert.deepEqual(sent[1], { path: '/admin/api/auth/login', body: { username: 'operator', password: 'local-test' } })
  vm.switchLogin(false)
  assert.equal(vm.bbpMode, true)
  assert.equal(vm.form.password, '')
  vm.capabilities.mode = 'local'
  assert.equal(vm.canSwitchLogin, false)
})

function setupRecovery(route, href) {
  const reloads = [], notices = [], history = []
  let fail, navigated
  window.location = { href, replace: url => reloads.push(url) }
  window.history = { state: { key: 'test' }, replaceState: (...args) => history.push(args) }
  window.addEventListener = (type, fn) => {
    assert.equal(type, 'vite:preloadError')
    fail = payload => fn({ payload })
  }
  pageLoad.installPageRecovery({
    currentRoute: route,
    afterEach: fn => { navigated = fn }
  }, text => notices.push(text))
  return { fail, navigated, reloads, notices, history }
}

test('an obsolete chunk after authentication reloads the entry once without a second login or a success toast', async t => {
  const route = router.match('/login?redirect=%2Fusers')
  const recovery = setupRecovery(route, 'https://example.test/admin/?v=old#/login?redirect=%2Fusers')
  const error = new TypeError('Failed to fetch dynamically imported module')
  let requests = 0
  t.mock.method(http, 'post', async () => {
    requests++
    return { token: 'synthetic', user: user(reviewer, inpatient) }
  })
  const vm = {
    ...login.methods, form: { username: 'synthetic', password: 'sample' },
    $route: route, $message: { success: () => assert.fail('navigation failed') },
    $router: { match: path => router.match(path), replace: async path => {
      assert.equal(path, '/emr-qc')
      recovery.fail(error)
      recovery.fail(new Error('CSS'))
      throw error
    } }
  }
  await vm.submitBbpLogin()
  assert.equal(requests, 1)
  assert.equal(auth.getAdminToken(), 'synthetic')
  assert.deepEqual(recovery.reloads, ['https://example.test/admin/?v=old&_pcie_reload=1#/login?redirect=%2Fusers'])
  assert.deepEqual(recovery.notices, [])
  assert.equal(pageLoad.isPreloadFailure(new Error('unrelated failure')), false)
})

test('initial page loads retry once and successful routing removes only the retry parameter', () => {
  const route = { matched: [] }
  const href = 'https://example.test/admin/index.html?lang=zh#/inpatient-qc'
  const first = setupRecovery(route, href)
  first.fail(new Error('old CSS'))
  const second = setupRecovery(route, first.reloads[0])
  second.fail(new Error('still missing'))
  assert.deepEqual(second.reloads, [])
  assert.match(second.notices[0], /刷新/)
  second.navigated()
  assert.deepEqual(second.history, [[{ key: 'test' }, '', href]])
})

test('a stale chunk never reloads a working view with potentially unsaved content', () => {
  const recovery = setupRecovery(router.match('/emr-qc'), 'https://example.test/admin/#/emr-qc')
  recovery.fail(new Error('unavailable module'))
  assert.deepEqual(recovery.reloads, [])
  assert.match(recovery.notices[0], /保存/)
})

test('menu, route titles and workbench layout agree and each page appears once', () => {
  const pages = navigation.adminMenu.flatMap(item => item.children || [item])
  assert.deepEqual(navigation.adminMenu.slice(1).map(item => item.label),
    ['统计分析', '临床业务', 'AI 配置', '日志审计', '系统运维', '基础管理'])
  const routes = router.options.routes.filter(route => route.component &&
    !['/login', '/standard-function-usage'].includes(route.path))
  assert.deepEqual(pages.map(page => page.path).sort(), routes.map(route => route.path).sort())
  for (const page of pages) {
    const route = router.match(page.path)
    assert.equal(route.meta.title, page.label)
    assert.equal(Boolean(route.meta.containedLayout), ['/emr-qc', '/inpatient-qc'].includes(page.path))
  }
  assert.equal(router.match('/emr-qc-logs').meta.title, 'AI 门诊病历质控日志')
  assert.equal(router.match('/inpatient-qc-logs').meta.title, 'AI 住院病历质控日志')
})

test('the active group opens after the session probe, with independent clinical and log access', async t => {
  const vm = shell()
  t.mock.method(http, 'get', async path => ({ enabled: path.includes('/inpatient/') }))
  auth.setAdminAuth({ token: 'combined', user: user(inpatient, reviewer) })
  vm.syncAuthState()
  assert.deepEqual(vm.visibleMenuItems, [])
  await flush()
  const items = vm.visibleMenuItems
  assert.deepEqual(items.map(item => [item.id, item.children.map(page => page.path)]),
    [['clinical', ['/inpatient-qc']], ['audit', ['/inpatient-qc-logs']]])
  const nav = { ...sidebar.data(), ...sidebar.methods, menuItems: [], $route: router.match('/inpatient-qc') }
  Object.defineProperty(nav, 'currentGroupId', { get: sidebar.computed.currentGroupId })
  nav.menuItems = items
  nav[sidebar.watch.menuItems.handler]()
  assert.deepEqual(nav.expandedGroupIds, ['clinical'])
  nav.toggleGroup('clinical')
  nav.$route = router.match('/inpatient-qc-logs')
  nav[sidebar.watch['$route.path'].handler]()
  assert.deepEqual(nav.expandedGroupIds, ['audit'])
})
