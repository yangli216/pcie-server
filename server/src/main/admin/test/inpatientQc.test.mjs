import assert from 'node:assert/strict'
import { before, after, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import Vue from 'vue'
import { createServer } from 'vite'

let server, results, access, api, workbench, record, standard, executionLogs, executionDetail, progress
before(async () => {
  server = await createServer({
    root: fileURLToPath(new URL('..', import.meta.url)),
    server: { middlewareMode: true, hmr: false, ws: false },
    optimizeDeps: { noDiscovery: true }
  })
  results = await server.ssrLoadModule('/src/views/inpatientQc/inpatientResults.js')
  access = await server.ssrLoadModule('/src/utils/access.js')
  api = (await server.ssrLoadModule('/src/api/inpatientQc.js')).default
  workbench = (await server.ssrLoadModule('/src/views/InpatientQcView.vue')).default
  record = (await server.ssrLoadModule('/src/views/inpatientQc/QcRecord.vue')).default
  standard = (await server.ssrLoadModule('/src/views/inpatientQc/QcStandard.vue')).default
  progress = (await server.ssrLoadModule('/src/views/inpatientQc/QcTaskProgress.vue')).default
  executionLogs = (await server.ssrLoadModule('/src/views/inpatientQc/QcExecutionLogs.vue')).default
  executionDetail = (await server.ssrLoadModule('/src/views/inpatientQc/QcExecutionDetail.vue')).default
})
after(async () => { await server?.close() })

const flush = () => new Promise(resolve => setImmediate(resolve))

test('returning to an interrupted task restores progress and retries only unfinished admissions', async t => {
  t.mock.method(api, 'session', async () => ({ enabled: true }))
  t.mock.method(api, 'list', async () => ({ total: 0, records: [] }))
  t.mock.method(api, 'task', async id => id
    ? { taskId: id, status: 'completed', finished: 1, total: 1, failed: {}, running: false }
    : { taskId: 'old', status: 'interrupted', finished: 1, total: 2, failed: { B: '任务中断' }, running: false })
  t.mock.method(api, 'start', async () => ({ taskId: 'retry', running: true }))
  const vm = new Vue(workbench)
  vm.$confirm = async () => {}
  await flush()
  assert.equal(vm.taskLabel, '任务中断')
  assert.equal(vm.task.finished, 1)
  assert.equal(vm.running, false)
  assert.equal(api.task.mock.callCount(), 1)
  assert.equal(api.start.mock.callCount(), 0)
  await vm.start(vm.failures)
  await flush()
  assert.deepEqual(api.start.mock.calls[0].arguments[0], ['B'])
  assert.equal(vm.task.taskId, 'retry')
  assert.equal(vm.taskLabel, '任务完成')
  vm.$destroy()
})

test('execution logs scope the list, preserve filters and ignore stale pages after changing stays', async t => {
  let first
  t.mock.method(api, 'executionLogs', params => params.admissionId === 'A'
    ? new Promise(resolve => { first = resolve })
    : Promise.resolve({ total: 20, records: [{ executionId: 'B-' + params.current }] }))
  const vm = new Vue({ ...executionLogs, propsData: { embedded: true, admissionId: 'A' } })
  vm.admissionId = 'B'
  await flush()
  first({ total: 1, records: [{ executionId: 'old' }] })
  await flush()
  assert.equal(vm.rows[0].executionId, 'B-1')
  vm.status = '部分成功'
  vm.current = 2
  await vm.load()
  vm.open(vm.rows[0])
  assert.equal(vm.selectedId, 'B-2')
  assert.deepEqual(api.executionLogs.mock.calls.at(-1).arguments[0],
    { admissionId: 'B', keyword: '', status: '部分成功', size: 10, current: 2 })
  assert.equal(vm.current, 2)
  vm.selectedId = ''
  vm.refresh = 1
  await flush()
  assert.equal(api.executionLogs.mock.callCount(), 4)
  vm.$destroy()
})

test('opening a log reads only its snapshot and keeps old results out of a failed or later selection', async t => {
  let first
  t.mock.method(api, 'executionLog', id => {
    if (id === 'first') return new Promise(resolve => { first = resolve })
    if (id === 'gone') return Promise.reject(new Error('未找到本人的执行日志'))
    return Promise.resolve({ summary: { executionId: id }, documents: [
      { documentId: 'A', checks: [{ verdict: '未模拟' }, { verdict: '待核实' }, { verdict: '发现问题', defect: '缺项' }] },
      { documentId: 'F', failure: '文书判读失败', checks: [] }
    ] })
  })
  for (const name of ['analyze', 'start', 'review', 'body', 'detail']) t.mock.method(api, name, async () => {})
  const vm = new Vue({ ...executionDetail, propsData: { executionId: 'first' } })
  vm.executionId = 'next'
  await flush()
  first({ summary: { executionId: 'first' } })
  await flush()
  assert.equal(vm.row.executionId, 'next')
  assert.equal(vm.documents[0].findings, 2)
  assert.deepEqual(vm.documents[0].checks.map(c => c.verdict), ['发现问题', '待核实', '未模拟'])
  assert.equal(vm.detail.documents[0].checks[0].verdict, '未模拟')
  assert.equal(vm.documents[1].failure, '文书判读失败')
  vm.executionId = 'gone'
  await flush()
  assert.equal(vm.error, '未找到本人的执行日志')
  assert.equal(vm.detail, null)
  assert.equal(vm.loading, false)
  for (const name of ['analyze', 'start', 'review', 'body', 'detail']) assert.equal(api[name].mock.callCount(), 0)
  vm.$destroy()
})

test('inpatient QC requires a BBP administrator or inpatient reviewer and a login organization', () => {
  const route = { matched: [{ meta: { inpatientQc: true, bbpOnly: true } }] }
  const bbp = { authProvider: 'BBP', bbpOrgId: 'synthetic', roles: ['ORG_ADMIN'] }
  assert.equal(access.resolveAdminRouteRedirect(route, bbp), '')
  const reviewer = { ...bbp, roles: ['INPATIENT_QC_REVIEWER'] }
  assert.equal(access.resolveAdminRouteRedirect(route, reviewer), '')
  assert.equal(access.canUseInpatientQc({ ...reviewer, bbpOrgId: '' }), false)
  assert.equal(access.canUseInpatientQc({ ...reviewer, authProvider: 'LOCAL' }), false)
  assert.equal(access.resolveAdminRouteRedirect(route, { ...bbp, roles: ['ORG_ANALYST'] }), '/analytics')
  assert.equal(access.resolveAdminRouteRedirect(route, { ...bbp, bbpOrgId: '' }), '/overview')
  assert.equal(access.resolveAdminRouteRedirect(route, { ...bbp, authProvider: 'LOCAL' }), '/overview')
})

test('document preview never triggers analysis or allows a stale body to replace a new selection', async t => {
  const a = { id: 'A', state: '已写' }
  const b = { id: 'D1', state: '已写' }
  let resolveA
  t.mock.method(api, 'detail', async () => ({ row: { record: { documents: [a, b] } }, checks: [] }))
  t.mock.method(api, 'analyze', async () => {})
  t.mock.method(api, 'body', (_, doc) => doc === 'A' ? new Promise(resolve => { resolveA = resolve }) : Promise.resolve('病程原文'))
  const vm = new Vue({ ...record, propsData: { id: 'SIM-101' } })
  await new Promise(resolve => setImmediate(resolve))
  await vm.choose(b, '原文')
  resolveA('已过期')
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(vm.body, '病程原文')
  assert.equal(vm.offset, 2)
  assert.equal(api.analyze.mock.callCount(), 0)
  vm.$destroy()
})

test('preview and reset keep the original immutable and save with the observed revision', async t => {
  const item = { id: '04', title: '现病史', clauses: [{ key: '04.3', label: '入院前诊疗' }], defaultHow: '默认', how: '已保存', supplement: '补充', included: true }
  t.mock.method(api, 'standard', async () => ({ revision: 4, items: [item] }))
  t.mock.method(api, 'preview', async draft => ({ prompt: draft.how, checks: [
    { clause: '04.1', verdict: '待核实' }, { clause: '04.3', defect: '缺项', advice: '核实后补充' }
  ] }))
  t.mock.method(api, 'save', async draft => ({ revision: 5, items: [{...item, how: draft.how, supplement: draft.supplement}] }))
  const vm = new Vue({ ...standard, propsData: { canEdit: true } })
  vm.$confirm = async () => {}
  vm.$message = { success() {} }
  await new Promise(resolve => setImmediate(resolve))
  vm.how = '草稿'
  await vm.trial()
  assert.equal(vm.preview.prompt, '草稿')
  assert.equal(vm.previewChecks[0].label, '入院前诊疗')
  assert.equal(vm.previewChecks[0].advice, '核实后补充')
  assert.equal(vm.item.how, '已保存')
  assert.equal(api.save.mock.callCount(), 0)
  vm.defaults()
  assert.equal(vm.preview, null)
  assert.equal(vm.dirty, true)
  await vm.save()
  assert.deepEqual(api.save.mock.calls[0].arguments[0], { itemId: '04', baseRevision: 4, how: '默认', supplement: '' })
  assert.equal(vm.sheet.revision, 5)
  assert.equal(vm.dirty, false)
  vm.$destroy()
})

test('a stay without documents never triggers a preview or analysis', async t => {
  t.mock.method(api, 'detail', async () => ({ row: { record: { documents: [] }, canAnalyze: false }, checks: [] }))
  t.mock.method(api, 'body', async () => 'unexpected')
  t.mock.method(api, 'analyze', async () => {})
  const vm = new Vue({ ...record, propsData: { id: 'EMPTY' } })
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(vm.busy, false)
  assert.equal(vm.error, '')
  assert.equal(vm.doc, null)
  assert.equal(vm.canAnalyze, false)
  assert.equal(api.body.mock.callCount(), 0)
  assert.equal(api.analyze.mock.callCount(), 0)
  vm.$destroy()
})

test('a late directory cannot open a previous stay or read its document under a new ID', async t => {
  const detail = id => ({ row: { record: { admissionId: id, documents: [{ id: id + '1', state: '已写' }] } }, checks: [] })
  let finishOld
  t.mock.method(api, 'detail', id => id === 'A' ? new Promise(resolve => { finishOld = resolve }) : Promise.resolve(detail(id)))
  t.mock.method(api, 'body', async (id, doc) => id + '/' + doc)
  const vm = new Vue({ ...record, propsData: { id: 'A' } })
  vm.id = 'B'
  await new Promise(resolve => setImmediate(resolve))
  finishOld(detail('A'))
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(vm.record.admissionId, 'B')
  assert.equal(vm.body, 'B/B1')
  assert.equal(api.body.mock.callCount(), 1)
  vm.$destroy()
})

test('discharge status controls batch selection and veto review even when the timestamp is missing', async t => {
  const view = (await server.ssrLoadModule('/src/views/InpatientQcView.vue')).default
  const row = { record: { stage: '已出院', documents: [] }, canAnalyze: true }
  t.mock.method(api, 'session', async () => ({ enabled: true }))
  t.mock.method(api, 'list', async () => ({ records: [row], total: 1 }))
  t.mock.method(api, 'task', async () => null)
  t.mock.method(api, 'detail', async () => ({ row, checks: [] }))
  const list = new Vue(view)
  const detail = new Vue({ ...record, propsData: { id: 'A' } })
  await flush()
  assert.equal(list.selectable(list.rows[0]), true)
  assert.equal(detail.endTime, '出院时间未提供')
  assert.equal(results.issueStatus({ veto: true }, detail.isDischarged), '疑似否决 · 待复核')
  assert.equal(detail.documentTime({ titleTime: '10:30' }), '标题时间 10:30')
  row.record.stage = '待核实'
  assert.equal(list.selectable(row), false)
  assert.equal(results.issueStatus({ veto: true }, detail.isDischarged), '过程提醒')
  list.$destroy()
  detail.$destroy()
})

test('live mode displays available PHIS filters and never requests analysis on load', async t => {
  const view = (await server.ssrLoadModule('/src/views/InpatientQcView.vue')).default
  t.mock.method(api, 'session', async () => ({ enabled: true, simulation: false }))
  t.mock.method(api, 'list', async () => ({ records: [], total: 0 }))
  t.mock.method(api, 'task', async () => null)
  t.mock.method(api, 'analyze', async () => {})
  t.mock.method(api, 'start', async () => {})
  const vm = new Vue(view)
  await flush()
  assert.deepEqual(vm.searchFields.map(f => f.key), ['name', 'inpatientNo', 'department'])
  assert.equal(vm.searchFields[2].label, '科室 ID')
  vm.session.simulation = true
  assert.equal(vm.searchFields[3].key, 'doctor')
  assert.equal(api.list.mock.callCount(), 1)
  assert.equal(api.analyze.mock.callCount(), 0)
  assert.equal(api.start.mock.callCount(), 0)
  vm.$destroy()
})

test('each reviewer has a separate workbench and grants can be combined', () => {
  for (const key of ['inpatientQc', 'outpatientQc']) {
    const route = { matched: [{ meta: { [key]: true, bbpOnly: true } }] }
    const current = { authProvider: 'BBP', bbpOrgId: 'test' }
    for (const role of ['SYSTEM_ADMIN', 'ORG_ADMIN']) {
      assert.equal(access.resolveAdminRouteRedirect(route, { ...current, roles: [role] }), '')
    }
    for (const roles of [['EMR_QC_REVIEWER'], ['EMR_QC_REVIEWER', 'ORG_ANALYST']]) {
      assert.equal(access.resolveAdminRouteRedirect(route, { ...current, roles }) === '', key === 'outpatientQc')
    }
    for (const roles of [['INPATIENT_QC_REVIEWER'], ['INPATIENT_QC_REVIEWER', 'ORG_ANALYST']]) {
      assert.equal(access.resolveAdminRouteRedirect(route, { ...current, roles }) === '', key === 'inpatientQc')
    }
    assert.equal(access.resolveAdminRouteRedirect(route,
      { ...current, roles: ['INPATIENT_QC_REVIEWER', 'EMR_QC_REVIEWER'] }), '')
    for (const role of ['ORG_ANALYST', 'OTHER']) {
      assert.notEqual(access.resolveAdminRouteRedirect(route, { ...current, roles: [role] }), '')
    }
  }
})

test('target drafts stay labelled, offer QC and show the returned score while supporting documents stay read only', async t => {
  const documents = [
    { id: 'support', type: '护理单', state: '佐证' },
    { id: 'written', type: '出院记录', originalTitle: '出院小结', state: '已写' },
    { id: 'draft', type: '入院记录', state: '草稿' },
    { id: 'blank', type: '日常病程记录', state: '未写' }
  ]
  const row = { record: { stage: '已出院', documents }, canAnalyze: true, draftCount: 1 }
  t.mock.method(api, 'detail', async () => ({ row, checks: [] }))
  t.mock.method(api, 'body', async (_, id) => 'preview-' + id)
  t.mock.method(api, 'analyze', async (_, documentId) => ({
    row: { ...row, reviewed: 1 }, checks: [{ documentId, clause: '04.3' }],
    result: { issues: [], documentScores: [{ documentId, score: 23.5, maxScore: 24 }] }
  }))
  const vm = new Vue({ ...record, propsData: { id: 'MIX' } })
  await flush()
  assert.equal(vm.doc.id, 'written')
  await vm.choose(documents[2])
  assert.equal(vm.body, 'preview-draft')
  assert.equal(vm.canAnalyze, true)
  assert.equal(vm.state(vm.doc), '未试评')
  assert.equal(api.analyze.mock.callCount(), 0)
  await vm.analyze()
  assert.deepEqual(api.analyze.mock.calls[0].arguments, ['MIX', 'draft'])
  assert.equal(vm.currentEntry.tone, 'draft')
  assert.equal(vm.currentEntry.status, '已试评')
  assert.equal(vm.selectedScore.score, 23.5)
  for (const doc of [documents[0], documents[3]]) {
    await vm.choose(doc)
    assert.equal(vm.canAnalyze, false)
    await vm.analyze()
  }
  assert.equal(api.analyze.mock.callCount(), 1)
  await vm.choose(documents[1])
  assert.equal(vm.doc.originalTitle, '出院小结')
  assert.equal(vm.canAnalyze, true)
  assert.equal(workbench.methods.selectable(row), true)
  assert.equal(workbench.methods.selectable({ ...row, canAnalyze: false }), false)
  const options = workbench.data().options.find(filter => filter.key === 'status')
  for (const status of ['暂无文书', '仅有佐证', '待质控']) assert.ok(options.values.includes(status))
  assert.equal(options.values.includes('仅有草稿'), false)
  vm.$destroy()
})

test('same-title daily notes show their own scores and projects across switches, regrading and review', async t => {
  const documents = ['D1', 'D2'].map(id => ({ id, type: '日常病程记录', state: '已写', titleTime: '10:30' }))
  const grade = (documentId, score) => ({
    documentId, maxScore: 18, score, deductions: 18 - score, unresolved: score < 18 ? 1 : 0,
    projects: [{ id: '13', points: 18, remaining: score }]
  })
  const issue = { id: 'event', title: '合成问题', deduction: 2,
    evidence: [{ documentId: 'D2', clause: '13.2', event: 'D2-1', defect: 'COURSE_INTERVAL' }] }
  const detail = score => ({
    row: { record: { admissionId: 'stay', stage: '已出院', documents }, canAnalyze: true },
    checks: [{ documentId: 'D1', clause: '13.2' }, issue.evidence[0]],
    analysisId: 'revision-' + score,
    result: {
      projects: [{ id: '13', points: 18, remaining: score - 1 }], issues: [issue],
      documentScores: [grade('D1', 17), grade('D2', score)]
    }, history: []
  })
  t.mock.method(api, 'detail', async () => detail(15))
  t.mock.method(api, 'body', async (_, id) => id)
  t.mock.method(api, 'analyze', async () => detail(16))
  t.mock.method(api, 'review', async () => detail(18))
  const vm = new Vue({ ...record, propsData: { id: 'stay' } })
  const dialogs = []
  vm.$confirm = async (...args) => { dialogs.push(args) }
  vm.$prompt = async (...args) => { dialogs.push(args); return { value: '合成复核' } }
  await flush()
  assert.equal(vm.documentTitle(vm.doc), '日常病程记录 · 第 2 份')
  assert.equal(vm.selectedScore.score, 15)
  assert.equal(vm.checks[0].issue.id, 'event')
  assert.equal(vm.view.dimensions[0].score, 15)
  vm.scope = 'stay'
  assert.equal(vm.view.dimensions[0].score, 14)
  assert.match(vm.view.dimensions[0].summary, /合并计分/)
  await vm.choose(documents[0])
  assert.equal(vm.documentTitle(vm.doc), '日常病程记录 · 第 1 份')
  assert.equal(vm.selectedScore.score, 17)
  assert.equal(vm.scope, 'document')
  assert.equal(results.projectScore(vm.view.score.projects[0]), '17 / 18 分')
  assert.equal(vm.checks[0].issue, undefined)
  await vm.choose(documents[1])
  await vm.analyze()
  assert.equal(dialogs[0][1], '重新质控当前文书')
  assert.match(dialogs[0][0], /日常病程记录 · 第 2 份/)
  assert.match(dialogs[0][0], /撤销/)
  assert.equal(dialogs[0][2].confirmButtonText, '重新质控')
  assert.deepEqual(api.analyze.mock.calls[0].arguments, ['stay', 'D2'])
  assert.equal(vm.selectedScore.score, 16)
  await vm.review(issue, 'ignore')
  assert.equal(dialogs[1][2].confirmButtonText, '确认忽略')
  assert.equal(vm.selectedScore.score, 18)
  assert.equal(vm.scores.get('D1').score, 17)
  assert.equal(api.analyze.mock.callCount(), 1)
  vm.$destroy()
})

test('task progress keeps the original admission order and separates interruption from finished retries', async () => {
  const task = { total: 4, finished: 2, partialCount: 1, status: 'interrupted',
    admissionIds: ['A', 'B', 'C', 'D'], failed: { B: '部分文书失败', C: '任务中断', D: '任务中断' } }
  const vm = new Vue({ ...progress, propsData: { task } })
  assert.equal(vm.percentage, 50)
  assert.equal(vm.progressStatus, 'warning')
  assert.equal(vm.retries, 3)
  assert.deepEqual(vm.items.map(row => [row.id, row.label]), [['A', '成功'], ['B', '需重试'], ['C', '已中断'], ['D', '已中断']])
  vm.task = { ...task, status: 'running', failed: {}, finished: 1 }
  assert.equal(vm.percentage, 25)
  assert.equal(vm.items[1].label, '待处理')
  vm.task = { ...task, status: 'completed', failed: {}, finished: 4 }
  assert.equal(vm.percentage, 100)
  assert.equal(vm.progressStatus, 'success')
  vm.$destroy()
})

test('standalone inpatient logs require the enabled session and use only the read-only log API', async t => {
  let enabled = false
  t.mock.method(api, 'session', async () => ({ enabled, simulation: true }))
  t.mock.method(api, 'executionLogs', async () => ({ records: [], total: 0 }))
  for (const key of ['list', 'task', 'analyze', 'start', 'review', 'detail', 'body']) {
    t.mock.method(api, key, async () => { throw new Error('Unexpected ' + key) })
  }
  const vm = new Vue(executionLogs)
  await flush()
  assert.equal(api.executionLogs.mock.callCount(), 0)
  assert.match(vm.error, /未开放/)
  enabled = true
  vm.keyword = '  SIM  '
  vm.status = '失败'
  await vm.load()
  assert.equal(vm.simulated, true)
  assert.equal(api.executionLogs.mock.calls[0].arguments[0].keyword, 'SIM')
  vm.reset()
  await flush()
  assert.equal(vm.current, 1)
  assert.equal(api.executionLogs.mock.calls[1].arguments[0].status, '')
  for (const key of ['list', 'task', 'analyze', 'start', 'review', 'detail', 'body']) assert.equal(api[key].mock.callCount(), 0)
  vm.$destroy()
})

test('inpatient list applies the same calendar presets, freezes submitted filters and rejects invalid ranges', async t => {
  const { assistantLogDateRange } = await server.ssrLoadModule('/src/utils/assistantLogDates.js')
  t.mock.method(api, 'session', async () => ({ enabled: true }))
  t.mock.method(api, 'list', async () => ({ records: [{}], total: 22 }))
  t.mock.method(api, 'task', async () => null)
  const vm = new Vue(workbench)
  await flush()
  const week = assistantLogDateRange('week')
  assert.deepEqual(api.list.mock.calls[0].arguments[0], { from: week.dateFrom, to: week.dateTo, current: 1, size: 10 })
  vm.preset = 'custom'
  vm.dateFrom = '2025-12-29'
  vm.dateTo = '2026-12-28'
  vm.filters.name = '合成'
  vm.search()
  vm.filters.name = '尚未查询'
  vm.current = 2
  await vm.load()
  assert.deepEqual(api.list.mock.calls.at(-1).arguments[0], { from: vm.dateFrom, to: vm.dateTo, name: '合成', current: 2, size: 10 })
  let warning = ''
  vm.$message = { warning: text => { warning = text } }
  vm.dateTo = '2026-12-29'
  vm.search()
  assert.match(warning, /最长一年/)
  assert.equal(api.list.mock.callCount(), 3)
  vm.reset()
  assert.equal(vm.preset, 'week')
  assert.equal(vm.current, 1)
  vm.$destroy()
})

test('manually refreshing a running task coalesces polls and refreshes results once on completion', async t => {
  t.mock.method(api, 'session', async () => ({ enabled: true }))
  t.mock.method(api, 'list', async () => ({ records: [], total: 0 }))
  const start = { taskId: 'T', admissionIds: ['A'], running: true, status: 'running', finished: 0, total: 1 }
  const done = { ...start, running: false, finished: 1, status: 'completed' }
  let finish
  t.mock.method(api, 'task', async id => !id ? start : finish ? done : new Promise(resolve => { finish = resolve }))
  const vm = new Vue(workbench)
  await flush()
  await vm.poll()
  assert.equal(api.task.mock.callCount(), 2)
  finish(done)
  await flush()
  assert.equal(vm.generation, 1)
  await vm.poll()
  assert.equal(vm.generation, 1)
  assert.equal(api.list.mock.callCount(), 2)
  assert.match(vm.taskSummary, /1\/1/)
  vm.$destroy()
})

test('overview keeps PHIS order and scores by ID without reading another body or analyzing a hidden selection', async t => {
  const daily = { type: '日常病程记录', originalTitle: '06.10 08:45 日常病程记录', state: '已写' }
  const documents = [
    { ...daily, id: 'D1' },
    { id: 'A', type: '入院记录', state: '草稿' },
    { id: 'N', type: '首次护理记录单', state: '佐证' },
    { ...daily, id: 'D2' }
  ]
  const row = { record: { documents }, reviewed: 2, expected: 3, draftCount: 1 }
  const result = { issues: [], documentScores: [{ documentId: 'D2', score: 15 }, { documentId: 'D1', score: 17 }] }
  t.mock.method(api, 'detail', async () => ({ row, result, checks: [{ documentId: 'D1' }, { documentId: 'D2' }] }))
  t.mock.method(api, 'body', async (_, id) => 'text-' + id)
  t.mock.method(api, 'analyze', async () => {})
  const vm = new Vue({ ...record, propsData: { id: 'synthetic' } })
  await flush()
  vm.showOverview()
  await vm.analyze()
  assert.equal(vm.canAnalyze, false)
  assert.equal(api.analyze.mock.callCount(), 0)
  assert.equal(api.body.mock.callCount(), 1)
  assert.deepEqual(vm.entries.map(e => [e.doc.id, e.tone, e.score?.score, e.courseNumber]), [
    ['D1', 'reviewed', 17, 1], ['A', 'draft', undefined, undefined],
    ['N', '', undefined, undefined], ['D2', 'reviewed', 15, 2]
  ])
  assert.equal(vm.entries.filter(e => e.tone === 'reviewed').length, row.reviewed)
  await vm.choose(vm.entries[3].doc)
  assert.equal(vm.overview, false)
  assert.equal(vm.currentEntry.score.score, 15)
  assert.equal(vm.body, 'text-D2')
  assert.equal(vm.canAnalyze, true)
  vm.$destroy()
})

test('folding document groups preserves selection and finding evidence reveals its group even during a search', async () => {
  const titles = [
    '入院记录', '首次病程记录', '基本生活活动能力（BADL）量表', '日常病程记录', '日常病程记录',
    '06.09 08:45 主任医师查房记录', '其他合成单据', '出院小结', '首次护理记录单'
  ]
  const entries = titles.map((title, index) => ({ title, doc: { type: title, id: String(index) } }))
  const vm = new Vue({ ...record.components.QcDocumentDirectory, propsData: { entries, activeId: '3' } })
  vm.reveal()
  assert.deepEqual(vm.groups.map(g => [g.name, g.items.map(e => e.doc.id)]), [
    ['入院记录', ['0']], ['病程记录', ['1', '3', '4', '5']], ['出院记录', ['7']],
    ['护理记录', ['8']], ['评估量表', ['2']], ['其他文书', ['6']]
  ])
  assert.equal(vm.isOpen('病程记录'), true)
  vm.toggle('入院记录')
  vm.toggle('病程记录')
  assert.equal(vm.activeId, '3')
  assert.equal(vm.isOpen('入院记录'), true)
  assert.equal(vm.isOpen('病程记录'), false)
  vm.query = 'badl'
  await flush()
  assert.deepEqual(vm.groups.map(g => g.name), ['评估量表'])
  assert.equal(vm.isOpen('评估量表'), true)
  vm.activeId = '4'
  await flush()
  assert.equal(vm.query, '')
  assert.equal(vm.isOpen('病程记录'), true)
  assert.equal(vm.groups.flatMap(g => g.items).length, entries.length)
  vm.$destroy()
})

test('inpatient cards match the selected document, keeping a merged event and all source-specific advice in the stay', async t => {
  const documents = ['D1', 'D2', 'R'].map(id => ({ id, type: '日常病程记录', state: id === 'R' ? '佐证' : '草稿' }))
  const evidence = ['D1', 'D2'].map((documentId, i) => ({
    documentId, clause: '13.1', defect: 'COURSE_FORMAT', event: 'D1-1', verdict: '发现问题',
    evidence: '原文' + i, explanation: '问题' + i, advice: '建议' + i, severity: i ? 'low' : 'high'
  }))
  const summary = { projects: [{ id: '13', title: '日常病程记录', remaining: 17.5, points: 18, deduction: 0.5 }], deductions: 0.5 }
  const data = {
    row: { record: { stage: '在院', documents }, canAnalyze: true },
    checks: evidence, clauseLabels: { '13.1': '诊疗与医嘱变更' }, history: [],
    result: {
      ...summary, issues: [{ id: 'same', title: '病程缺项', deduction: 0.5, evidence }],
      documentScores: ['D1', 'D2'].map(documentId => ({ ...summary, documentId, maxScore: 18, score: 17.5 }))
    }
  }
  t.mock.method(api, 'detail', async () => data)
  t.mock.method(api, 'body', async (_, id) => id === 'D1' ? '第一份原文0' : '第二份原文1')
  t.mock.method(api, 'analyze', async () => data)
  const vm = new Vue({ ...record, propsData: { id: 'stay' } })
  vm.$confirm = async () => {}
  await flush()
  assert.equal(vm.activeKey, 'same')
  assert.equal(vm.highlight, '原文0')
  await vm.choose(documents[1])
  const f = vm.view.findings[0]
  assert.deepEqual([f.severity, f.category, f.sectionName, f.issue, f.suggestion, f.excerpt, f.deductionLabel],
    ['low', '日常病程记录', '诊疗与医嘱变更', '问题1', '建议1', '原文1', '扣 0.5 分'])
  assert.equal(vm.activeKey, null)
  assert.equal(f.evidence.length, 1)
  vm.scope = 'stay'
  const stay = vm.view
  assert.equal(stay.findings.length, 1)
  assert.equal(stay.findings[0].severity, 'high')
  assert.equal(stay.findings[0].evidence.length, 2)
  assert.equal(stay.score.deductions, 0.5)
  assert.equal(stay.score.score, undefined)
  await vm.locate(evidence[0], f.key)
  assert.equal(vm.scope, 'stay')
  assert.equal(vm.doc.id, 'D1')
  assert.equal(vm.highlight, '原文0')
  await vm.analyze()
  assert.equal(vm.scope, 'document')
  assert.equal(vm.activeKey, 'same')
  await vm.choose(documents[2])
  assert.equal(vm.view, null)
  await vm.locate({ documentId: 'D2', evidence: '版本变化' }, 'same')
  assert.equal(vm.highlight, '')
  assert.equal(vm.activeKey, null)
  vm.$destroy()
})

test('inpatient display priorities never invent points or turn uncertain and ignored findings into problems', () => {
  const checks = [{ documentId: 'A', clause: '02.1', verdict: '待核实' }]
  const issues = [{ ignored: true, severity: 'high' }, {}, { veto: true }, { discretionary: true }].map((x, i) => ({
    ...x, id: String(i), title: '名称' + i, deduction: 0, evidence: [{ documentId: 'A', clause: '04.3', severity: x.severity }]
  }))
  const detail = {
    row: { record: { stage: '在院' } }, checks,
    result: { issues, documentScores: [{ documentId: 'A', score: null, projects: [
      { id: '02', title: '时限', points: null, remaining: null, pending: true, deduction: 0 },
      { id: '04', title: '现病史', points: 6, remaining: null, pending: true, deduction: 7 }
    ] }] }
  }
  const view = results.resultView(detail, 'A')
  assert.equal(view.score.score, null)
  assert.equal(view.pending.length, 1)
  assert.equal(view.review.length, 2)
  assert.equal(view.overLimit.length, 1)
  assert.equal(view.findings[1].severity, 'info')
  assert.equal(view.findings[1].sectionName, '名称1')
  assert.equal(results.firstFinding(view).key, '2')
  assert.equal(results.firstFinding(view).deductionLabel, '过程提醒')
  assert.match(view.dimensions[0].summary, /时限单列/)
  assert.doesNotMatch(view.dimensions[1].summary, /名称0/)
  assert.equal(view.dimensions[1].score, null)
})

test('inpatient templates retain PHIS text order, missing fields, unknown lines, signatures and original offsets', async () => {
  const { documentSections, fieldParts } = await server.ssrLoadModule('/src/views/inpatientQc/documentPreview.js')
  const examples = [
    ['病区\t床号\t0\r\n主 诉：咳嗽。现病史:一周。\n\n既往史\n自述无特殊\n初步诊断：', ['', '主诉', '现病史', '既往史', '初步诊断']],
    ['【病例特点】原文【拟诊讨论】待完善\n诊疗计划\t随访', ['病例特点', '拟诊讨论', '诊疗计划']],
    ['记录中提到出院医嘱和签名。\n14:15 复查。\n<标签>0</标签>', ['', '', '']],
    ['病情变化：0\n处理意见：\n自定义字段：原文\n医师签名：甲', ['病情变化', '处理意见', '医师签名']],
    ['入院情况\n文本\n诊疗经过：文字\n出院诊断：0\n出院情况：\n出院医嘱：待核对\n签名：住院医师：甲', ['入院情况', '诊疗经过', '出院诊断', '出院情况', '出院医嘱', '签名']],
    ['', []]
  ]
  for (const [text, expected] of examples) {
    const sections = documentSections(text)
    assert.deepEqual(sections.map(row => row.label), expected)
    const visible = sections.flatMap(({ start, bodyStart, end }) =>
      fieldParts(text, start, bodyStart).concat(fieldParts(text, bodyStart, end))).map(part => part.text).join('')
    assert.equal(visible.replace(/\s/g, ''), text.replace(/\s/g, ''))
    assert.equal(sections.some(row => row.signature), expected.some(label => label.includes('签名')))
  }
})

test('template problem markers use only unambiguous, non-ignored evidence in this document', async () => {
  const { documentSections, documentProblems, excerptOffset } = await server.ssrLoadModule('/src/views/inpatientQc/documentPreview.js')
  const text = '诊疗经过：好转。\n出院情况：好转。\n出院医嘱：复查。\n签名：甲'
  const source = (evidence, documentId = 'D1') => ({ documentId, evidence })
  const issues = [
    { evidence: [source('好转。'), source('复查。'), source('甲', 'D2')] },
    { ignored: true, evidence: [source('签名：甲')] },
    { evidence: [source('旧版本'), source('  '), source(null)] }
  ]
  const ranges = documentProblems(text, 'D1', issues, documentSections(text))
  assert.equal(ranges.length, 1)
  assert.equal(ranges[0].label, '出院医嘱')
  assert.equal(text.slice(ranges[0].start, ranges[0].end), '复查。')
  assert.equal(excerptOffset(text, '好转。'), -1)
  assert.equal(excerptOffset('aaa', 'aa'), -1)
  assert.equal(excerptOffset(text, '诊疗经过'), 0)
  issues[1].ignored = false
  assert.equal(documentProblems(text, 'D1', issues, documentSections(text)).length, 2)
})

test('template selection spans line breaks and field boundaries without moving the excerpt', async () => {
  const { documentSections, fieldParts } = await server.ssrLoadModule('/src/views/inpatientQc/documentPreview.js')
  const text = '主诉：咳嗽\r\n现病史：一周前开始。'
  const selected = { start: text.indexOf('嗽'), end: text.indexOf('前') }
  const parts = documentSections(text).flatMap(({ start, bodyStart, end }) => [
    ...fieldParts(text, start, bodyStart, selected), ...fieldParts(text, bodyStart, end, selected)
  ])
  assert.equal(parts.filter(p => p.marked).map(p => p.text).join(''), '嗽现病史：一周')
  assert.equal(parts.map(p => p.text).join(''), text.replace('\r\n', ''))
})

test('retrying a failed evidence read keeps the stay scope, switching views never requests another body', async t => {
  const doc = { id: 'D1', type: '入院记录', state: '已写' }
  const text = '主诉：合成文本。\n现病史：0'
  t.mock.method(api, 'detail', async () => ({ row: { record: { documents: [doc] } }, checks: [] }))
  let fail = false
  t.mock.method(api, 'body', async () => {
    if (fail) throw Error('读取失败')
    return text
  })
  const vm = new Vue({ ...record, propsData: { id: 'stay' } })
  await flush()
  assert.equal(vm.mode, 'template')
  vm.scope = 'stay'
  fail = true
  await vm.locate({ documentId: doc.id, evidence: '合成文本' }, 'I1')
  assert.equal(vm.body, '')
  assert.equal(vm.readError.message, '读取失败')
  fail = false
  await vm.choose(doc, vm.readError.evidence, vm.readError.key)
  assert.equal(vm.scope, 'stay')
  assert.equal(vm.readError, null)
  assert.equal(vm.activeKey, 'I1')
  vm.mode = 'raw'
  await flush()
  assert.equal(vm.body, text)
  assert.equal(text.slice(vm.selectedRange.start, vm.selectedRange.end), '合成文本')
  vm.mode = 'template'
  await flush()
  assert.equal(api.body.mock.callCount(), 3)
  vm.$destroy()
})

test('stay actions distinguish a new run, remaining documents and a full replacement using server flags', async () => {
  const { stayAction, taskConfirmation } = await server.ssrLoadModule('/src/views/inpatientQc/inpatientActions.js')
  const fresh = { reviewed: 0, draftCount: 1 }
  const partial = { reviewed: 2, expected: 4, canResume: true }
  const allEligibleReviewed = { ...partial, canResume: false }
  assert.equal(stayAction(fresh).list, '开始质控')
  assert.equal(stayAction(fresh).detail, '全部质控')
  assert.match(taskConfirmation(1, { row: fresh }).message, /1 份草稿/)
  assert.equal(stayAction(partial).title, '质控剩余文书')
  assert.equal(stayAction(partial).detail, '继续质控')
  assert.equal(stayAction(partial).list, '继续质控')
  assert.match(taskConfirmation(1, { row: partial }).message, /已质控 2 份/)
  // Missing documents count toward expected, but do not make a task resumable.
  assert.equal(stayAction(allEligibleReviewed).title, '重新质控整份病历')
  assert.equal(stayAction(allEligibleReviewed).list, '重新质控')
  assert.equal(stayAction(allEligibleReviewed).detail, '全部重评')
  const replacement = taskConfirmation(1, { row: { ...allEligibleReviewed, outdated: true } })
  assert.match(replacement.message, /评分标准已更新.*撤销.*操作记录保留/)
  assert.equal(replacement.confirmButtonText, '重新质控')
})

test('batch selection, retry and a single stay have distinct confirmations and cancel without starting a task', async t => {
  t.mock.method(api, 'session', async () => ({ enabled: true }))
  t.mock.method(api, 'list', async () => ({ records: [], total: 0 }))
  t.mock.method(api, 'task', async () => null)
  t.mock.method(api, 'start', async () => {})
  const vm = new Vue(workbench)
  await flush()
  const prompts = []
  vm.$confirm = async (message, title, options) => {
    prompts.push({ title, message, action: options.confirmButtonText })
    throw 'cancel'
  }
  await vm.start(['A'])
  await vm.start(['A', 'B'], { retry: true })
  await vm.start(['B'], { row: { canResume: true, reviewed: 3 } })
  assert.deepEqual(prompts.map(p => p.action), ['批量质控', '开始重试', '继续质控'])
  assert.match(prompts[0].message, /1 次住院/)
  assert.match(prompts[1].message, /2 次住院/)
  assert.equal(prompts[2].title, '质控剩余文书')
  assert.equal(api.start.mock.callCount(), 0)
  assert.equal(vm.starting, false)
  vm.$destroy()
})

test('review actions name the decision, its scope and which decision restore will undo', async () => {
  const { reviewPrompt, undoReviewLabel } = await server.ssrLoadModule('/src/views/inpatientQc/inpatientActions.js')
  const issue = { veto: true, evidence: [{ documentId: 'A' }, { documentId: 'B' }] }
  const confirm = reviewPrompt(issue, 'confirm')
  assert.match(confirm.message, /只扣一次.*全部依据/)
  assert.equal(confirm.confirmButtonText, '确认否决')
  assert.equal(reviewPrompt(issue, 'ignore').confirmButtonText, '确认忽略')
  assert.equal(undoReviewLabel({ ...issue, ignored: true, decision: { action: 'ignore' } }), '撤销忽略')
  assert.equal(undoReviewLabel({ ...issue, confirmed: true, decision: { action: 'confirm' } }), '撤销否决')
})
