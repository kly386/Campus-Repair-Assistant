import http from './http';

/** 行为分析总览（需要 system:behavior:read 权限） */
export function getBehaviorOverview(days = 7) {
  return http
    .get('/admin/analytics/behavior/overview', { params: { days } })
    .then((resp) => resp.data?.data || {});
}
