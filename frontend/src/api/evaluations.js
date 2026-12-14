import http from './http';

/** 学生提交服务评价（一单一评）。 */
export function submitEvaluation(data) {
  return http.post('/evaluations', data).then((r) => r.data.data);
}

/** 查询某工单的评价，未评价时为 null。 */
export function fetchOrderEvaluation(orderId) {
  return http.get(`/evaluations/order/${orderId}`).then((r) => r.data.data);
}

/** 待评价工单：已完成且当前学生尚未评价。 */
export function fetchPendingEvaluations() {
  return http.get('/evaluations/pending').then((r) => r.data.data || []);
}

/** 当前学生已提交的评价记录。 */
export function fetchMyEvaluations() {
  return http.get('/evaluations/my').then((r) => r.data.data || []);
}

/** 我在评价后回流生成的知识候选及审核状态。 */
export function fetchMyKnowledgeCandidates() {
  return http.get('/evaluations/candidates').then((r) => r.data.data || []);
}
