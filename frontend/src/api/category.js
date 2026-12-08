import http from './http';

/** 故障类别管理 API（后端统一 ApiResponse 包裹，这里直接取 data） */

export function listCategories() {
  return http.get('/categories').then((r) => r.data.data);
}

export function getCategory(id) {
  return http.get(`/categories/${id}`).then((r) => r.data.data);
}

export function createCategory(payload) {
  return http.post('/categories', payload).then((r) => r.data.data);
}

export function updateCategory(id, payload) {
  return http.put(`/categories/${id}`, payload).then((r) => r.data.data);
}

export function deleteCategory(id) {
  return http.delete(`/categories/${id}`).then((r) => r.data.data);
}
