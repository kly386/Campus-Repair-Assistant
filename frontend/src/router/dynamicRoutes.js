//动态路由挂载
import { authState, firstAccessiblePath } from '../auth/session';
//后端菜单树回来后，把菜单条目一条条注册成 Vue 路由，用户才看得见、进得去对应页面。
const viewModules = {
  //懒加载
  Dashboard: () => import('../views/Dashboard.vue'),
  StreamDashboard: () => import('../views/StreamDashboard.vue'),  //加载实时流计算大屏总览页面
  UserProfile: () => import('../views/Profile.vue'),
  Evaluations: () => import('../views/EvaluationCenter.vue'),
  Notifications: () => import('../views/Notifications.vue'),
  Diagnosis: () => import('../views/Diagnosis.vue'),
  Orders: () => import('../views/Orders.vue'),
  Dispatch: () => import('../views/Dispatch.vue'),
  Workbench: () => import('../views/Workbench.vue'),
  Schedule: () => import('../views/Schedule.vue'),
  Category: () => import('../views/Category.vue'),
  Files: () => import('../views/Files.vue'),
  Repair: () => import('../views/Repair.vue'),
  Knowledge: () => import('../views/Knowledge.vue'),
  Search: () => import('../views/Search.vue'),
  // 兼容旧库里 menu:knowledge.component = KnowledgeReview 的配置，避免落到占位页
  KnowledgeReview: () => import('../views/Knowledge.vue'),
  Users: () => import('../views/Users.vue'),
  Roles: () => import('../views/Roles.vue'),
  ErrorLogs: () => import('../views/ErrorLogs.vue'),
  OperationLogs: () => import('../views/OperationLogs.vue'),
  LoginLogs: () => import('../views/LoginLogs.vue'),
  AuditCenter: () => import('../views/AuditCenter.vue'),
  BehaviorAnalytics: () => import('../views/BehaviorAnalytics.vue')
};

let installedRouteNames = [];
let routesInstalled = false;

const BUILTIN_MENUS = [
  {
    code: 'menu:evaluation',
    name: '服务评价',
    path: '/evaluations',
    component: 'Evaluations',
    icon: 'Star',
    sortNo: 10,
    roles: ['ADMIN', 'STUDENT']
  },
  {
    code: 'menu:notifications',
    name: '消息中心',
    path: '/notifications',
    component: 'Notifications',
    icon: 'Bell',
    sortNo: 11,
    roles: ['ADMIN', 'STUDENT', 'WORKER']
  }
];

function containsMenu(menus, keys) {
  for (const code of keys) {
    if (!code) {continue;}
    for (const menu of menus || []) {
      if (menu.code === code || menu.path === code) {return true;}
      if (containsMenu(menu.children, [code])) {return true;}
    }
  }
  return false;
}

/**
 * 左侧导航兜底：数据库尚未执行菜单脚本时，也保证本人的「服务评价」「消息中心」独立页面可见。
 * 如果后端菜单里已存在对应项，则直接使用后端数据，不重复添加。
 */
export function menusWithBuiltinFallback(menus) {
  const merged = [...(menus || [])];
  const user = authState.user || {};
  const roles = new Set([user.role, ...(user.roles || [])].filter(Boolean));
  for (const item of BUILTIN_MENUS) {
    if (!item.roles.some((role) => roles.has(role))) {continue;}
    if (containsMenu(merged, [item.code, item.path])) {continue;}
    merged.push({
      id: `builtin:${item.code}`,
      code: item.code,
      name: item.name,
      path: item.path,
      component: item.component,
      icon: item.icon,
      sortNo: item.sortNo,
      builtin: true,
      children: []
    });
  }
  return merged.sort((a, b) => (a.sortNo ?? 9999) - (b.sortNo ?? 9999));
}

function flattenMenus(menus, result = []) {
  for (const menu of menus || []) {
    if (menu.children?.length) {
      flattenMenus(menu.children, result);
      continue;
    }
    if (menu.path && menu.component !== 'Layout') {result.push(menu);}
  }
  return result;
}

function normalizeChildPath(path) {
  return String(path || '').replace(/^\/+/, '');
}

/**
 * 根据后端 menus 动态挂载 Layout 子路由。
 * component 字符串映射到本地懒加载组件；未知组件使用占位页，避免整棵菜单失效。
 */
export function installDynamicRoutes(router) {
  for (const name of installedRouteNames) {
    if (router.hasRoute(name)) {router.removeRoute(name);}
  }
  installedRouteNames = [];

  const mergedMenus = menusWithBuiltinFallback(authState.menus);
  const menuRoutes = flattenMenus(mergedMenus);
  for (const menu of menuRoutes) {
    const routeName = `menu:${menu.code}`;
    const loader = viewModules[menu.component] || (() => import('../views/Placeholder.vue'));
    router.addRoute('Layout', {
      path: normalizeChildPath(menu.path),
      name: routeName,
      component: loader,
      meta: {
        title: menu.name,
        icon: menu.icon,
        permission: menu.builtin ? null : menu.code,
        requiresAuth: true
      }
    });
    installedRouteNames.push(routeName);
  }
  routesInstalled = true;
  return firstAccessiblePath(mergedMenus);
}

export function areDynamicRoutesInstalled() {
  return routesInstalled;
}

export function resetDynamicRoutes(router) {
  for (const name of installedRouteNames) {
    if (router.hasRoute(name)) {router.removeRoute(name);}
  }
  installedRouteNames = [];
  routesInstalled = false;
}