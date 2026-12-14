<template>
  <div class="audit-center-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">审计中心</h2>
        <p class="page-subtitle">统一查看异常、操作与登录日志概览，按用户 / IP / 时间 / 接口 / 错误码下钻</p>
      </div>
      <div class="header-actions">
        <el-button v-permission="'menu:system:behavior'" @click="go('/system/behavior')">行为分析</el-button>
        <el-button :loading="loading" @click="loadAll">刷新</el-button>
      </div>
    </div>

    <div class="audit-grid">
      <el-card shadow="never" class="audit-card" v-loading="loading">
        <div class="card-head">
          <div class="card-title">
            <el-icon class="card-icon danger"><Warning /></el-icon>
            异常日志
          </div>
          <el-button type="primary" link @click="go('/system/error-logs')">进入</el-button>
        </div>
        <div class="metric-row">
          <div class="metric">
            <div class="metric-label">匹配总数</div>
            <div class="metric-value">{{ errorStats.total ?? '-' }}</div>
          </div>
          <div class="metric">
            <div class="metric-label">今日新增</div>
            <div class="metric-value danger">{{ errorStats.today ?? '-' }}</div>
          </div>
        </div>
        <div class="card-foot">
          近 7 天高频错误：{{ topErrorText }}
        </div>
      </el-card>

      <el-card shadow="never" class="audit-card" v-loading="loading">
        <div class="card-head">
          <div class="card-title">
            <el-icon class="card-icon primary"><Document /></el-icon>
            操作日志
          </div>
          <el-button type="primary" link @click="go('/system/operation-logs')">进入</el-button>
        </div>
        <div class="metric-row">
          <div class="metric">
            <div class="metric-label">匹配总数</div>
            <div class="metric-value">{{ operationStats.total ?? '-' }}</div>
          </div>
          <div class="metric">
            <div class="metric-label">今日失败</div>
            <div class="metric-value danger">{{ operationStats.todayFailures ?? '-' }}</div>
          </div>
        </div>
        <div class="card-foot">
          近 7 天高频接口：{{ topApiText }}
        </div>
      </el-card>

      <el-card shadow="never" class="audit-card" v-loading="loading">
        <div class="card-head">
          <div class="card-title">
            <el-icon class="card-icon success"><Key /></el-icon>
            登录日志
          </div>
          <el-button type="primary" link @click="go('/system/login-logs')">进入</el-button>
        </div>
        <div class="metric-row">
          <div class="metric">
            <div class="metric-label">今日成功</div>
            <div class="metric-value success">{{ loginStats.todaySuccess ?? '-' }}</div>
          </div>
          <div class="metric">
            <div class="metric-label">今日失败</div>
            <div class="metric-value danger">{{ loginStats.todayFailure ?? '-' }}</div>
          </div>
        </div>
        <div class="card-foot">
          近 7 天失败最多 IP：{{ topLoginIpText }}
        </div>
      </el-card>
    </div>

    <el-card shadow="never" class="content-card">
      <div class="card-title" style="margin-bottom: 12px">近 7 天趋势</div>
      <el-table :data="trendRows" size="small" empty-text="暂无日志数据">
        <el-table-column prop="day" label="日期" width="140" />
        <el-table-column label="异常" width="140" align="right">
          <template #default="{ row }">{{ row.errors }}</template>
        </el-table-column>
        <el-table-column label="操作成功" width="140" align="right">
          <template #default="{ row }">{{ row.operationSuccess }}</template>
        </el-table-column>
        <el-table-column label="操作失败" width="140" align="right">
          <template #default="{ row }">{{ row.operationFailure }}</template>
        </el-table-column>
        <el-table-column label="登录成功" width="140" align="right">
          <template #default="{ row }">{{ row.loginSuccess }}</template>
        </el-table-column>
        <el-table-column label="登录失败" align="right">
          <template #default="{ row }">{{ row.loginFailure }}</template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { Document, Key, Warning } from '@element-plus/icons-vue';
import { getErrorLogStats } from '../api/errorLogs';
import { getOperationLogStats } from '../api/operationLogs';
import { getLoginLogStats } from '../api/loginLogs';

const router = useRouter();
const loading = ref(false);

const errorStats = reactive({ total: 0, today: 0, topCodes: [], daily: [] });
const operationStats = reactive({ total: 0, today: 0, todayFailures: 0, topApis: [], daily: [] });
const loginStats = reactive({
  total: 0,
  todaySuccess: 0,
  todayFailure: 0,
  topFailureIps: [],
  topFailureReasons: [],
  daily: []
});

const topErrorText = computed(() => {
  const first = errorStats.topCodes?.[0];
  return first ? `${first.errorCode}（${first.count} 次）` : '-';
});
const topApiText = computed(() => {
  const first = operationStats.topApis?.[0];
  return first ? `${first.apiCode}（${first.count} 次）` : '-';
});
const topLoginIpText = computed(() => {
  const first = loginStats.topFailureIps?.[0];
  return first ? `${first.ip}（${first.count} 次）` : '-';
});

const trendRows = computed(() => {
  const days = new Map();
  const ensure = (day) => {
    if (!days.has(day)) {
      days.set(day, {
        day,
        errors: 0,
        operationSuccess: 0,
        operationFailure: 0,
        loginSuccess: 0,
        loginFailure: 0
      });
    }
    return days.get(day);
  };
  for (const item of errorStats.daily || []) {ensure(item.day).errors = item.count || 0;}
  for (const item of operationStats.daily || []) {
    const row = ensure(item.day);
    row.operationSuccess = item.success || 0;
    row.operationFailure = item.failure || 0;
  }
  for (const item of loginStats.daily || []) {
    const row = ensure(item.day);
    row.loginSuccess = item.success || 0;
    row.loginFailure = item.failure || 0;
  }
  return [...days.values()].sort((a, b) => String(a.day).localeCompare(String(b.day)));
});

async function loadAll() {
  loading.value = true;
  const tasks = [
    getErrorLogStats().then((data) => Object.assign(errorStats, data || {})).catch(() => {}),
    getOperationLogStats().then((data) => Object.assign(operationStats, data || {})).catch(() => {}),
    getLoginLogStats().then((data) => Object.assign(loginStats, data || {})).catch(() => {})
  ];
  await Promise.allSettled(tasks);
  loading.value = false;
}

function go(path) {
  router.push(path);
}

onMounted(loadAll);
</script>

<style scoped>
.audit-center-page { max-width: 1400px; }
.page-header { display: flex; align-items: flex-start; justify-content: space-between; margin-bottom: 16px; }
.page-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2d3d; }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: #8a97a6; }
.header-actions { display: flex; gap: 8px; }
.audit-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 16px; margin-bottom: 16px; }
.audit-card { border: 1px solid #e9edf3; border-radius: 8px; }
.card-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; }
.card-title { display: flex; align-items: center; gap: 8px; font-size: 15px; font-weight: 600; color: #1f2d3d; }
.card-icon { font-size: 18px; }
.card-icon.danger { color: #f56c6c; }
.card-icon.primary { color: #409eff; }
.card-icon.success { color: #67c23a; }
.metric-row { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.metric-label { font-size: 12px; color: #8a97a6; }
.metric-value { margin-top: 6px; font-size: 26px; font-weight: 600; color: #1f2d3d; }
.metric-value.success { color: #67c23a; }
.metric-value.danger { color: #f56c6c; }
.card-foot { margin-top: 16px; padding-top: 12px; border-top: 1px dashed #e9edf3; font-size: 12px; color: #8a97a6; }
.content-card { border: 1px solid #e9edf3; border-radius: 8px; }

@media (max-width: 1100px) {
  .audit-grid { grid-template-columns: 1fr; }
}
</style>
