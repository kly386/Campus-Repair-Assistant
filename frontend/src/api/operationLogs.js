import http from './http';

/** 操作日志查询 API（需要 system:operation:read 权限） */

export function listOperationLogs(params = {}) {
  return http.get('/admin/logs/operations', { params }).then((r) => r.data.data);
}

export function getOperationLog(id) {
  return http.get(`/admin/logs/operations/${id}`).then((r) => r.data.data);
}

export function getOperationLogStats(params = {}) {
  return http.get('/admin/logs/operations/stats', { params }).then((r) => r.data.data);
}
