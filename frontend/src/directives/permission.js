import { hasPermission } from '../auth/session';
//**给页面元素加一个权限开关。当前用户没有指定权限时，把这个按钮或元素藏起来；
// //但这只是为了界面好看、减少误操作，真正能不能执行，还是后端说了算。**

//el: 绑定的元素，binding: 指令对象
//<button v-permission="'order:create'"> el：button元素 binding：{value: 'order:create', modifiers: {all: false}}
function applyPermission(el, binding) {
  const mode = binding.modifiers.all ? 'all' : 'any';
  const allowed = hasPermission(binding.value, mode);
  if (!el.dataset.permissionDisplay) {
    el.dataset.permissionDisplay = el.style.display || '__empty__';
  }
  //根据权限设置元素的显示状态，隐藏或显示
  el.style.display = allowed
    ? (el.dataset.permissionDisplay === '__empty__' ? '' : el.dataset.permissionDisplay)
    : 'none';
  el.setAttribute('aria-hidden', allowed ? 'false' : 'true');
}

/**自定义指令v-开头
 * v-permission 指令。
 *
 * 用法：
 *   v-permission="'order:create'"
 *   v-permission="['system:user:lock', 'system:user:unlock']"
 *   v-permission.all="['order:read', 'order:update']"
 *
 * 后端仍会做接口级校验，本指令只负责前端展示层控制。
 */
//指令执行时间
export const permissionDirective = {
  mounted: applyPermission,//初次绑定元素时执行
  updated: applyPermission//绑定元素所在组件更新时执行
};

export default permissionDirective;