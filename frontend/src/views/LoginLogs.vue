<template>
  <div class="login-logs-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">登录日志</h2>
        <p class="page-subtitle">记录登录账号、IP、方式、时间段与成功/失败原因，用于审计和攻击识别</p>
      </div>
      <div class="header-actions">
        <el-button :loading="loading" @click="reload">刷新</el-button>
      </div>
    </div>

    <div class="stat-grid">
      <el-card shadow="never" class="stat-card">
        <div class="stat-label">匹配总数</div>
        <div class="stat-value">{{ stats.total ?? '-' }}</div>
      </el-card>
      <el-card shadow="never" class="stat-card">
        <div class="stat-label">今日成功</div>
        <div class="stat-value success">{{ stats.todaySuccess ?? '-' }}</div>
      </el-card>
      <el-card shadow="never" class="stat-card">
        <div class="stat-label">今日失败</div>
        <div class="stat-value danger">{{ stats.todayFailure ?? '-' }}</div>
      </el-card>
      <el-card shadow="never" class="stat-card">
        <div class="stat-label">近 7 天失败最多 IP</div>
        <div class="stat-value small">{{ topIpText }}</div>
      </el-card>
    </div>

    <el-card shadow="never" class="content-card">
      <div class="toolbar">
        <el-input v-model="filters.keyword" class="search-input" placeholder="账号 / IP / UA / 失败原因"
                  clearable @keyup.enter="search">
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-select v-model="filters.loginType" placeholder="全部方式" clearable style="width: 140px">
          <el-option label="密码登录" value="PASSWORD" />
          <el-option label="短信登录" value="SMS" />
          <el-option label="邮箱登录" value="EMAIL" />
          <el-option label="微信登录" value="WECHAT" />
          <el-option label="刷新令牌" value="REFRESH" />
        </el-select>
        <el-select v-model="filters.success" placeholder="全部结果" clearable style="width: 130px">
          <el-option label="成功" :value="true" />
          <el-option label="失败" :value="false" />
        </el-select>
        <el-input v-model="filters.userId" class="user-input" placeholder="用户ID" clearable
                  @keyup.enter="search" />
        <el-input v-model="filters.ip" class="ip-input" placeholder="IP" clearable @keyup.enter="search" />
        <el-date-picker v-model="filters.range" type="datetimerange" range-separator="至"
                        start-placeholder="开始时间" end-placeholder="结束时间"
                        value-format="YYYY-MM-DDTHH:mm:ss" style="width: 360px" />
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </div>

      <el-table :data="rows" v-loading="loading" size="small">
        <el-table-column label="时间" width="160">
          <template #default="{ row }">{{ fmtTime(row.gmtCreate) }}</template>
        </el-table-column>
        <el-table-column prop="identifier" label="登录账号" min-width="140" show-overflow-tooltip />
        <el-table-column label="登录方式" width="110">
          <template #default="{ row }">
            <el-tag size="small" effect="plain">{{ loginTypeText(row.loginType) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="结果" width="80" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="row.success ? 'success' : 'danger'">
              {{ row.success ? '成功' : '失败' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="失败原因" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">{{ row.success ? '-' : (row.failureReason || '未记录') }}</template>
        </el-table-column>
        <el-table-column label="用户" width="110" show-overflow-tooltip>
          <template #default="{ row }">{{ row.userId ? `用户#${row.userId}` : '-' }}</template>
        </el-table-column>
        <el-table-column prop="ip" label="IP" width="130" show-overflow-tooltip />
        <el-table-column label="终端指纹" width="140" show-overflow-tooltip>
          <template #default="{ row }"><span class="mono">{{ row.clientFingerprint || '-' }}</span></template>
        </el-table-column>
        <el-table-column prop="userAgent" label="User-Agent" min-width="220" show-overflow-tooltip />
        <template #empty>
          <el-empty description="暂无登录日志" :image-size="72" />
        </template>
      </el-table>

      <div class="pagination">
        <el-pagination v-model:current-page="page" v-model:page-size="size"
                       :total="total" :page-sizes="[10, 20, 50, 100]"
                       layout="total, sizes, prev, pager, next, jumper"
                       @current-change="load"
                       @size-change="onSizeChange" />
      </div>
    </el-card>

    <el-card shadow="never" class="content-card analysis-card">
      <div class="analysis-title">近 7 天失败原因 Top 5</div>
      <el-table :data="stats.topFailureReasons || []" size="small" empty-text="暂无失败记录">
        <el-table-column prop="reason" label="失败原因" min-width="240" show-overflow-tooltip />
        <el-table-column label="次数" width="120" align="right">
          <template #default="{ row }">{{ row.count }}</template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { Search } from '@element-plus/icons-vue';
import { formatApiError } from '../api/http';
import { getLoginLogStats, listLoginLogs } from '../api/loginLogs';

const loading = ref(false);
const rows = ref([]);
const total = ref(0);
const page = ref(1);
const size = ref(20);
const stats = reactive({
  total: 0,
  todaySuccess: 0,
  todayFailure: 0,
  topFailureReasons: [],
  topFailureIps: [],
  daily: []
});

const filters = reactive({
  keyword: '',
  loginType: null,
  success: null,
  userId: '',
  ip: '',
  range: []
});

const topIpText = computed(() => {
  const first = stats.topFailureIps?.[0];
  return first ? `${first.ip}（${first.count} 次）` : '-';
});

function buildParams(includePaging) {
  const params = {};
  if (filters.keyword?.trim()) {params.keyword = filters.keyword.trim();}
  if (filters.loginType) {params.loginType = filters.loginType;}
  if (filters.ip?.trim()) {params.ip = filters.ip.trim();}
  const userId = Number(filters.userId);
  if (filters.userId && Number.isFinite(userId)) {params.userId = userId;}
  if (filters.success !== null && filters.success !== '') {params.success = filters.success;}
  if (filters.range?.length === 2) {
    params.start = filters.range[0];
    params.end = filters.range[1];
  }
  if (includePaging) {
    params.page = page.value;
    params.size = size.value;
  }
  return params;
}

async function load() {
  loading.value = true;
  try {
    const data = await listLoginLogs(buildParams(true));
    rows.value = data.items || [];
    total.value = data.total || 0;
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    loading.value = false;
  }
}

async function loadStats() {
  try {
    const data = await getLoginLogStats(buildParams(false));
    Object.assign(stats, data || {});
  } catch {
    // 统计失败不影响列表
  }
}

function search() {
  page.value = 1;
  load();
  loadStats();
}

function reload() {
  load();
  loadStats();
}

function resetFilters() {
  filters.keyword = '';
  filters.loginType = null;
  filters.success = null;
  filters.userId = '';
  filters.ip = '';
  filters.range = [];
  page.value = 1;
  load();
  loadStats();
}

function onSizeChange() {
  page.value = 1;
  load();
}

function fmtTime(value) {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '-';
}

function loginTypeText(type) {
  return {
    PASSWORD: '密码登录',
    SMS: '短信登录',
    EMAIL: '邮箱登录',
    WECHAT: '微信登录',
    REFRESH: '刷新令牌'
  }[type] || type || '-';
}

onMounted(() => {
  load();
  loadStats();
});
</script>

<style scoped>
.login-logs-page { max-width: 1500px; }
.page-header { display: flex; align-items: flex-start; justify-content: space-between; margin-bottom: 16px; }
.page-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2d3d; }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: #8a97a6; }
.header-actions { display: flex; gap: 8px; }
.stat-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; margin-bottom: 16px; }
.stat-card { border: 1px solid #e9edf3; border-radius: 8px; }
.stat-label { font-size: 12px; color: #8a97a6; }
.stat-value { margin-top: 8px; font-size: 24px; font-weight: 600; color: #1f2d3d; }
.stat-value.small { font-size: 15px; line-height: 32px; }
.stat-value.success { color: #67c23a; }
.stat-value.danger { color: #f56c6c; }
.content-card { border: 1px solid #e9edf3; border-radius: 8px; }
.analysis-card { margin-top: 16px; }
.analysis-title { margin-bottom: 12px; font-size: 14px; font-weight: 600; color: #1f2d3d; }
.toolbar { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; margin-bottom: 16px; }
.search-input { width: 260px; }
.user-input { width: 100px; }
.ip-input { width: 130px; }
.pagination { margin-top: 14px; display: flex; justify-content: flex-end; }
.mono { font-family: Consolas, Monaco, monospace; font-size: 12px; word-break: break-all; }
</style>
