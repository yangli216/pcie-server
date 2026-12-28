import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import vm from 'node:vm'
import Vue from 'vue'
import * as compiler from 'vue/compiler-sfc'
import { qcLogQuery, orgKey, defaultQcLogFilters } from '../src/utils/emrQcLogs.js'
import * as queryHelpers from '../src/utils/emrQcQuery.js'

const filters = () => ({ ...defaultQcLogFilters(), dates: ['2026-11-01', '2026-11-10'] })
test('date and score validation accepts inclusive limits and rejects invalid ranges', () => {
  assert.deepEqual(qcLogQuery({ ...filters(), scoreMin: '0', scoreMax: '100' }), { dateFrom: '2026-11-01', dateTo: '2026-11-10', scoreMin: 0, scoreMax: 100, idRegion: undefined, idOrg: undefined, hisOrgId: undefined, patientName: undefined, qcStatus: 'all' })
  for (const dates of [[], ['2026-11-10', '2026-11-01'], ['2026-02-29', '2026-03-01'], ['2025-01-01', '2026-01-02']]) assert.throws(() => qcLogQuery({ ...filters(), dates }))
  for (const [scoreMin, scoreMax] of [['81', '80'], ['-1', '100'], ['80.5', '100'], ['', '101'], ['invalid', '']]) assert.throws(() => qcLogQuery({ ...filters(), scoreMin, scoreMax }))
})
test('institution selections preserve both organization keys and fail closed if options disappear', () => {
  const org = { idOrg: 'O', hisOrgId: 'H' }
  const query = qcLogQuery({ ...filters(), orgKey: orgKey(org), idRegion: 'R' }, [org])
  assert.equal(query.idOrg, 'O'); assert.equal(query.hisOrgId, 'H'); assert.equal(query.idRegion, 'R')
  assert.throws(() => qcLogQuery({ ...filters(), orgKey: orgKey(org) }, []))
})
const source = await readFile(new URL('../src/views/EmrQcLogView.vue', import.meta.url), 'utf8')
const descriptor = compiler.parse({ source, filename: 'EmrQcLogView.vue' })
const deferred = () => { let resolve, reject; const promise = new Promise((r, j) => { resolve = r; reject = j }); return { promise, resolve, reject } }
function component(fetchQcLogs) {
  const options = vm.runInNewContext(descriptor.script.content.replace(/^import .+$/gm, '').replace('export default', 'result ='), {
    qcLogQuery, orgKey, defaultQcLogFilters, fetchQcLogs, fetchQcLogOptions: async () => [], formatDateTime: value => value,
    AdminFilterBar: {}, AdminPagination: {}, StatusPill: {}, EmrQcView: {}, result: undefined
  })
  const instance = new Vue({ ...options, mounted: undefined }); instance.$message = { warning() {} }; return instance
}
test('late success and failure cannot overwrite a newer query; failures clear rows and total; retry works', async () => {
  const first = deferred(), second = deferred(), failure = deferred()
  const queue = [first, second, failure]; let calls = 0
  const instance = component(() => queue[calls++].promise)
  const p1 = instance.loadData(); const p2 = instance.loadData()
  second.resolve({ records: [{ idQcRecord: 'new' }], total: 1 }); await p2
  first.resolve({ records: [{ idQcRecord: 'old' }], total: 90 }); await p1
  assert.equal(instance.records[0].idQcRecord, 'new'); assert.equal(instance.total, 1)
  const failed = instance.loadData(); assert.equal(instance.records.length, 0); assert.equal(instance.total, 0)
  failure.reject(new Error('模拟失败')); await failed; assert.match(instance.listError, /模拟失败/)
  queue.push({ promise: Promise.resolve({ records: [], total: 0 }) }); await instance.loadData()
  assert.equal(instance.listError, ''); assert.equal(instance.records.length, 0); assert.equal(instance.total, 0)
  const stale = deferred(), current = deferred(); queue.push(stale, current)
  const oldRequest = instance.loadData(); const newRequest = instance.loadData()
  current.resolve({ records: [{ idQcRecord: 'latest' }], total: 1 }); await newRequest
  stale.reject(new Error('过期失败')); await oldRequest
  assert.equal(instance.listError, ''); assert.equal(instance.records[0].idQcRecord, 'latest')
  instance.$destroy()
})
test('invalid filters make no request and pagination uses applied filters', async () => {
  const calls = []; const instance = component(async params => { calls.push(params); return { records: [], total: 0 } })
  instance.filters = { ...filters(), scoreMin: '101' }; instance.search(); assert.equal(calls.length, 0)
  instance.filters = { ...filters(), scoreMin: '80' }; await instance.search()
  instance.filters.scoreMin = '90'; instance.current = 2; instance.size = 20; await instance.loadData()
  assert.equal(calls[1].scoreMin, 80); assert.equal(calls[1].current, 2); assert.equal(calls[1].size, 20)
  instance.$destroy()
})
test('log mode uses the existing detail, hides write controls and never initializes clinical tasks', async () => {
  const clinical = await readFile(new URL('../src/views/EmrQcView.vue', import.meta.url), 'utf8')
  const script = compiler.parse({ source: clinical, filename: 'EmrQcView.vue' }).script.content
  const options = vm.runInNewContext(script.replace(/import '[^']+\.css'\n/g, '').replace(/import[\s\S]*?from ['"][^'"]+['"]\n/g, '').replace('export default', 'result ='), {
    ...queryHelpers,
    formatDateTime: value => value,
    AdminFilterBar: {}, AdminPagination: {}, ChartPanel: {}, StatusPill: {}, TimeRangeFilter: {}, EmrQcResultPanel: {}, result: undefined
  })
  const called = []
  const instance = { auditRecordId: 'Q1', loadDetail: id => called.push(id), loadSession: () => assert.fail('clinical session started'), $emit: name => called.push(name), detailSequence: 0, $refs: {} }
  // The component hook registers resize only; invoke using the VM's window surface below.
  const context = { ...instance }
  const hook = options.mounted.toString()
  vm.runInNewContext(`(${hook.replace(/^mounted\(/, 'function(')}).call(context)`, { context, window: { addEventListener() {} } })
  assert.equal(called[0], 'Q1')
  await options.methods.closeDetail.call(instance); assert.equal(called[1], 'close')
  for (const method of ['analyzeDetail', 'analyzeRow', 'saveReview', 'createBatchTask']) await options.methods[method].call(instance)
  assert.ok(clinical.includes('v-if="!auditRecordId" class="emr-qc-page__bar-actions"'))
  assert.ok(source.includes(':audit-record-id="detailId"'))
  assert.ok(!source.includes('createTask('))
})
