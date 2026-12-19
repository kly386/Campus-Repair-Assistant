import http from './http';

/**
 * AI 智能解析：文本 + 拍照 -> 分类/楼栋/房间/紧急度/时间/字段证据
 * formData: text(故障描述) + images(照片，可多个)
 */
export function parseRepair(formData) {
  return http.post('/orders/parse', formData, { timeout: 150000 }).then((r) => r.data);
}

/** 创建工单。 */
export function createOrder(data) {
  return http.post('/orders', data).then((r) => r.data);
}

/** 查询工单详情。 */
export function getOrder(id) {
  return http.get(`/orders/${id}`).then((r) => r.data);
}

/** 更新工单基础信息。 */
export function updateOrder(data) {
  return http.put('/orders', data).then((r) => r.data);
}

export function listOrdersByStudent(studentId) {
  return http.get(`/orders/student/${studentId}`).then((r) => r.data);
}

export function listOrdersByStatus(status) {
  return http.get(`/orders/status/${status}`).then((r) => r.data);
}

/** 当前登录用户可见的工单列表。 */
export function fetchMyOrders() {
  return http.get('/orders/my').then((r) => r.data);
}

/** 工单当前状态、允许下一步和完整进度日志。 */
export function fetchOrderProgress(id) {
  return http.get(`/orders/${id}/progress`).then((r) => r.data);
}

/**
 * 执行状态流转。
 * payload: { targetStatus, idempotencyKey, expectedVersion, result?, remark? }
 */
export function transitionOrder(id, payload) {
  return http.put(`/orders/${id}/status`, payload).then((r) => r.data);
}
