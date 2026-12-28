import assert from 'node:assert/strict'
import test from 'node:test'
import { readFile } from 'node:fs/promises'
import * as compiler from 'vue/compiler-sfc'
import { canReviewQc, proxyRefillLabel } from '../src/utils/emrQcQuery.js'
import { isWithinOneCalendarYear, oneYearAfter } from '../src/utils/emrQcDateRange.js'

test('proxy identity remains explicit and historical results require verification', () => {
  const proxy = { proxyRefill: true, resultSource: 'proxy_refill', score: 100 }
  assert.equal(proxyRefillLabel(proxy), '代配药 · 免质控')
  assert.equal(proxyRefillLabel({ ...proxy, stale: true }), '上次代配药（待重新核验）')
  assert.equal(proxyRefillLabel({ ...proxy, snapshot: true }), '上次代配药（待重新核验）')
  assert.equal(proxyRefillLabel({ score: 100, resultSource: 'ai' }), '')
  assert.equal(proxyRefillLabel({ ...proxy, proxyRefill: false }), '')
  assert.equal(proxyRefillLabel(null), '')
})

test('ordinary current results remain reviewable and exempt results cannot receive manual deductions', () => {
  const qc = { resultSource: 'ai', ruleVersion: 'emr-qc-rules-v11' }
  assert.equal(canReviewQc(qc, qc.ruleVersion), true)
  assert.equal(canReviewQc({ ...qc, resultSource: 'manual' }, qc.ruleVersion), true)
  assert.equal(canReviewQc({ ...qc, resultSource: 'proxy_refill' }, qc.ruleVersion), false)
  assert.equal(canReviewQc({ ...qc, stale: true }, qc.ruleVersion), false)
  assert.equal(canReviewQc(qc, 'emr-qc-rules-v10'), false)
  assert.equal(canReviewQc(qc, undefined), false)
})
import {
  departmentOptions,
  decorateEmrHtmlPreview,
  doctorsForDepartment,
  dimensionPercent,
  findingUsesStructuredPreview,
  findingLocation,
  findingCounts,
  normalizeEmrText,
  orderedFindings,
  resolveFindingTarget,
  setFindingCategory,
  setFindingIgnored,
  totalScore,
  totalWeight,
  updateFindingDeduction
} from '../src/utils/emrQcResults.js'

test('accepts at most one calendar year and clamps leap-day anniversaries', () => {
  assert.equal(oneYearAfter('2025-10-28'), '2026-10-28')
  assert.equal(isWithinOneCalendarYear('2025-10-28', '2026-10-28'), true)
  assert.equal(isWithinOneCalendarYear('2025-10-28', '2026-10-29'), false)
  assert.equal(oneYearAfter('2024-02-29'), '2025-02-28')
  assert.equal(isWithinOneCalendarYear('2024-02-29', '2025-02-28'), true)
  assert.equal(isWithinOneCalendarYear('2024-02-29', '2025-03-01'), false)
})

test('prioritizes severe findings, preserves order within severity, and never mutates the result', () => {
  const qc = { findings: [
    { severity: 'low', issue: 'low' }, { severity: 'high', issue: 'high-first' },
    { severity: 'info', issue: 'info' }, { severity: 'high', issue: 'high-second' },
    { severity: 'medium', issue: 'medium' }, { severity: 'future', issue: 'unknown' }
  ] }
  const before = JSON.stringify(qc)
  assert.deepEqual(orderedFindings(qc).map(x => x.issue), ['high-first', 'high-second', 'medium', 'low', 'info', 'unknown'])
  assert.equal(JSON.stringify(qc), before)
  assert.deepEqual(orderedFindings(qc, 'high').map(x => x.originalIndex), [1, 3])
  assert.deepEqual(orderedFindings(qc, 'info').map(x => x.issue), ['info'])
})

test('supports missing results, empty filtered lists, and safe score widths', () => {
  assert.deepEqual(orderedFindings(null), [])
  assert.deepEqual(orderedFindings({}), [])
  assert.deepEqual(orderedFindings({ findings: [{ severity: 'low' }] }, 'high'), [])
  assert.equal(dimensionPercent(125), 100)
  assert.equal(dimensionPercent(-20), 0)
  assert.equal(dimensionPercent('not-a-score'), 0)
  assert.equal(dimensionPercent(Infinity), 0)
  assert.equal(dimensionPercent(83.5), 83.5)
})

test('calculates dimension progress and sums the nine-dimension 100-point rubric', () => {
  assert.equal(dimensionPercent(5, 10), 50)
  assert.equal(dimensionPercent(15, 20), 75)
  assert.equal(dimensionPercent(1, 0), 0)
  const qc = { dimensions: [
    { weight: 10, score: 9 }, { weight: 5, score: 5 }, { weight: 20, score: 18 },
    { weight: 10, score: 10 }, { weight: 15, score: 14 }, { weight: 10, score: 10 },
    { weight: 20, score: 20 }, { weight: 5, score: 4 }, { weight: 5, score: 5 }
  ] }
  assert.equal(totalWeight(qc), 100)
  assert.equal(totalScore(qc), 95)
  assert.equal(totalWeight(null), 100)
  assert.equal(totalWeight({ dimensions: [] }), 100)
  assert.equal(totalScore(null), 0)
})

test('adjusts a dimension by the deduction difference and enforces score bounds', () => {
  const dimensions = [{ code: 'present_illness', name: '现病史', score: 15, weight: 20 }]
  const finding = { category: '现病史', deduction: 5, ignored: false }

  updateFindingDeduction(dimensions, finding, 8)
  assert.equal(finding.deduction, 8)
  assert.equal(dimensions[0].score, 12)
  updateFindingDeduction(dimensions, finding, 99)
  assert.equal(finding.deduction, 20)
  assert.equal(dimensions[0].score, 0)
  updateFindingDeduction(dimensions, finding, -1)
  assert.equal(finding.deduction, 0)
  assert.equal(dimensions[0].score, 20)
})

test('ignoring and restoring findings updates scores and active finding counts once', () => {
  const dimensions = [{ code: 'patient_info', name: '患者基础信息', score: 5, weight: 10 }]
  const finding = { category: '患者基础信息', deduction: 3, ignored: false, severity: 'high' }
  assert.deepEqual(findingCounts([finding]), { total: 1, high: 1 })

  setFindingIgnored(dimensions, finding, true)
  setFindingIgnored(dimensions, finding, true)
  assert.equal(dimensions[0].score, 10)
  assert.deepEqual(findingCounts([finding]), { total: 0, high: 0 })
  updateFindingDeduction(dimensions, finding, 2)
  assert.equal(dimensions[0].score, 10)

  setFindingIgnored(dimensions, finding, false)
  assert.equal(dimensions[0].score, 8)
  assert.deepEqual(findingCounts([finding]), { total: 1, high: 1 })
})

test('moving a finding restores its old dimension and bounds the new deduction', () => {
  const dimensions = [
    { code: 'present_illness', name: '现病史', score: 10, weight: 20 },
    { code: 'chief_complaint', name: '主诉', score: 3, weight: 5 }
  ]
  const finding = { category: '现病史', deduction: 8, ignored: false }

  setFindingCategory(dimensions, finding, 'chief_complaint')
  assert.equal(finding.category, '主诉')
  assert.equal(finding.deduction, 5)
  assert.equal(dimensions[0].score, 20)
  assert.equal(dimensions[1].score, 0)
})

test('recalculates capped scores after ignoring and restoring overlapping deductions', () => {
  const dimensions = [{ code: 'chief_complaint', name: '主诉', score: 0, weight: 5 }]
  const findings = [{ category: '主诉', deduction: 5 }, { category: '主诉', deduction: 4 }]
  setFindingIgnored(dimensions, findings[0], true, findings)
  assert.equal(dimensions[0].score, 1)
  setFindingIgnored(dimensions, findings[0], false, findings)
  assert.equal(dimensions[0].score, 0)
})

test('department choices are unique and narrow doctors without excluding unassigned doctors when cleared', () => {
  const doctors = [{ userId: '1', deptName: '内科' }, { userId: '2', deptName: '外科' }, { userId: '3', deptName: '内科' }, { userId: '4' }]
  assert.deepEqual(new Set(departmentOptions(doctors)), new Set(['内科', '外科']))
  assert.deepEqual(doctorsForDepartment(doctors, '内科').map(x => x.userId), ['1', '3'])
  assert.equal(doctorsForDepartment(doctors, '').length, 4)
})

test('resolves a finding to an exact section and excerpt field', () => {
  const sections = [
    { name: '既往史', fields: [{ name: '过敏史', value: '否认药物过敏' }] },
    { name: '体格检查', fields: [{ name: '血压', value: '130/90mmHg' }, { name: '专科检查', value: '咽部充血' }] }
  ]
  assert.deepEqual(resolveFindingTarget(sections, {
    sectionName: '查体与辅助检查',
    excerpt: '患者生命体征：血压 130/90mmHg。'
  }), { scope: 'section', sectionIndex: 1, fieldIndex: 0, label: '体格检查', matchedBy: 'excerpt' })
  assert.equal(normalizeEmrText('130 / 90 mmHg'), '13090mmhg')
})

test('uses aliases and exposes missing, metadata, and whole-record relationships', () => {
  const sections = [{ name: '处理', fields: [{ name: '处置', value: '口服药物' }] }]
  assert.equal(resolveFindingTarget(sections, { category: '诊疗措施' }).sectionIndex, 0)
  assert.deepEqual(resolveFindingTarget(sections, { sectionName: '主诉', issue: '缺少「主诉」章节内容。' }), {
    scope: 'missing', sectionIndex: -1, fieldIndex: -1, label: '主诉', matchedBy: 'missing'
  })
  assert.equal(resolveFindingTarget(sections, { category: '患者基础信息' }).scope, 'meta')
  assert.equal(resolveFindingTarget(sections, { sectionName: '全文' }).scope, 'record')
})

test('removes duplicate finding locations while preserving useful section detail', () => {
  assert.equal(findingLocation({ category: '主诉', sectionName: '主诉' }), '主诉')
  assert.equal(findingLocation({ category: '患者基础信息', sectionName: '全文' }), '患者基础信息')
  assert.equal(findingLocation({ category: '诊断', sectionName: '门急诊诊断' }), '诊断 · 门急诊诊断')
  assert.equal(findingLocation({ sectionName: '处理' }), '处理')
})

test('marks the matching sanitized PHIS section without changing unmatched previews', () => {
  const preview = '<header><h1>门诊病历</h1></header><p class="tag-article" data-emr-section="主诉"><span class="tag-article-title">主诉：</span></p><p class="tag-article" data-emr-section="个人史"><span class="tag-article-title">个人史：</span>否认吸烟史</p>'
  assert.equal(
    decorateEmrHtmlPreview(preview, '主诉：'),
    '<header><h1>门诊病历</h1></header><p class="tag-article" data-emr-section="主诉" data-emr-linked="true"><span class="tag-article-title">主诉：</span></p><p class="tag-article" data-emr-section="个人史"><span class="tag-article-title">个人史：</span>否认吸烟史</p>'
  )
  assert.equal(decorateEmrHtmlPreview(preview, '现病史'), preview)
  assert.equal(decorateEmrHtmlPreview('', '主诉'), '')
  const linkedPersonalHistory = decorateEmrHtmlPreview(preview, '个人史')
  assert.match(linkedPersonalHistory, /<header><h1>门诊病历<\/h1><\/header>/)
  assert.match(linkedPersonalHistory, /data-emr-section="主诉"/)
  assert.match(linkedPersonalHistory, /data-emr-section="个人史" data-emr-linked="true"/)
})

test('keeps PHIS original layout for finding linkage whenever a safe preview exists', () => {
  assert.equal(findingUsesStructuredPreview('<!doctype html><html></html>'), false)
  assert.equal(findingUsesStructuredPreview('  '), true)
  assert.equal(findingUsesStructuredPreview(null), true)
})

// Query & manual QC orchestration uses deterministic fake services and never calls a real model.
const {
  MAX_BATCH_SIZE,
  analyzeSingleRecord,
  applyQueryItems,
  buildRecordQueryParams,
  canSubmitBatchTask,
  isCurrentQcRuleVersion,
  loadRecordPage,
  pendingQueryRows,
  startManualBatchTask
} = await import('../src/utils/emrQcQuery.js')

// Execute the real view method with fake API transport; no browser, PHIS or model is involved.
const viewSource = await readFile(new URL('../src/views/EmrQcView.vue', import.meta.url), 'utf8')
const parsedView = compiler.parse({ source: viewSource, filename: 'EmrQcView.vue' })
const viewTemplate = parsedView.template.content
const viewScript = parsedView.script.content
function detailView(analyzeRecord) {
  const imports = {}
  const script = viewScript.replace(/import '[^']+\.css'\n/g, '').replace(/import\s+([\s\S]*?)\s+from\s+['"][^'"]+['"]\s*/g, (_, bindings) => {
    for (const name of bindings.replace(/[{}]/g, '').split(',').map(s => s.trim()).filter(Boolean)) imports[name] = () => {}
    return ''
  }).replace('export default', 'return')
  Object.assign(imports, {
    MAX_BATCH_SIZE,
    analyzeRecord,
    analyzeSingleRecord,
    applyQueryItems,
    buildRecordQueryParams,
    canReviewQc,
    canSubmitBatchTask,
    isCurrentQcRuleVersion,
    loadRecordPage,
    pendingQueryRows,
    proxyRefillLabel,
    startManualBatchTask
  })
  const options = new Function(...Object.keys(imports), script)(...Object.values(imports))
  const old = { proxyRefill: true, resultSource: 'proxy_refill', score: 100 }
  return {
    method: options.methods.analyzeDetail,
    state: { detail: { record: { idMedrecdoc: 'A' }, qc: old }, records: [{ idMedrecdoc: 'A', ...old }],
      $message: { success() {}, error() {} } }
  }
}

test('detail reanalysis hides old exempt results while pending and after a failure', async () => {
  let reject
  const { method, state } = detailView(() => new Promise((_, fail) => { reject = fail }))
  const run = method.call(state, true)
  assert.equal(state.analyzing, true)
  assert.equal(state.detail.qc, null)
  assert.equal(state.records[0].score, null)
  assert.equal(state.records[0].proxyRefill, false)
  reject(new Error('AI configuration missing'))
  await run
  assert.equal(state.detail.qc, null)
  assert.equal(state.records[0].qcStatus, 'failed')
  assert.equal(state.records[0].score, null)
  assert.match(state.detailQueryError, /AI configuration missing/)
  assert.equal(state.analyzing, false)
})

test('detail reanalysis restores only the newly returned result and its proxy identity', async () => {
  const analysis = { resultSource: 'ai', proxyRefill: false, score: 90, findings: [], findingCount: 1 }
  const { method, state } = detailView(async () => analysis)
  await method.call(state, true)
  assert.equal(state.detail.qc, analysis)
  assert.equal(state.records[0].score, 90)
  assert.equal(state.records[0].proxyRefill, false)
  assert.equal(state.detailQueryError, '')
})

test('new queries clear old exempt scores and batch success alone restores an explicit proxy marker', () => {
  const old = [{ idMedrecdoc: 'A', proxyRefill: true, resultSource: 'proxy_refill', score: 100 }]
  const pending = pendingQueryRows(old)
  assert.equal(pending[0].score, null)
  assert.equal(pending[0].proxyRefill, false)
  assert.equal(proxyRefillLabel(pending[0]), '')
  const success = applyQueryItems(pending, [{ idMedrecdoc: 'A', status: 'succeeded', score: 100,
    proxyRefill: true, resultSource: 'proxy_refill', findingCount: 0 }])
  assert.equal(proxyRefillLabel(success[0]), '代配药 · 免质控')
  assert.equal(success[0].findingCount, 0)
  const failed = applyQueryItems(success, [{ idMedrecdoc: 'A', status: 'failed', proxyRefill: true,
    resultSource: 'proxy_refill', score: 100 }])
  assert.equal(failed[0].proxyRefill, false)
  assert.equal(failed[0].score, null)
  const ordinary = applyQueryItems(success, [{ idMedrecdoc: 'A', status: 'succeeded', score: 90, resultSource: 'ai' }])
  assert.equal(ordinary[0].proxyRefill, false)
  assert.equal(ordinary[0].score, 90)
  const legacy = applyQueryItems(success, [{ idMedrecdoc: 'A', status: 'succeeded', score: 100 }])
  assert.equal(legacy[0].proxyRefill, false)
})

test('manual review compares the result to the server rule version without a hard-coded version', () => {
  for (const version of ['emr-qc-rules-v6', 'emr-qc-rules-v8', 'emr-qc-rules-v9', 'emr-qc-rules-v10', 'future-server-rule']) {
    assert.equal(isCurrentQcRuleVersion({ ruleVersion: version }, version), true)
  }
  assert.equal(isCurrentQcRuleVersion({ ruleVersion: 'emr-qc-rules-v9' }, 'emr-qc-rules-v10'), false)
  assert.equal(isCurrentQcRuleVersion({ ruleVersion: 'emr-qc-rules-v10' }, undefined), false)
  assert.equal(isCurrentQcRuleVersion({ ruleVersion: '' }, ''), false)
  assert.equal(isCurrentQcRuleVersion(null, 'emr-qc-rules-v10'), false)
})

test('record query params and page loading only fetch records without triggering QC', async () => {
  const params = buildRecordQueryParams({
    range: { dateFrom: '2026-11-20', dateTo: '2026-11-27' },
    patientName: ' 张三 ',
    doctorUserId: 'doc-1',
    recordStatus: 'draft'
  })
  assert.deepEqual(params, {
    dateFrom: '2026-11-20',
    dateTo: '2026-11-27',
    patientName: '张三',
    doctorUserId: 'doc-1',
    qcStatus: 'all',
    recordStatus: 'draft'
  })

  let fetched = 0
  const page = await loadRecordPage({
    params: { ...params, current: 2, size: 10 },
    fetchRecords: async query => {
      fetched++
      assert.equal(query.current, 2)
      assert.equal(query.size, 10)
      assert.equal(query.recordStatus, 'draft')
      return {
        records: [
          { idMedrecdoc: 'A', recordStatus: 'draft', qcStatus: 'pending', score: null },
          { idMedrecdoc: 'B', recordStatus: 'completed', qcStatus: 'analyzed', score: 92, findingCount: 1, highSeverityCount: 0 }
        ],
        total: 2,
        current: 2,
        size: 10
      }
    }
  })

  assert.equal(fetched, 1)
  assert.equal(page.total, 2)
  assert.equal(page.records[0].qcStatus, 'pending')
  assert.equal(page.records[1].qcStatus, 'analyzed')
  assert.equal(page.records[1].score, 92)
})

test('resetting filters builds clean default query params and never initiates analysis', async () => {
  const resetParams = buildRecordQueryParams({
    range: { dateFrom: '2026-11-21', dateTo: '2026-11-27' },
    patientName: '',
    doctorUserId: '',
    recordStatus: 'all'
  })
  assert.deepEqual(resetParams, {
    dateFrom: '2026-11-21',
    dateTo: '2026-11-27',
    patientName: undefined,
    doctorUserId: undefined,
    qcStatus: 'all',
    recordStatus: 'all'
  })
  const emptyPage = await loadRecordPage({ fetchRecords: async () => ({}) })
  assert.deepEqual(emptyPage, { records: [], total: 0, current: undefined, size: undefined })
})

test('batch QC entry stays disabled when no rows are selected and runs manual batch task when selected', async () => {
  assert.equal(canSubmitBatchTask({ sessionBlocked: false, selectedRows: [], task: null }), false)
  assert.equal(canSubmitBatchTask({ sessionBlocked: true, selectedRows: [{ idMedrecdoc: 'A' }], task: null }), false)
  assert.equal(canSubmitBatchTask({ sessionBlocked: false, selectedRows: [{ idMedrecdoc: 'A' }], task: { status: 'running' } }), false)
  assert.equal(canSubmitBatchTask({ sessionBlocked: false, selectedRows: [{ idMedrecdoc: 'A' }], task: { status: 'completed' } }), true)

  const createdCalls = []
  const created = await startManualBatchTask({
    selectedRows: [{ idMedrecdoc: 'A' }, { idMedrecdoc: 'B' }],
    createTask: async (ids, force) => {
      createdCalls.push({ ids, force })
      return { taskId: 'TASK-1', total: ids.length }
    }
  })
  assert.deepEqual(createdCalls, [{ ids: ['A', 'B'], force: false }])
  assert.deepEqual(created, { taskId: 'TASK-1', total: 2 })
  assert.equal(await startManualBatchTask({ selectedRows: [], createTask: () => assert.fail('must not create') }), null)

  const overLimit = Array.from({ length: MAX_BATCH_SIZE + 1 }, (_, index) => ({ idMedrecdoc: String(index) }))
  await assert.rejects(
    startManualBatchTask({ selectedRows: overLimit, createTask: () => assert.fail('must not exceed max batch') }),
    /单批最多 50 份病历/
  )
})

test('single record QC runs only when triggered for a specific row', async () => {
  const calls = []
  const result = await analyzeSingleRecord({
    row: { idMedrecdoc: 'DOC-1' },
    analyzeRecord: async (id, force) => {
      calls.push({ id, force })
      return { score: 96, reused: false }
    }
  })
  assert.deepEqual(calls, [{ id: 'DOC-1', force: false }])
  assert.deepEqual(result, { score: 96, reused: false })
  assert.equal(await analyzeSingleRecord({ row: null, analyzeRecord: () => assert.fail('must not call') }), null)
})

test('EmrQcView decouples query/pagination/reset from QC and keeps manual batch & row QC triggers', () => {
  assert.match(viewTemplate, /@click="search">查询<\/el-button>/)
  assert.match(viewTemplate, /@click="reset">重置<\/el-button>/)
  assert.match(viewTemplate, /<admin-pagination[^>]*@change="loadData"\s*\/>/)
  assert.match(viewTemplate, /:disabled="!canBatchAnalyze"[^>]*@click="createBatchTask"[^>]*>\s*批量质控/)
  assert.match(viewTemplate, /@click="analyzeRow\(row\)">质控<\/el-button>/)
  assert.doesNotMatch(viewTemplate, /重新质控所选|自动计算当前页/)
  assert.doesNotMatch(viewScript, /runPageQuery|startQueryAnalysis|queryAnalyzing/)
})
