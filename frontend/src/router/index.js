//整个前端的**路由保安 + 页面调度员**。
import { createRouter, createWebHistory } from 'vue-router';
import Layout from '../views/Layout.vue';
import Forbidden from '../views/Forbidden.vue';
import { me } from '../api/auth';
import {
  authState,
  clearSession,
  firstAccessiblePath,
  getAccessToken,
  hasPermission,
  updateProfile
} from '../auth/session';
import {
  areDynamicRoutesInstalled,
  installDynamicRoutes,
  resetDynamicRoutes
} from './dynamicRoutes';
//基础路由
const routes = [
  { path: '/login', name: 'Login', component: () => import('../views/Login.vue'), meta: { public: true } },
  { path: '/register', name: 'Register', component: () => import('../views/Register.vue'), meta: { public: true } },
  { path: '/forgot-password', name: 'ForgotPassword', component: () => import('../views/ForgotPassword.vue'), meta: { public: true } },
  {
    path: '/',
    name: 'Layout',
    component: Layout,
    meta: { requiresAuth: true },
    children: [
      // 文档知识库为静态子路由：不进菜单 SQL，从知识库页面入口进入
      {
        path: 'knowledge/documents',
        name: 'KnowledgeDocuments',
        component: () => import('../views/KnowledgeDocuments.vue'),
        meta: { permission: 'knowledge:manage', title: '文档知识库', requiresAuth: true }
      }
    ]
  },
  { path: '/403', name: 'Forbidden', component: Forbidden, meta: { requiresAuth: true } },//403禁止访问页面
  { path: '/:pathMatch(.*)*', name: 'NotFound', component: Forbidden }
];

const router = createRouter({
  history: createWebHistory(),
  routes
});
//防止并发重复请求用户信息
let profilePromise = null;
let profileLoadedThisBoot = false;

async function ensureProfileAndRoutes() {
  if (!getAccessToken()) {return false;}
  // 每次应用启动都重新拉取资料，修复历史菜单缓存或后台权限名称变更。
  if (!profileLoadedThisBoot || !authState.permissions?.length || !authState.menus?.length) {
    profilePromise ||= me().then((profile) => {
      updateProfile(profile);
      profileLoadedThisBoot = true;
      return profile;
    }).finally(() => {
      profilePromise = null;
    });
    await profilePromise;
  }
  if (!areDynamicRoutesInstalled()) {installDynamicRoutes(router);}
  return true;
}

/** 登录成功或 Token 刷新后重建动态路由。 */
export async function rebuildRoutes() {
  resetDynamicRoutes(router);
  return installDynamicRoutes(router);
}

router.beforeEach(async (to) => {
  //访问公开页面时，检查是否有token
  const token = getAccessToken();
  if (to.meta.public) {
    if (!token) {return true;}
    try {
      await ensureProfileAndRoutes();
      return firstAccessiblePath() || '/403';
    } catch {
      return true;
    }
  }
  //访问受保护页面但是没登陆
  if (!token) {
    return { path: '/login', query: { redirect: to.fullPath } };
  }

  try {
    await ensureProfileAndRoutes();
  } catch {
    clearSession();
    resetDynamicRoutes(router);
    return { path: '/login', query: { redirect: to.fullPath } };
  }
  //访问根路径
  if (to.path === '/') {return firstAccessiblePath() || '/403';}
  if (to.path === '/403') {return true;}
  if (to.name === 'NotFound' || to.matched.length === 0) {
    resetDynamicRoutes(router);
    installDynamicRoutes(router);
    const resolved = router.resolve(to.fullPath);
    if (resolved.matched.length > 0 && resolved.name !== 'NotFound') {
      return to.fullPath;
    }
    return firstAccessiblePath() || '/403';
  }
  //访问受保护页面但是没有权限
  if (to.meta.permission && !hasPermission(to.meta.permission)) {return '/403';}
  return true;
});

export default router;
