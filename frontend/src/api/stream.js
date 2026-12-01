import http from './http';

/**
 * 实时流计算大屏总览：Flink 窗口聚合 + 超时预警结果
 * 返回结构见后端 StreamDashboardServiceImpl.overview()
 */
export function getStreamOverview() {
  return http.get('/stream/overview').then((r) => r.data);
}
