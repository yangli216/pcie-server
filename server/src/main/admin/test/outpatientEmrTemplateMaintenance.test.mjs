import assert from 'node:assert/strict'
import { before, after, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import Vue from 'vue'
import { createServer } from 'vite'

let server, outpatientView, http, example
before(async () => {
  server = await createServer({
    root: fileURLToPath(new URL('..', import.meta.url)),
    server: { middlewareMode: true, hmr: false },
    optimizeDeps: { noDiscovery: true }
  })
  outpatientView = (await server.ssrLoadModule('/src/views/OutpatientEmrTemplatePanel.vue')).default
  http = (await server.ssrLoadModule('/src/api/http.js')).default
  example = (await server.ssrLoadModule('/src/utils/outpatientEmrPreview.js')).outpatientPreviewExample
  globalThis.window = { innerHeight: 768, removeEventListener() {} }
})
after(async () => {
  delete globalThis.window
  await server?.close()
})

function setup(t, respond) {
  const vm = new Vue(outpatientView)
  vm.$confirm = t.mock.fn(async () => {})
  vm.$message = { success: t.mock.fn(), error: t.mock.fn() }
  const requests = []
  const previousAdapter = http.defaults.adapter
  http.defaults.adapter = async config => {
    const request = { method: config.method, url: new URL(http.getUri(config), 'http://localhost'),
      body: config.data && JSON.parse(config.data) }
    requests.push(request)
    return { status: 200, config, data: { code: 0, data: respond(request) } }
  }
  t.after(() => {
    http.defaults.adapter = previousAdapter
    vm.$destroy()
  })
  return { vm, requests }
}

const field = { id: '观察/术后+评估', meaning: '原含义', aiSuitable: false, visible: true }
function emptyOutpatientDetail() {
  return { ...example, fieldCount: 0, writableFieldCount: 0, dictionaryFieldCount: 0, mappedFieldCount: 0,
    fields: [], mappingOverrides: [], templateState: 'enabled', revision: 5,
    parseResult: { ...example.parseResult, fields: [] } }
}

test('outpatient deletion sends the observed revision and accepts a template with no remaining fields', async t => {
  const latest = emptyOutpatientDetail()
  const { vm, requests } = setup(t, r => r.method === 'delete' ? latest
    : { current: 1, size: 10, total: 1, records: [latest] })
  vm.mappingVisible = true
  vm.mappingDetail = { id: latest.id, revision: 4, templateState: 'enabled' }
  await vm.removeField(field)
  assert.equal(vm.$confirm.mock.callCount(), 1)
  assert.equal(requests[0].url.pathname, '/admin/api/outpatient-emr/templates/' + latest.id + '/fields')
  assert.equal(requests[0].url.searchParams.get('fieldId'), field.id)
  assert.equal(requests[0].url.searchParams.get('expectedRevision'), '4')
  assert.equal(vm.mappingDetail.revision, 5)
  assert.deepEqual(vm.mappingFields, [])
  assert.equal(vm.$message.error.mock.callCount(), 0)
})

test('outpatient conflicts reload the current detail without replaying the deletion', async t => {
  const latest = emptyOutpatientDetail()
  const { vm, requests } = setup(t, r => {
    if (r.method === 'delete') throw new Error('修订冲突')
    if (r.url.pathname.endsWith('/field-rules')) return latest
    return { current: 1, size: 10, total: 1, records: [latest] }
  })
  vm.mappingVisible = true
  vm.mappingDetail = { id: latest.id, revision: 4, templateState: 'disabled' }
  await vm.removeField(field)
  assert.equal(vm.$message.error.mock.callCount(), 1)
  assert.equal(requests.filter(r => r.method === 'delete').length, 1)
  assert.equal(vm.mappingDetail.revision, 5)
})

test('cancelling confirmation preserves the outpatient field', async t => {
  const { vm, requests } = setup(t, assert.fail)
  vm.mappingDetail = { id: 'SYN', templateState: 'enabled', fields: [field] }
  vm.$confirm = () => Promise.reject('cancel')
  await vm.removeField(field)
  assert.equal(requests.length, 0)
  assert.equal(vm.mappingDetail.fields.length, 1)
  assert.equal(vm.$message.error.mock.callCount(), 0)
})
