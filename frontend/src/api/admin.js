import http from './http';

/** 用户 / 角色 / 权限管理 API（后端统一 ApiResponse 包裹）
 * 用于管理用户、角色、权限等系统资源。向哪个后端接口发什么请求
*/
//获取用户列表  params拼成查询字符串，如 pageNum, pageSize
export function listUsers(params = {}) {
  return http.get('/admin/users', { params }).then((r) => r.data.data);
}
//更新用户信息 payload请求发送体
export function updateUser(id, payload) {
  return http.put(`/admin/users/${id}`, payload).then((r) => r.data.data);
}
//为用户分配角色
export function assignUserRoles(id, roleIds) {
  return http.put(`/admin/users/${id}/roles`, { roleIds }).then((r) => r.data);//完整的 ApiResponse
}
//锁定用户
export function lockUser(id, minutes = 10) {
  return http.post(`/admin/users/${id}/lock`, { minutes }).then((r) => r.data);
}
//解锁用户
export function unlockUser(id) {
  return http.post(`/admin/users/${id}/unlock`).then((r) => r.data);
}
//获取角色列表
export function listRoles() {
  return http.get('/admin/roles').then((r) => r.data.data);
}
//新增角色
export function createRole(payload) {
  return http.post('/admin/roles', payload).then((r) => r.data.data);
}
//修改角色
export function updateRole(id, payload) {
  return http.put(`/admin/roles/${id}`, payload).then((r) => r.data.data);
}
//删除角色
export function deleteRole(id) {
  return http.delete(`/admin/roles/${id}`).then((r) => r.data);
}
//获取权限列表
export function listPermissions() {
  return http.get('/admin/permissions').then((r) => r.data.data);
}
//新增权限
export function createPermission(payload) {
  return http.post('/admin/permissions', payload).then((r) => r.data.data);
}
//修改权限
export function updatePermission(id, payload) {
  return http.put(`/admin/permissions/${id}`, payload).then((r) => r.data.data);
}
//删除权限
export function deletePermission(id) {
  return http.delete(`/admin/permissions/${id}`).then((r) => r.data);
}
//获取角色的权限列表
export function getRolePermissionIds(roleId) {
  return http.get(`/admin/roles/${roleId}/permissions`).then((r) => r.data.data);
}
//为角色分配权限
export function assignRolePermissions(roleId, permissionIds) {
  return http.put(`/admin/roles/${roleId}/permissions`, { permissionIds }).then((r) => r.data);
}
