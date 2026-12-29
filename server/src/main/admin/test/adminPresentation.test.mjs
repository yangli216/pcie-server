import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'
import Vue from 'vue'

let server, layout, tabs, metric, topbar

before(async () => {
  server = await createServer({
    root: fileURLToPath(new URL('..', import.meta.url)),
    server: { middlewareMode: true, hmr: false, ws: false },
    optimizeDeps: { noDiscovery: true }
  })
  const load = async name => (await server.ssrLoadModule('/src/components/' + name + '.vue')).default
  layout = await load('layout/AdminLayout')
  topbar = await load('layout/AdminTopbar')
  tabs = await load('layout/AdminTabBar')
  metric = await load('ui/MetricCard')
})

after(() => server?.close())

test('metric grouping preserves decimal precision, units and preformatted values', () => {
  const display = value => metric.computed.displayValue.call({ value })
  assert.equal(display(186432), '186,432')
  assert.equal(display(0), '0')
  for (const value of [12.34567, '71.00%', '1,000', '0234', '5000 ms', Number.MAX_SAFE_INTEGER + 1]) {
    assert.equal(display(value), value)
  }
})

test('desktop sidebar reflows charts only after the new column width is applied', t => {
  const original = globalThis.window
  t.after(() => {
    if (original === undefined) delete globalThis.window
    else globalThis.window = original
  })
  const calls = []
  globalThis.window = { dispatchEvent: event => calls.push(event.type) }
  const vm = { sidebarCollapsed: false, $nextTick: cb => { vm.flush = cb } }
  for (const collapsed of [true, false]) {
    layout.methods.toggleSidebar.call(vm)
    assert.equal(vm.sidebarCollapsed, collapsed)
    assert.deepEqual(calls, [])
    vm.flush()
    assert.equal(calls.pop(), 'resize')
  }
})

test('closing a tab focuses the remaining active page without following the link', () => {
  const events = []
  const active = { focus: () => events.push('focus') }
  const vm = {
    visitedTags: [{ path: '/overview', pinned: true }, { path: '/regions' }],
    $el: { querySelector: () => active, querySelectorAll: () => [] },
    $emit: (action, path) => events.push([action, path]),
    $nextTick: cb => { vm.flush = cb }
  }
  tabs.methods.closeTab.call(vm, '/regions')
  assert.deepEqual(events, [['close-tag', '/regions']])
  vm.flush()
  assert.equal(events.at(-1), 'focus')
})

test('only metrics with definitions offer a tooltip and interactive cards keep one tab stop', () => {
  const label = '诊断符合率'
  const desc = '符合数占已审核数的比例'
  const renderLabel = props => {
    const vm = new Vue({ ...metric, propsData: { label, ...props } })
    const tag = vm._render().children[0].children[0]
    vm.$destroy()
    return tag
  }

  assert.equal(renderLabel({}).text, label)
  const definition = renderLabel({ desc })
  assert.equal(definition.tag, 'el-tooltip')
  assert.equal(definition.data.attrs.tabindex, 0)
  assert.equal(definition.data.attrs.content, desc)
  assert.equal(definition.children[0].data.attrs['aria-label'], label + '，' + desc)
  assert.equal(renderLabel({ desc, clickable: true }).data.attrs.tabindex, -1)
})

test('account menu wraps keyboard selection and leaves Escape to a child dialog once closed', async () => {
  const focus = []
  const buttons = ['password', 'logout'].map(name => ({ focus: () => focus.push(name) }))
  const vm = new Vue(topbar)
  vm.$refs.accountButton = { focus: () => focus.push('trigger') }
  vm.$refs.accountItems = { querySelectorAll: () => buttons }
  vm.focusMenuItem(-1)
  await vm.$nextTick()
  assert.equal(vm.menuOpen, true)
  assert.deepEqual(focus, ['logout'])
  let consumed = 0
  const esc = { stopPropagation() { consumed++ }, preventDefault() {} }
  vm.onEscape(esc)
  assert.equal(vm.menuOpen, false)
  assert.deepEqual(focus, ['logout', 'trigger'])
  vm.onEscape(esc)
  assert.equal(consumed, 1)
  vm.$destroy()
})

for (const [view, key, visible, field] of [
  ['PatientMemoryView', 'memoryId', 'detailVisible', 'detail'],
  ['FeedbackView', 'feedbackId', 'detailDialogVisible', 'detailData']
]) {
  test(view + ' keeps the current record when a previous detail request settles late', async t => {
    const component = (await server.ssrLoadModule('/src/views/' + view + '.vue')).default
    const http = (await server.ssrLoadModule('/src/api/http.js')).default
    const requests = []
    t.mock.method(http, 'get', () => new Promise((resolve, reject) => requests.push({ resolve, reject })))
    const vm = new (Vue.extend(component))()
    const first = vm.openDetail({ [key]: 'A' })
    vm[visible] = false
    const second = vm.openDetail({ [key]: 'B' })
    requests[1].resolve({ record: 'B' })
    await second
    requests[0].resolve({ record: 'A' })
    await first
    assert.equal(vm[field].record, 'B')

    const third = vm.openDetail({ [key]: 'C' })
    assert.equal(vm[field]?.record, undefined)
    vm[visible] = false
    const fourth = vm.openDetail({ [key]: 'D' })
    requests[2].reject(new Error('stale'))
    await third
    assert.ok(vm[visible] && vm.detailLoading)
    requests[3].resolve({ record: 'D' })
    await fourth
    assert.equal(vm[field].record, 'D')
    vm.$destroy()
  })
}

test('log details omit only empty viewers and preserve summaries, falsy values and unparsed text', async () => {
  const component = (await server.ssrLoadModule('/src/views/LogView.vue')).default
  const vm = new (Vue.extend(component))()
  const sections = payloadJson => vm.buildPayloadDetailSections({ payloadJson })
  assert.deepEqual(sections(null).map(item => item.available), [false, false, false])
  const [request, response] = sections('{"requestPayload":0,"details":{"responseSummary":false}}')
  assert.ok(request.available && response.available)
  assert.equal(request.value, 0)
  assert.equal(response.value, false)
  assert.match(response.status, /摘要/)
  const raw = sections('{incomplete')[2]
  assert.equal(raw.available, true)
  assert.equal(raw.rawValue, '{incomplete')
  vm.$destroy()
})
