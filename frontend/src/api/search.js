import http from './http';

/**
 * Elasticsearch 搜索接口。
 *
 * 后端统一返回 { code, message, data }，这里把 axios 响应转成 data，
 * 页面只关心业务数据。
 */

export function searchDocuments(params) {
  return http.get('/search', { params }).then((r) => r.data.data);
}

export function suggestSearch(q, limit = 10) {
  return http.get('/search/suggest', { params: { q, limit } }).then((r) => r.data.data);
}

export function semanticSearch(params) {
  return http.get('/search/semantic', { params }).then((r) => r.data.data);
}

export function deepPage(params) {
  return http.get('/search/deep-page', { params }).then((r) => r.data.data);
}

export function searchAdminStatus() {
  return http.get('/search/admin/status').then((r) => r.data.data);
}

export function reindexSearch() {
  return http.post('/search/admin/reindex').then((r) => r.data.data);
}

export function generateBenchData(params) {
  return http.post('/search/admin/bench/generate', null, { params }).then((r) => r.data.data);
}

export function benchStatus() {
  return http.get('/search/admin/bench/status').then((r) => r.data.data);
}

export function cancelBenchGenerate() {
  return http.post('/search/admin/bench/cancel').then((r) => r.data.data);
}

export function deleteBenchIndex() {
  return http.delete('/search/admin/bench').then((r) => r.data.data);
}
