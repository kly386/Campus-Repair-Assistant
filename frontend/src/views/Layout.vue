<template>
  <el-container class="layout">
    <el-aside width="230px" class="aside">
      <div class="logo">
        <div class="logo-mark"><el-icon><Tools /></el-icon></div>
        <div>
          <strong>校园快修</strong>
          <span>服务助手</span>
        </div>
      </div>
      <el-scrollbar class="menu-scroll">
        <el-menu
          :default-active="$route.path"
          :default-openeds="openedMenus"
          router
          class="menu"
        >
          <SidebarMenu :items="menus" />
        </el-menu>
      </el-scrollbar>
    </el-aside>

    <el-container class="workspace">
      <el-header class="header">
        <div class="header-left">
          <span class="page-title">{{ currentTitle }}</span>
          <span class="page-subtitle">校园维修服务统一工作台</span>
        </div>
        <div class="header-actions">
          <el-popover v-model:visible="notificationVisible" placement="bottom-end" :width="360" trigger="click">
            <template #reference>
              <button class="notification-button" type="button" title="通知消息">
                <el-badge :value="unreadCount" :hidden="unreadCount === 0" :max="99">
                  <el-icon><Bell /></el-icon>
                </el-badge>
              </button>
            </template>
            <div class="notification-panel">
              <div class="notification-title">
                <strong>通知消息</strong>
                <div class="notification-title-actions">
                  <span>{{ unreadCount }} 条未读</span>
                  <button v-if="unreadCount > 0" class="notification-read-all" type="button"
                          @click="readAllNotifications">全部已读</button>
                </div>
              </div>
              <el-scrollbar max-height="360px">
                <button v-for="item in notifications" :key="item.id" type="button"
                        class="notification-item" :class="{ unread: !item.isRead }"
                        @click="readNotification(item)">
                  <strong>{{ item.title }}</strong>
                  <span>{{ item.content || '' }}</span>
                  <small>{{ fmtNotificationTime(item.gmtCreate) }}</small>
                </button>
                <el-empty v-if="notifications.length === 0" description="暂无通知" :image-size="60" />
              </el-scrollbar>
            </div>
          </el-popover>

          <el-dropdown v-if="user" trigger="click" @command="handleCommand">
            <span class="user-entry">
              <span class="avatar">{{ avatarText }}</span>
              <span class="user-info">
                <strong>{{ user.realName || user.username }}</strong>
                <small>{{ roleLabel }}</small>
              </span>
              <el-icon><ArrowDown /></el-icon>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>

      <el-main class="main">
        <router-view v-slot="{ Component }">
          <transition name="page" mode="out-in">
            <component :is="Component" />
          </transition>
        </router-view>
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { ArrowDown, Bell, Tools } from '@element-plus/icons-vue';
import SidebarMenu from '../components/SidebarMenu.vue';
import { logout } from '../api/auth';
import { fetchNotifications, markAllNotificationsRead, markNotificationRead } from '../api/notifications';
import { formatApiError } from '../api/http';
import { authState, clearSession } from '../auth/session';
import { menusWithBuiltinFallback, resetDynamicRoutes } from '../router/dynamicRoutes';

const route = useRoute();
const router = useRouter();
const menus = computed(() => menusWithBuiltinFallback(authState.menus));
const user = computed(() => authState.user);
const currentTitle = computed(() => route.meta.title || '工作台');
const openedMenus = computed(() => menus.value.filter((item) => item.children?.length).map((item) => item.code));
const roleLabel = computed(() => ({
  ADMIN: '系统管理员',
  STUDENT: '学生用户',
  WORKER: '维修师傅'
}[user.value?.role] || user.value?.role || '用户'));
const notificationVisible = ref(false);
const notifications = ref([]);
const unreadCount = ref(0);
let notificationTimer = null;

async function loadNotifications() {
  try {
    const data = await fetchNotifications();
    notifications.value = data.items || [];
    unreadCount.value = Number(data.unreadCount || 0);
  } catch {
    // 通知轮询失败不打断主页面。
  }
}

async function readNotification(item) {
  if (item.isRead) {return;}
  try {
    await markNotificationRead(item.id);
    item.isRead = true;
    unreadCount.value = Math.max(0, unreadCount.value - 1);
  } catch (error) {
    ElMessage.error(formatApiError(error));
  }
}

async function readAllNotifications() {
  try {
    await markAllNotificationsRead();
    notifications.value = notifications.value.map((item) => ({ ...item, isRead: true }));
    unreadCount.value = 0;
    ElMessage.success('已全部标记为已读');
  } catch (error) {
    ElMessage.error(formatApiError(error));
  }
}

const fmtNotificationTime = (time) => (time ? String(time).replace('T', ' ').slice(0, 16) : '');

const avatarText = computed(() => (user.value?.realName || user.value?.username || 'U').slice(0, 1));

onMounted(() => {
  loadNotifications();
  notificationTimer = setInterval(loadNotifications, 30000);
});

onBeforeUnmount(() => clearInterval(notificationTimer));

async function handleCommand(command) {
  if (command !== 'logout') {return;}
  try {
    await logout();
  } catch {
    // 即使服务端会话已过期，也要清除本地登录态。
  } finally {
    clearSession();
    resetDynamicRoutes(router);
    ElMessage.success('已退出登录');
    router.replace('/login');
  }
}
</script>

<style scoped>
.layout { height: 100vh; background: #f4f9fe; }
.aside {
  display: flex;
  flex-direction: column;
  background: linear-gradient(180deg, #f8fcff 0%, #eef7ff 100%);
  border-right: 1px solid #dfeefa;
  box-shadow: 8px 0 24px rgba(88, 133, 170, .06);
}
.logo {
  height: 74px;
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 0 22px;
  border-bottom: 1px solid #e6f1fa;
}
.logo-mark {
  width: 38px;
  height: 38px;
  display: grid;
  place-items: center;
  border-radius: 12px;
  color: #fff;
  font-size: 20px;
  background: linear-gradient(135deg, #4a9ce9, #5fc3bd);
  box-shadow: 0 7px 16px rgba(74, 156, 233, .25);
}
.logo strong { display: block; color: #24445f; font-size: 17px; line-height: 1.1; }
.logo span { display: block; margin-top: 3px; color: #8ca2b5; font-size: 11px; letter-spacing: 2px; }
.menu-scroll { flex: 1; }
.menu {
  border-right: none;
  background: transparent;
  padding: 10px 12px;
}
.menu :deep(.el-menu-item),
.menu :deep(.el-sub-menu__title) {
  height: 46px;
  margin-bottom: 5px;
  border-radius: 11px;
  color: #587089;
}
.menu :deep(.el-menu-item:hover),
.menu :deep(.el-sub-menu__title:hover) { background: #eaf4fd; color: #327fc6; }
.menu :deep(.el-menu-item.is-active) {
  color: #2f7fc8;
  font-weight: 600;
  background: linear-gradient(90deg, #e1f1ff, #edf9fa);
  box-shadow: inset 3px 0 0 #4b9be6;
}
.workspace { min-width: 0; }
.header {
  height: 74px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 26px;
  background: rgba(255, 255, 255, .9);
  border-bottom: 1px solid #e6f0f8;
  backdrop-filter: blur(8px);
}
.header-left { display: flex; flex-direction: column; gap: 4px; }
.page-title { color: #24445f; font-size: 19px; font-weight: 700; }
.page-subtitle { color: #94a5b5; font-size: 12px; }

.header-actions { display: flex; align-items: center; gap: 8px; }
.notification-button {
  width: 38px;
  height: 38px;
  border: 1px solid #dfeefa;
  border-radius: 11px;
  background: #f7fbff;
  color: #50708d;
  cursor: pointer;
  display: grid;
  place-items: center;
  font-size: 18px;
}
.notification-button:hover { background: #eaf4fd; color: #2f7fc8; }
.notification-title { display: flex; justify-content: space-between; align-items: center; padding: 4px 4px 12px; color: #304d66; }
.notification-title span { color: #8a9caf; font-size: 12px; }
.notification-title-actions { display: flex; align-items: center; gap: 8px; }
.notification-read-all {
  border: 0;
  background: transparent;
  color: #2f7fc8;
  font-size: 12px;
  cursor: pointer;
  padding: 0;
}
.notification-read-all:hover { text-decoration: underline; }
.notification-item {
  width: 100%;
  border: 0;
  border-bottom: 1px solid #edf3f8;
  background: #fff;
  padding: 11px 8px;
  text-align: left;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.notification-item:hover { background: #f5faff; }
.notification-item.unread { background: #edf7ff; }
.notification-item strong { color: #365873; font-size: 13px; }
.notification-item span { color: #71869a; font-size: 12px; line-height: 1.5; }
.notification-item small { color: #a0adba; font-size: 11px; }
.user-entry {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 10px;
  border-radius: 12px;
  cursor: pointer;
  transition: background .2s;
}
.user-entry:hover { background: #f0f7fd; }
.avatar {
  width: 36px;
  height: 36px;
  display: grid;
  place-items: center;
  border-radius: 50%;
  color: #fff;
  font-weight: 700;
  background: linear-gradient(135deg, #5b9fe0, #65c0b9);
}
.user-info { display: flex; flex-direction: column; line-height: 1.25; }
.user-info strong { color: #304d66; font-size: 13px; }
.user-info small { color: #8fa2b4; font-size: 11px; }
.main { padding: 22px 26px; overflow-y: auto; }
.page-enter-active, .page-leave-active { transition: opacity .18s ease, transform .18s ease; }
.page-enter-from { opacity: 0; transform: translateY(6px); }
.page-leave-to { opacity: 0; transform: translateY(-4px); }
</style>
