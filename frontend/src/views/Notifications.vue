<template>
  <div class="notification-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">消息中心</h2>
        <p class="page-subtitle">工单进度变更与评价提醒等站内通知，未读 {{ unreadCount }} 条</p>
      </div>
      <div class="header-actions">
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button type="primary" :disabled="unreadCount === 0" @click="readAll">全部已读</el-button>
      </div>
    </div>

    <el-card shadow="never" class="content-card">
      <div class="toolbar">
        <el-radio-group v-model="typeFilter" @change="applyFilter">
          <el-radio-button value="">全部</el-radio-button>
          <el-radio-button value="ORDER_STATUS">工单进度</el-radio-button>
          <el-radio-button value="EVALUATION">评价提醒</el-radio-button>
        </el-radio-group>
        <el-checkbox v-model="unreadOnly" @change="applyFilter">只看未读</el-checkbox>
      </div>

      <el-empty v-if="!visibleItems.length" description="暂无通知" :image-size="80" />
      <div v-else class="notice-list">
        <div v-for="item in visibleItems" :key="item.id" class="notice-item" :class="{ unread: !item.isRead }">
          <div class="notice-main">
            <div class="notice-head">
              <el-tag :type="typeTag(item.type)" size="small" effect="plain">{{ typeText(item.type) }}</el-tag>
              <strong class="notice-title">{{ item.title }}</strong>
              <span v-if="!item.isRead" class="dot" />
            </div>
            <p class="notice-content">{{ item.content || '—' }}</p>
            <span class="notice-time">{{ fmtTime(item.gmtCreate) }}</span>
          </div>
          <el-button v-if="!item.isRead" size="small" type="primary" plain @click="markRead(item)">标记已读</el-button>
          <el-tag v-else type="info" size="small">已读</el-tag>
        </div>
      </div>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { fetchNotifications, markAllNotificationsRead, markNotificationRead } from '../api/notifications';
import { formatApiError } from '../api/http';

const TYPE_TEXT = { ORDER_STATUS: '工单进度', EVALUATION: '评价提醒' };
const TYPE_TAG = { ORDER_STATUS: 'primary', EVALUATION: 'success' };

const loading = ref(false);
const items = ref([]);
const unreadCount = ref(0);
const typeFilter = ref('');
const unreadOnly = ref(false);
//前端过滤
const visibleItems = computed(() => items.value.filter((item) => {
  if (unreadOnly.value && item.isRead) { return false; }
  if (typeFilter.value && item.type !== typeFilter.value) { return false; }
  return true;
}));
//工具函数
function fmtTime(t) { return t ? String(t).replace('T', ' ').slice(0, 16) : '—'; }
function typeText(v) { return TYPE_TEXT[v] || v || '通知'; }
function typeTag(v) { return TYPE_TAG[v] || ''; }
function applyFilter() { /* 过滤由 computed 完成 */ }
//加载通知
async function load() {
  loading.value = true;
  try {
    const data = await fetchNotifications();
    items.value = data.items || [];
    unreadCount.value = Number(data.unreadCount || 0);
  } catch (error) {
    ElMessage.error('通知加载失败：' + formatApiError(error));
  } finally {
    loading.value = false;
  }
}
//单条已读
async function markRead(item) {
  if (item.isRead) { return; }
  try {
    await markNotificationRead(item.id);
    item.isRead = true;
    unreadCount.value = Math.max(0, unreadCount.value - 1);
  } catch (error) {
    ElMessage.error(formatApiError(error));
  }
}
//全部已读
async function readAll() {
  try {
    await markAllNotificationsRead();
    items.value = items.value.map((item) => ({ ...item, isRead: true }));
    unreadCount.value = 0;
    ElMessage.success('已全部标记为已读');
  } catch (error) {
    ElMessage.error(formatApiError(error));
  }
}

onMounted(load);//加载页面时，初始化通知数据
</script>

<style scoped>
.notification-page { max-width: 1100px; }
.page-header { display: flex; justify-content: space-between; align-items: flex-end; gap: 16px; margin-bottom: 16px; }
.page-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2d3d; }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: #8a97a6; }
.header-actions { display: flex; gap: 8px; }
.content-card { border: 1px solid #e9edf3; border-radius: 8px; }
.content-card :deep(.el-card__body) { padding: 16px 20px 20px; }
.toolbar { display: flex; justify-content: space-between; align-items: center; gap: 12px; margin-bottom: 14px; }
.notice-list { display: flex; flex-direction: column; }
.notice-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 14px 12px;
  border-bottom: 1px solid #eef3f8;
}
.notice-item.unread { background: #f4faff; }
.notice-main { flex: 1; min-width: 0; }
.notice-head { display: flex; align-items: center; gap: 8px; }
.notice-title { color: #2f4a63; font-size: 14px; }
.dot { width: 8px; height: 8px; border-radius: 50%; background: #f56c6c; }
.notice-content { margin: 6px 0 4px; color: #61788d; font-size: 13px; line-height: 1.5; }
.notice-time { color: #9aa9b7; font-size: 12px; }
@media (max-width: 900px) {
  .page-header, .toolbar { flex-direction: column; align-items: stretch; }
}
</style>
