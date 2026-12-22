import http from './http';
//前端通知模块的API封装
/** 当前用户通知和未读数。 */
export function fetchNotifications() {
  return http.get('/notifications').then((r) => r.data.data);
}

/** 标记一条通知为已读。 */
export function markNotificationRead(id) {
  return http.put(`/notifications/${id}/read`).then((r) => r.data.data);
}

/** 将当前用户全部未读通知标记为已读。 */
export function markAllNotificationsRead() {
  return http.put('/notifications/read-all').then((r) => r.data.data);
}