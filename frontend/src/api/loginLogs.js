import http from './http';

/** 登录日志查询 API（需要 system:login:read 权限） */

export function listLoginLogs(params = {}) {
  return http.get('/admin/logs/logins', { params }).then((r) => r.data.data);
}

export function getLoginLogStats(params = {}) {
  return http.get('/admin/logs/logins/stats', { params }).then((r) => r.data.data);
}
