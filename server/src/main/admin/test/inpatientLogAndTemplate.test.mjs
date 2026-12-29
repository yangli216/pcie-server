import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import Vue from 'vue'
import { createServer } from 'vite'

let server, logView, templateView, http
before(async () => {
  server = await createServer({
    root: fileURLToPath(new URL('..', import.meta.url)),
    server: { middlewareMode: true, hmr: false, ws: false },
    optimizeDeps: { noDiscovery: true }
  })
  const load = async path => (await server.ssrLoadModule('/src/' + path)).default
  logView = await load('views/InpatientEmrLogView.vue')
  templateView = await load('views/InpatientEmrTemplateView.vue')
  http = await load('api/http.js')
})
after(() => server?.close())

test('omitted and null final values do not turn a generated draft into deletions', () => {
  const vm = new Vue(logView)
  const fields = [{ id: 'a', generatedValue: '甲' }, { id: 'b', generatedValue: '乙', finalValue: null }]
  vm.detail = { snapshot: { fields } }
  assert.equal(vm.visibleFields.length, 2)
  vm.contentTab = 'changes'
  assert.equal(vm.visibleFields.length, 0)
  vm.contentTab = 'final'
  assert.equal(vm.visibleFields.length, 0)
  vm.$destroy()
})

test('final content distinguishes cleared, unchanged, edited and absent fields', () => {
  const vm = new Vue(logView)
  vm.detail = { snapshot: { fields: [
    { id: 'cleared', generatedValue: '甲', finalValue: '' },
    { id: 'unchanged', generatedValue: '乙', finalValue: '乙' },
    { id: 'edited', generatedValue: '丙', finalValue: '丁' },
    { id: 'missing', generatedValue: '戊' }
  ] } }
  vm.contentTab = 'changes'
  assert.deepEqual(vm.visibleFields.map(row => row.id), ['cleared', 'edited'])
  vm.contentTab = 'final'
  assert.deepEqual(vm.visibleFields.map(row => row.finalValue), ['', '乙', '丁'])
  vm.$destroy()
})

test('a new template search starts at page one and ignores the older page response', async t => {
  globalThis.window = { innerHeight: 720, removeEventListener() {} }
  t.after(() => { delete globalThis.window })
  const vm = new Vue(templateView)
  const requests = []
  t.mock.method(http, 'get', (url, { params }) => new Promise(resolve => requests.push({ url, params, resolve })))
  vm.current = 2
  const previous = vm.loadData()
  vm.keyword = 'IP-001'
  vm.sdStatus = '1'
  const current = vm.search()
  assert.equal(requests[0].params.current, 2)
  assert.equal(requests[1].params.current, 1)
  assert.equal(requests[1].params.keyword, 'IP-001')
  assert.equal(requests[1].params.sdStatus, '1')
  requests[1].resolve({ records: [{ id: 'match' }], total: 1 })
  await current
  requests[0].resolve({ records: [], total: 27 })
  await previous
  assert.equal(vm.total, 1)
  assert.equal(vm.records[0].id, 'match')
  assert.equal(vm.loading, false)
  assert.equal(vm.shortHash('abcdef0123456789'), 'abcde…456789')
  vm.$destroy()
})
