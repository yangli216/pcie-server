import { orderedFindings } from '../../utils/emrQcResults'

export function issueStatus(issue, discharged) {
  if (issue.ignored) return '已忽略'
  if (issue.confirmed) return '已确认否决'
  if (issue.veto) return discharged ? '疑似否决 · 待复核' : '过程提醒'
  return issue.discretionary ? '区间待复核' : '扣 ' + issue.deduction + ' 分'
}

export function projectScore(project) {
  if (project.points == null) return '时限单列 · 扣 ' + project.deduction + ' 分'
  if (project.remaining != null) return project.remaining + ' / ' + project.points + ' 分'
  return '已扣 ' + project.deduction + ' 分' + (project.pending ? ' · 待核实' : '') + (project.untested ? ' · 含未模拟条款' : '')
}

export function reviewOrder(checks) {
  const rank = c => c.defect ? 0 : c.verdict === '待核实' ? 1 : 2
  return [...checks].sort((a, b) => rank(a) - rank(b))
}

const priorities = ['high', 'medium', 'low']
const projectId = check => check.clause.split('.')[0]

function findingFor(issue, evidence, labels, projects, discharged) {
  // Keep the original first source for score attribution, even if another source has higher priority.
  const first = evidence[0]
  const priority = priorities.find(value => evidence.some(c => c.severity === value))
  return {
    key: issue.id,
    source: issue,
    evidence,
    category: projects.find(p => p.id === projectId(first))?.title,
    sectionName: labels[first.clause] || issue.title,
    ignored: issue.ignored,
    severity: issue.veto ? 'high' : priority || 'info',
    deductionLabel: issue.ignored ? '' : issueStatus(issue, discharged),
    issue: first.explanation || issue.title,
    suggestion: first.advice,
    excerpt: first.evidence
  }
}

function dimensionFor(p, findings, whole) {
  const reasons = findings.filter(f => !f.ignored && projectId(f.evidence[0]) === p.id)
    .map(f => f.source.title)
  if (p.points == null || p.remaining == null) reasons.unshift(projectScore(p))
  if (whole && p.id === '13') reasons.unshift('多份日常病程合并计分')
  return { code: p.id, name: p.title, weight: p.points, score: p.remaining, summary: [...new Set(reasons)].join(' · ') }
}

// A null documentId means the admission. Never infer a score by adding up displayed issues.
export function resultView(detail, documentId = null) {
  const { result, row, clauseLabels = {} } = detail
  const whole = documentId == null
  const score = whole ? result : result?.documentScores?.find(d => d.documentId === documentId)
  if (!score) return null
  const projects = score.projects || []
  const findings = []
  const discharged = row.record.stage === '已出院'
  for (const issue of result.issues) {
    const evidence = whole ? issue.evidence : issue.evidence.filter(c => c.documentId === documentId)
    if (evidence.length) findings.push(findingFor(issue, evidence, clauseLabels, projects, discharged))
  }
  const checks = whole ? detail.checks : detail.checks.filter(c => c.documentId === documentId)
  const pending = checks.filter(c => c.verdict === '待核实')
  const review = findings.filter(f => !f.ignored && !f.source.confirmed && (f.source.veto || f.source.discretionary))
  const overLimit = projects.filter(p => p.points != null && p.deduction > p.points)
  return {
    score, findings, pending, review, overLimit,
    dimensions: projects.map(p => dimensionFor(p, findings, whole))
  }
}

export function firstFinding(view) {
  return orderedFindings(view).find(f => !f.ignored)
}
