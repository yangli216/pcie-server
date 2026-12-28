import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import Vue from 'vue/dist/vue.common.js'
import { compileTemplate, parse } from 'vue/compiler-sfc'
import * as queryHelpers from '../src/utils/emrQcQuery.js'

// Run the real page methods and compiled table slots with synthetic API data.
// There is no DOM, PHIS connection, patient data or real model in this suite.
const source = await readFile(new URL('../src/views/EmrQcView.vue', import.meta.url), 'utf8')
const parsed = parse({ source, filename: 'EmrQcView.vue' })
const compiledTemplate = compileTemplate({ source: parsed.template.content, filename: 'EmrQcView.vue' })
assert.deepEqual(compiledTemplate.errors, [])
const compiled = new Function(`${compiledTemplate.code}; return { render, staticRenderFns }`)()
const imports = {}
const script = parsed.script.content.replace(/import '[^']+\.css'\n/g, '').replace(/import\s+([\s\S]*?)\s+from\s+['"][^'"]+['"]\s*/g, (_, bindings) => {
  for (const name of bindings.replace(/[{}]/g, '').split(',').map(value => value.trim()).filter(Boolean)) {
    imports[name] = () => {}
  }
  return ''
}).replace('export default', 'return')
const range = { dateFrom: '2026-11-29', dateTo: '2026-11-30' }
const rows = [
  { idMedrecdoc: 'analyzed', qcStatus: 'analyzed', resultSource: 'ai', score: 91, findingCount: 2, highSeverityCount: 1, analyzedAt: '2026-11-29T10:00:00' },
  { idMedrecdoc: 'pending', qcStatus: 'pending', score: null, findingCount: null, highSeverityCount: null },
  { idMedrecdoc: 'proxy', qcStatus: 'analyzed', resultSource: 'proxy_refill', proxyRefill: true, score: 100, findingCount: 0, highSeverityCount: 0 },
  { idMedrecdoc: 'snapshot', qcStatus: 'analyzed', snapshot: true, score: 85, findingCount: 3 },
  { idMedrecdoc: 'stale', qcStatus: 'stale', stale: true, score: 80, findingCount: 4 },
  { idMedrecdoc: 'old-proxy', qcStatus: 'stale', stale: true, resultSource: 'proxy_refill', proxyRefill: true, score: 100, findingCount: 0 },
  { idMedrecdoc: 'snapshot-proxy', qcStatus: 'analyzed', snapshot: true, resultSource: 'proxy_refill', proxyRefill: true, score: 100, findingCount: 0 },
  { idMedrecdoc: 'manual', qcStatus: 'analyzed', resultSource: 'manual', score: 95, findingCount: 1 }
].map(row => ({ recordStatus: 'completed', updateTime: '2026-11-29T09:00:00', ...row }))

function view(api = {}, props = {}) {
  const calls = []
  const deps = { ...imports, ...queryHelpers,
    fetchSession: async () => ({ available: true, ruleVersion: 'emr-qc-rules-v12' }),
    fetchDoctors: async () => [], fetchLatestTask: async () => null,
    fetchRecords: async params => {
      calls.push({ ...params })
      return { records: structuredClone(rows), total: 24, current: params.current, size: params.size }
    },
    createTask: () => assert.fail('read-only navigation must not create QC tasks'),
    analyzeRecord: () => assert.fail('read-only navigation must not analyze records'),
    ...api
  }
  const options = new Function(...Object.keys(deps), script)(...Object.values(deps))
  // Compile with Vue's render helpers, while keeping UI components as plain VNodes.
  const vm = new Vue({ ...options, components: {}, mounted: undefined, beforeDestroy: undefined,
    propsData: props,
    render: compiled.render, staticRenderFns: compiled.staticRenderFns })
  vm.resolveRange = () => ({ ...range })
  vm.$message = { error: message => assert.fail(message), warning: message => assert.fail(message) }
  return { vm, calls }
}

function walk(node, predicate) {
  if (predicate(node)) return node
  for (const child of node.children || []) {
    const found = walk(child, predicate)
    if (found) return found
  }
}

function text(nodes) {
  return nodes.flat(Infinity).map(node => (node.text || '') + text(node.children || [])).join('').replace(/\s+/g, ' ').trim()
}

function cells(vm, row) {
  const page = vm._render()
  const slot = label => walk(page, node => node.tag === 'el-table-column' && node.data.attrs.label === label)
    .data.scopedSlots.default({ row })
  const pill = slot('质控状态').find(node => node.tag === 'status-pill')
  return { status: pill.data.attrs.label, score: text(slot('总分')), findings: text(slot('问题')) }
}

function assertPage(vm) {
  assert.deepEqual(JSON.parse(JSON.stringify(vm.records)), rows)
  assert.deepEqual(cells(vm, vm.records[0]), { status: '已质控', score: '91', findings: '2 · 重点 1' })
  assert.deepEqual(cells(vm, vm.records[1]), { status: '待质控', score: '--', findings: '--' })
  assert.deepEqual(cells(vm, vm.records[2]), { status: '代配药 · 免质控', score: '100', findings: '0' })
  assert.equal(cells(vm, vm.records[3]).status, '待核验')
  assert.equal(cells(vm, vm.records[4]).status, '结果过期')
  assert.equal(cells(vm, vm.records[5]).status, '上次代配药（待重新核验）')
  assert.equal(cells(vm, vm.records[6]).status, '上次代配药（待重新核验）')
  assert.equal(cells(vm, vm.records[7]).score, '95人')
}

test('REQ169 entry preserves server state, displayed scores and special row identities', async () => {
  const { vm, calls } = view()
  await vm.loadSession()
  assert.equal(calls.length, 1)
  assertPage(vm)
})

test('REQ169 search, actual pagination handler and reset preserve the same projections', async () => {
  const { vm, calls } = view()
  await vm.loadSession()
  // search/reset intentionally do not return loadData's promise; capture it to await completion.
  const load = vm.loadData
  let pending
  vm.loadData = (...args) => (pending = load(...args))
  vm.patientName = ' 合成患者 '
  vm.doctorUserId = 'synthetic-doctor'
  vm.recordStatus = 'draft'
  vm.search()
  await pending
  assert.equal(calls.at(-1).patientName, '合成患者')
  assert.equal(calls.at(-1).recordStatus, 'draft')
  assertPage(vm)
  vm.current = 2
  const page = vm._render()
  const pagination = walk(page, node => node.tag === 'admin-pagination')
  pagination.data.on.change()
  await pending
  assert.equal(calls.at(-1).current, 2)
  assertPage(vm)
  vm.reset()
  await pending
  assert.equal(calls.at(-1).current, 1)
  assert.equal(calls.at(-1).patientName, undefined)
  assert.equal(calls.at(-1).doctorUserId, undefined)
  assert.equal(calls.at(-1).recordStatus, 'all')
  assert.equal(calls.length, 4)
  assertPage(vm)
})

test('REQ169 opening a server-analyzed row without queryState displays its existing detail result', async () => {
  const qc = { score: 91, findingCount: 2, findings: [], dimensions: [], resultSource: 'ai', ruleVersion: 'emr-qc-rules-v12' }
  const detail = { record: rows[0], qc, sections: [], htmlPreview: '' }
  const { vm } = view({ fetchDetail: async id => {
    assert.equal(id, 'analyzed')
    return detail
  } })
  await vm.loadSession()
  await vm.openDetail('analyzed')
  assert.equal(vm.detail.qc, qc)
  assert.equal(vm.detailQueryError, '')
  const rendered = vm._render()
  assert.doesNotMatch(text([rendered]), /本次查询尚未取得质控结果/)
  const panel = walk(rendered, node => node.tag === 'emr-qc-result-panel')
  assert.equal(panel.data.attrs.qc, qc)
})

test('REQ169 stale and snapshot detail results retain their original verification semantics', async () => {
  for (const staleReason of ['content_changed', 'record_updated', 'snapshot_unverified']) {
    const detail = { record: { ...rows[4], stale: true }, qc: { score: 80, stale: true, staleReason }, sections: [], htmlPreview: '' }
    const { vm } = view({ fetchDetail: async () => detail })
    await vm.openDetail('stale')
    assert.equal(vm.detail.qc.stale, true)
    assert.equal(vm.detail.qc.staleReason, staleReason)
    assert.equal(vm.detail.qc.score, 80)
  }
})

test('REQ50 merged log detail renders proxy results read-only without clinical requests or writes', async () => {
  const qc = { score: 100, findingCount: 0, resultSource: 'proxy_refill', proxyRefill: true,
    stale: true, staleReason: 'snapshot_unverified', ruleVersion: 'emr-qc-rules-v13' }
  const { vm, calls } = view({
    fetchDetail: () => assert.fail('log detail must not use the clinical endpoint'),
    fetchQcLogDetail: async id => {
      assert.equal(id, 'audit-record')
      return { record: rows[2], qc, sections: [], htmlPreview: '' }
    },
    reviewRecord: () => assert.fail('log detail must not save a review')
  }, { auditRecordId: 'audit-record' })
  await vm.openDetail('audit-record')
  const rendered = vm._render()
  assert.equal(walk(rendered, node => node.tag === 'emr-qc-result-panel').data.attrs.qc, qc)
  assert.match(text([rendered]), /当前质控结果来自历史快照/)
  assert.doesNotMatch(text([rendered]), /人工调整|重新质控|立即质控/)
  for (const method of ['analyzeDetail', 'analyzeRow', 'saveReview', 'createBatchTask']) await vm[method]()
  assert.equal(calls.length, 0)
  assert.equal(vm.session, null)
})

test('REQ50 merge keeps clinical detail warning tied to the server rule version', async () => {
  const qc = { score: 91, ruleVersion: 'emr-qc-rules-v13', resultSource: 'ai' }
  const { vm } = view({ fetchSession: async () => ({ available: true, ruleVersion: qc.ruleVersion }),
    fetchDetail: async () => ({ record: rows[0], qc, sections: [], htmlPreview: '' }) })
  await vm.loadSession()
  await vm.openDetail('analyzed')
  assert.doesNotMatch(text([vm._render()]), /评分规则已更新/)
  vm.detail = { ...vm.detail, qc: { ...qc, ruleVersion: 'emr-qc-rules-v12' } }
  assert.match(text([vm._render()]), /评分规则已更新/)
})

test('REQ169 a late list response cannot overwrite the newer page or reintroduce old results', async () => {
  const pending = []
  const { vm } = view({ fetchRecords: () => new Promise(resolve => pending.push(resolve)) })
  const first = vm.loadData()
  vm.current = 2
  const second = vm.loadData()
  pending[1]({ records: structuredClone(rows), total: 24, current: 2, size: 10 })
  await second
  pending[0]({ records: [{ idMedrecdoc: 'outdated', qcStatus: 'pending' }], total: 1, current: 1, size: 10 })
  await first
  assert.equal(vm.current, 2)
  assert.equal(vm.total, 24)
  assertPage(vm)
})

test('REQ169 a late detail response cannot replace the most recently opened record', async () => {
  const pending = []
  const { vm } = view({ fetchDetail: () => new Promise(resolve => pending.push(resolve)) })
  const first = vm.openDetail('analyzed')
  const second = vm.openDetail('proxy')
  const latest = { record: rows[2], qc: { score: 100, resultSource: 'proxy_refill', proxyRefill: true }, sections: [], htmlPreview: '' }
  pending[1](latest)
  await second
  pending[0]({ record: rows[0], qc: { score: 91 }, sections: [], htmlPreview: '' })
  await first
  assert.equal(vm.detail, latest)
  assert.equal(vm.detailLoading, false)
})

test('empty structured sections preserve the safe preview and disable all detail writes', async () => {
  const detail = { record: rows[0], sections: [], htmlPreview: '<p>预览</p>', canAnalyze: false, contentNotice: '仅供查看' }
  const { vm } = view({ fetchDetail: async () => detail })
  await vm.loadSession()
  await vm.openDetail(rows[0].idMedrecdoc)
  assert.equal(vm.detailError, '')
  assert.equal(vm.showSections, false)
  const page = vm._render()
  assert.ok(walk(page, node => node.tag === 'el-alert' && node.data.attrs.title === detail.contentNotice))
  for (const label of ['人工调整', '质控']) {
    const button = walk(page, node => node.tag === 'el-button' && text(node.children || []).endsWith(label) && node.data.attrs.disabled)
    assert.ok(button, label)
  }
  await vm.analyzeDetail(true)
  await vm.saveReview({})
  assert.equal(vm.analyzing, false)
  assert.equal(vm.reviewing, false)
  vm.$destroy()
})
