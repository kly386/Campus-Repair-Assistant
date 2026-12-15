// 引入配置好的 http 实例
import http from './http';

/**
 * 把后端的接口封装成函数，页面组件直接调用这个函数即可
 * 实时流计算大屏总览：Flink 窗口聚合 + 超时预警结果
 * 返回结构见后端 StreamDashboardServiceImpl.overview()
 */
export function getStreamOverview() {
  return http.get('/stream/overview').then((r) => r.data);
}
 