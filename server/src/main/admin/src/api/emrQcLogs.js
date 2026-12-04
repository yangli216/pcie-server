import http from './http'
const endpoint = '/admin/api/emr-qc-logs'
export const fetchQcLogs = params => http.get(endpoint, { params, timeout: 30000 })
export const fetchQcLogOptions = () => http.get(`${endpoint}/options`, { timeout: 30000 })
export const fetchQcLogDetail = id => http.get(`${endpoint}/${encodeURIComponent(id)}`, { timeout: 30000 })
