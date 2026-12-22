import assert from 'node:assert/strict'
import { before, after, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import Vue from 'vue'
import { createServer } from 'vite'

let server, outpatientView, historyDialog, http, example, historyFieldRow
before(async () => {
  server = await createServer({
    root: fileURLToPath(new URL('..', import.meta.url)),
    server: { middlewareMode: true, hmr: false, ws: false },
    optimizeDeps: { noDiscovery: true }
  })
  outpatientView = (await server.ssrLoadModule('/src/views/OutpatientEmrTemplatePanel.vue')).default
  http = (await server.ssrLoadModule('/src/api/http.js')).default
  historyDialog = (await server.ssrLoadModule('/src/components/outpatient-emr/OutpatientHistoryFieldImport.vue')).default
  const preview = await server.ssrLoadModule('/src/utils/outpatientEmrPreview.js')
  example = preview.outpatientPreviewExample
  historyFieldRow = preview.historyFieldRow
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

const historyLabels = ['类似发病史', '乙肝', '结核', '肺炎史', '哮喘史', '过敏性鼻炎史', '手术史、创伤史', '输血史', '药物过敏史']
function historyRows() {
  const policies = historyLabels.map((label, index) => {
    const id = '有无' + (index + 1)
    return { originalField: { id, name: id, articleTemplateId: 'article-history', articleName: '既往史' },
      effective: { meaning: id + '（既往史）' } }
  })
  const parts = [{ text: '患者以往' }, ...policies.flatMap((policy, i) => [
    { field: policy.originalField }, { text: historyLabels[i] + (i === 8 ? '等。' : '，') }
  ])]
  return policies.map(policy => historyFieldRow(policy, parts))
}

test('each anonymous history control takes its meaning from its own source phrase', () => {
  const rows = historyRows()
  assert.deepEqual(rows.map(row => row.meaning), historyLabels)
  assert.equal(rows[6].after, '手术史、创伤史')
  const anonymous = { originalField: { id: '有无1', name: '有无1' }, effective: { meaning: '有无1（既往史）' } }
  assert.equal(historyFieldRow(anonymous, []).meaning, '')
  assert.equal(historyFieldRow({ ...anonymous, settings: { meaningOverride: '管理员确认的疾病史' } }, []).meaning, '管理员确认的疾病史')
})

function openImport(t, respond) {
  const baseline = { ...emptyOutpatientDetail(), baseline: true, id: 'baseline' }
  const { vm, requests } = setup(t, respond)
  vm.mappingVisible = true
  vm.mappingDetail = baseline
  const dialog = new (Vue.extend(historyDialog))({ propsData: { baseline } })
  t.after(() => dialog.$destroy())
  dialog.$on('saved', next => vm.acceptHistoryImport(next))
  return { vm, dialog, requests }
}

test('chapter import submits selected IDs and reviewed meanings once with both observed revisions', async t => {
  const updated = { ...emptyOutpatientDetail(), id: 'baseline', baseline: true, revision: 6 }
  const source = { ...updated, id: 'history', baseline: false, revision: 17 }
  const rows = historyRows()
  const newFields = rows.map(row => ({ ...example.parseResult.fields[0], id: row.id, name: row.name }))
  updated.parseResult.fields = newFields
  updated.fieldCount = newFields.length
  updated.fields = rows.map((row, index) => ({ originalField: newFields[index], effective: { meaning: row.meaning } }))
  const { vm, dialog, requests } = openImport(t, req => {
    if (req.url.pathname.endsWith('/import-sources')) return [source, { ...source, id: 'another' },
      { ...source, id: 'foreign', idOrg: 'another org' }, { ...source, id: 'wrong', templateId: 'other template' }]
    if (req.method === 'post') return updated
    return { current: 1, size: 10, total: 1, records: [updated] }
  })
  await new Promise(setImmediate)
  assert.deepEqual(dialog.sources.map(item => item.id), ['history', 'another'])
  assert.deepEqual(requests.map(r => r.url.pathname), ['/admin/api/outpatient-emr/templates/baseline/import-sources'])
  dialog.sourceId = source.id
  dialog.source = source
  dialog.rows = rows
  dialog.selectGroup(dialog.groups[0], true)
  rows[1].meaning = ' '
  assert.ok(!dialog.canSave)
  rows[1].meaning = ' 既往是否有乙肝病史 '
  await Promise.all([dialog.submit(), dialog.submit()])
  const writes = requests.filter(r => r.method === 'post')
  assert.equal(writes.length, 1)
  assert.equal(writes[0].url.pathname, '/admin/api/outpatient-emr/templates/baseline/fields/import')
  assert.deepEqual(writes[0].body, { expectedRevision: 5, sourceRevision: 17, sourceSnapshotId: 'history',
    fields: rows.map(row => ({ fieldId: row.id, meaning: row.meaning.trim() })) })
  assert.equal(vm.mappingDetail.revision, 6)
  assert.equal(vm.mappingFields.length, 9)
})

test('failed history import requires rereading the versions and keeps the baseline unchanged', async t => {
  const { dialog, requests, vm } = openImport(t, req => {
    if (req.method === 'post') throw new Error('修订冲突')
    return []
  })
  await new Promise(setImmediate)
  dialog.source = { id: 'history', revision: 8 }
  dialog.rows = historyRows()
  dialog.rows[6].selected = true
  await dialog.submit()
  assert.match(dialog.error, /修订冲突/)
  assert.ok(!dialog.canSave)
  await dialog.submit()
  assert.equal(requests.filter(r => r.method === 'post').length, 1)
  assert.equal(requests.find(r => r.method === 'post').body.fields.length, 1)
  assert.equal(vm.mappingDetail.revision, 5)
  const reload = t.mock.fn()
  dialog.$on('reload', reload)
  dialog.refresh()
  assert.equal(reload.mock.callCount(), 1)
})
