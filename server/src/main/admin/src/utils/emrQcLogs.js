import { isWithinOneCalendarYear } from './emrQcDateRange.js'

function validDate(value) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value || '')) return false
  const date = new Date(`${value}T00:00:00Z`)
  return !Number.isNaN(date.getTime()) && date.toISOString().slice(0, 10) === value
}
export function qcLogQuery(filters, options = []) {
  const [dateFrom, dateTo] = filters.dates || []
  if (!validDate(dateFrom) || !validDate(dateTo) || dateFrom > dateTo || !isWithinOneCalendarYear(dateFrom, dateTo)) {
    throw new Error('日期区间不合法，请选择起止日期（最多一个日历年）')
  }
  const score = value => {
    if (value === '' || value === null || value === undefined) return undefined
    if (!/^\d{1,3}$/.test(String(value)) || Number(value) > 100) throw new Error('总分应为0–100的整数')
    return Number(value)
  }
  const scoreMin = score(filters.scoreMin)
  const scoreMax = score(filters.scoreMax)
  if (scoreMin !== undefined && scoreMax !== undefined && scoreMin > scoreMax) throw new Error('总分下限不能大于上限')
  const org = options.find(item => orgKey(item) === filters.orgKey)
  if (filters.orgKey && !org) throw new Error('所选机构已不可用，请刷新机构选项后重试')
  return { dateFrom, dateTo, scoreMin, scoreMax, idRegion: filters.idRegion || undefined,
    idOrg: org?.idOrg || undefined, hisOrgId: org?.hisOrgId || undefined,
    patientName: (filters.patientName || '').trim() || undefined, qcStatus: filters.qcStatus || 'all' }
}
export function orgKey(item) { return JSON.stringify([item.idOrg || '', item.hisOrgId || '']) }
export function defaultQcLogFilters() {
  const end = new Date(); const start = new Date(end); start.setDate(start.getDate() - 6)
  const iso = date => `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`
  return { dates: [iso(start), iso(end)], scoreMin: '', scoreMax: '', idRegion: '', orgKey: '', patientName: '', qcStatus: 'all' }
}
