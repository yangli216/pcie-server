export const MAX_BATCH_SIZE = 50
export const QUERY_BATCH_SIZE = MAX_BATCH_SIZE

export function isCurrentQcRuleVersion(qc, ruleVersion) {
  return Boolean(qc && typeof ruleVersion === 'string' && ruleVersion && qc.ruleVersion === ruleVersion)
}

export function canReviewQc(qc, ruleVersion) {
  return isCurrentQcRuleVersion(qc, ruleVersion) && !qc.stale && qc.resultSource !== 'proxy_refill'
}

export function proxyRefillLabel(result) {
  if (!result || !result.proxyRefill || result.resultSource !== 'proxy_refill') return ''
  return result.stale || result.snapshot ? '上次代配药（待重新核验）' : '代配药 · 免质控'
}

/**
 * 构建门诊病历列表只读查询参数；查询仅用于拉取列表，不触发质控。
 */
export function buildRecordQueryParams({ range, patientName, doctorUserId, recordStatus }) {
  return {
    ...(range || {}),
    patientName: (patientName || '').trim() || undefined,
    doctorUserId: doctorUserId || undefined,
    qcStatus: 'all',
    recordStatus: recordStatus || 'all'
  }
}

/**
 * 拉取单页门诊病历列表，原样保留服务端返回的质控投影状态与病历状态。
 */
export async function loadRecordPage({ fetchRecords, params }) {
  const data = await fetchRecords(params)
  return {
    records: Array.isArray(data && data.records) ? data.records : [],
    total: (data && data.total) || 0,
    current: data && data.current,
    size: data && data.size
  }
}

/**
 * 判断当前是否允许手动发起批量质控（未勾选记录时保持禁用）。
 */
export function canSubmitBatchTask({ sessionBlocked, selectedRows, task }) {
  if (sessionBlocked) return false
  const count = Array.isArray(selectedRows) ? selectedRows.length : 0
  if (count === 0) return false
  if (task && ['queued', 'running'].includes(task.status)) return false
  return true
}

/**
 * 按勾选记录手动发起批量质控任务，复用未过期结果（force=false）。
 */
export async function startManualBatchTask({ selectedRows, createTask, maxBatch = MAX_BATCH_SIZE }) {
  const rows = Array.isArray(selectedRows) ? selectedRows : []
  if (!rows.length) {
    return null
  }
  if (rows.length > maxBatch) {
    const error = new Error(`单批最多 ${maxBatch} 份病历`)
    error.code = 'EMR-QC-BATCH-LIMIT'
    throw error
  }
  const ids = rows.map(row => row.idMedrecdoc)
  return createTask(ids, false)
}

/**
 * 对单条病历手动发起质控，默认复用未过期结果。
 */
export async function analyzeSingleRecord({ row, analyzeRecord, force = false }) {
  if (!row || !row.idMedrecdoc) {
    return null
  }
  return analyzeRecord(row.idMedrecdoc, Boolean(force))
}

export function pendingQueryRows(rows) {
  return rows.map(row => ({ ...row, score: null, findingCount: null, highSeverityCount: null,
    resultSource: null, proxyRefill: false, analyzedAt: null, qcStatus: 'queued', queryState: 'pending', queryError: '' }))
}

export function applyQueryItems(rows, items) {
  const byId = new Map(items.map(item => [item.idMedrecdoc, item]))
  return rows.map(row => {
    const item = byId.get(row.idMedrecdoc)
    if (!item) return row
    const succeeded = item.status === 'succeeded'
    return { ...row, queryState: item.status, queryError: item.errorMessage || item.errorCode || '',
      qcStatus: succeeded ? 'analyzed' : item.status === 'failed' ? 'failed' : 'running',
      score: succeeded ? item.score : null, findingCount: succeeded ? item.findingCount : null,
      highSeverityCount: succeeded ? item.highSeverityCount : null,
      proxyRefill: succeeded && Boolean(item.proxyRefill) && item.resultSource === 'proxy_refill',
      stale: succeeded ? false : row.stale,
      analyzedAt: succeeded ? item.analyzedAt : null, resultSource: succeeded ? item.resultSource || 'ai' : null }
  })
}
