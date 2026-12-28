import http from './http'

const root = '/admin/api/emr-qc/inpatient'
const path = encodeURIComponent
// Reading an admission can involve several PHIS calls and a model request.
const read = { timeout: 120000 }
const analyze = { timeout: 300000 }
export default {
  session: () => http.get(root + '/session'),
  list: params => http.get(root + '/records', { timeout: 180000, params }),
  detail: id => http.get(root + '/records/' + path(id), read),
  body: (id, doc) => http.get(root + '/records/' + path(id) + '/documents/' + path(doc), read),
  analyze: (id, documentId) => http.post(root + '/records/' + path(id) + '/analyze', { documentId }, analyze),
  review: (id, issueId, action, body) => http.post(root + '/records/' + path(id) + '/issues/' + path(issueId) + '/' + action, body, read),
  start: admissionIds => http.post(root + '/tasks', { admissionIds }, analyze),
  task: (id = 'latest') => http.get(root + '/tasks/' + path(id)),
  executionLogs: params => http.get(root + '/execution-logs', { params }),
  executionLog: id => http.get(root + '/execution-logs/' + path(id)),
  standard: () => http.get(root + '/standard'),
  history: () => http.get(root + '/standard/history'),
  image: () => http.get(root + '/standard/image', { responseType: 'blob' }),
  preview: draft => http.post(root + '/standard/preview', draft, analyze),
  save: draft => http.put(root + '/standard', draft)
}
