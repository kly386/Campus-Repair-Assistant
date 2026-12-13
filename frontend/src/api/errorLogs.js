import http from './http';

/** 异常日志查询 API（需要 system:error:read 权限） */

export function listErrorLogs(params = {}) {
  return http.get('/admin/logs/errors', { params }).then((r) => r.data.data);
}

export function getErrorLog(id) {
  return http.get(`/admin/logs/errors/${id}`).then((r) => r.data.data);
}

export function getErrorLogStats(params = {}) {
  return http.get('/admin/logs/errors/stats', { params }).then((r) => r.data.data);
}
