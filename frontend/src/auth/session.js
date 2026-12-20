import { reactive } from 'vue';

const ACCESS_TOKEN_KEY = 'accessToken';//访问后端接口的凭证
const LEGACY_TOKEN_KEY = 'token';  //旧token 兼容
const REFRESH_TOKEN_KEY = 'refreshToken';//accessToken刷新访问后端接口的凭证
const USER_KEY = 'user';
const PERMISSIONS_KEY = 'permissions:v2';
const MENUS_KEY = 'menus:v2';  //菜单树
const FINGERPRINT_KEY = 'clientFingerprint';//

function readJson(key, fallback) {
  try {
    const value = localStorage.getItem(key);
    return value ? JSON.parse(value) : fallback; //转换成对象/数组
  } catch {
    return fallback;
  }
}

function readUser() {
  const user = readJson(USER_KEY, null);
  return user && typeof user === 'object' ? user : null;
}
//vue3响应式对象，存储当前登录状态和用户信息
export const authState = reactive({
  accessToken: localStorage.getItem(ACCESS_TOKEN_KEY) || localStorage.getItem(LEGACY_TOKEN_KEY) || '',
  refreshToken: localStorage.getItem(REFRESH_TOKEN_KEY) || '',
  user: readUser(),
  permissions: readJson(PERMISSIONS_KEY, []),
  menus: readJson(MENUS_KEY, []),
  routesReady: false
});
//整理权限
function normalizePermissionList(permissions) {
  if (Array.isArray(permissions)) {return permissions.filter(Boolean);}
  if (permissions instanceof Set) {return [...permissions];}
  return [];
}

/**
 * 保存后端统一登录结果。 data是后端 `LoginResult` 返回的数据
 * 兼容后端同时返回 token/accessToken 的过渡期协议。
 */
export function setSession(data = {}) {
  const accessToken = data.accessToken || data.token || authState.accessToken;//访问令牌
  const refreshToken = data.refreshToken || authState.refreshToken;//刷新令牌
  const permissions = normalizePermissionList(data.permissions); //整理权限
  const menus = Array.isArray(data.menus) ? data.menus : [];
  //组装前端user
  const user = {
    userId: data.userId ?? authState.user?.userId,  //？？只有前面是 `null` 或 `undefined` 时才使用后面的值
    username: data.username || authState.user?.username || '',  // ||前面是假值，通常使用后面的值
    realName: data.realName || authState.user?.realName || '',
    role: data.role || authState.user?.role || '',
    roles: Array.isArray(data.roles) ? data.roles : authState.user?.roles || [],
    phone: data.phone ?? authState.user?.phone,
    email: data.email ?? authState.user?.email
  };
  //更新当前运行状态
  authState.accessToken = accessToken;
  authState.refreshToken = refreshToken;
  authState.user = user;
  authState.permissions = permissions;
  authState.menus = menus;
  authState.routesReady = false;  //权限或菜单发生变化，旧动态路由不能完全信任，需要重新构建。
  //写入 localStorage
  localStorage.setItem(ACCESS_TOKEN_KEY, accessToken);
  localStorage.setItem(LEGACY_TOKEN_KEY, accessToken);
  localStorage.setItem(REFRESH_TOKEN_KEY, refreshToken);
  localStorage.setItem(USER_KEY, JSON.stringify(user));  //数组无法直接存储，json.stringify转换成json对象才能存储
  localStorage.setItem(PERMISSIONS_KEY, JSON.stringify(permissions));
  localStorage.setItem(MENUS_KEY, JSON.stringify(menus));
}

/** 刷新 /user/me 后补全用户资料和权限，不覆盖 Token。 */
export function updateProfile(profile = {}) {
  setSession({
    accessToken: authState.accessToken,
    refreshToken: authState.refreshToken,
    userId: profile.userId,
    username: profile.username,
    realName: profile.realName,
    role: profile.role,
    roles: profile.roles,
    permissions: profile.permissions,
    menus: profile.menus,
    phone: profile.phone,
    email: profile.email
  });
}
 //退出登录
export function clearSession() {
  //1.清空内存
  authState.accessToken = '';
  authState.refreshToken = '';
  authState.user = null;
  authState.permissions = [];
  authState.menus = [];
  authState.routesReady = false;
  //2.删除浏览器数据
  localStorage.removeItem(ACCESS_TOKEN_KEY);
  localStorage.removeItem(LEGACY_TOKEN_KEY);
  localStorage.removeItem(REFRESH_TOKEN_KEY);
  localStorage.removeItem(USER_KEY);
  localStorage.removeItem(PERMISSIONS_KEY);
  localStorage.removeItem(MENUS_KEY);
  localStorage.removeItem('permissions');
  localStorage.removeItem('menus');
}
//给请求拦截器使用
export function getAccessToken() {
  return authState.accessToken || localStorage.getItem(ACCESS_TOKEN_KEY) || '';
}

export function getRefreshToken() {
  return authState.refreshToken || localStorage.getItem(REFRESH_TOKEN_KEY) || '';
}

/** 稳定的客户端指纹，登录、刷新和所有业务请求必须保持一致。 */
export function getClientFingerprint() {
  let fingerprint = localStorage.getItem(FINGERPRINT_KEY);
  if (!fingerprint) {
    fingerprint = globalThis.crypto?.randomUUID?.()
      || `fp-${Date.now()}-${Math.random().toString(36).slice(2)}`;
    localStorage.setItem(FINGERPRINT_KEY, fingerprint);
  }
  return fingerprint;
}

export function hasPermission(required, mode = 'any') {
  if (!required) {return true;}
  //统一成数组
  const requiredList = Array.isArray(required) ? required.filter(Boolean) : [required];
  if (requiredList.length === 0) {return true;}
  //超级权限，*:* 表示所有资源的全部权限
  const granted = new Set(authState.permissions || []);
  if (granted.has('*:*')) {return true;}
  return mode === 'all'
    ? requiredList.every((permission) => granted.has(permission))//all模式，必须全部返回true
    : requiredList.some((permission) => granted.has(permission));//any模式，只要返回一个即可
}

/** 递归找到菜单树中第一个可访问叶子路由。 */
export function firstAccessiblePath(menus = authState.menus) {
  for (const menu of menus || []) {
    if (menu.children?.length) {
      const childPath = firstAccessiblePath(menu.children);
      if (childPath) {return childPath;}
    }
    if (menu.path && menu.component !== 'Layout') {return menu.path;}
  }
  return '';
}
