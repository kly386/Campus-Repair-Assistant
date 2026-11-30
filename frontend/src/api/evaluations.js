import http from './http';

/** 学生提交服务评价（一单一评）。 */
export function submitEvaluation(data) {
  return http.post('/evaluations', data).then((r) => r.data.data);
}

/** 查询某工单的评价，未评价时为 null。 */
export function fetchOrderEvaluation(orderId) {
  return http.get(`/evaluations/order/${orderId}`).then((r) => r.data.data);
}
