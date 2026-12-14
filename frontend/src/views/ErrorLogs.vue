<template>
  <div class="error-logs-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">异常日志</h2>
        <p class="page-subtitle">按用户、IP、时间段、接口与 traceId 审计系统内部异常</p>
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
        <div class="stat-label">今日新增</div>
        <div class="stat-value">{{ stats.today ?? '-' }}</div>
      </el-card>
      <el-card shadow="never" class="stat-card">
        <div class="stat-label">近 7 天高频错误</div>
        <div class="stat-value small">{{ topCodeText }}</div>
      </el-card>
      <el-card shadow="never" class="stat-card">
        <div class="stat-label">近 7 天总量</div>
        <div class="stat-value">{{ last7Days }}</div>
      </el-card>
    </div>

    <el-card shadow="never" class="content-card">
      <div class="toolbar">
        <el-input v-model="filters.keyword" class="search-input" placeholder="traceId / 异常类 / 提示 / 接口 / 账号"
                  clearable @keyup.enter="search">
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-input v-model="filters.errorCode" class="code-input" placeholder="错误码" clearable
                  @keyup.enter="search" />
        <el-select v-model="filters.source" placeholder="全部来源" clearable style="width: 170px">
          <el-option label="统一异常处理器" value="GLOBAL_EXCEPTION_HANDLER" />
          <el-option label="鉴权拦截器" value="AUTH_INTERCEPTOR" />
        </el-select>
        <el-input v-model="filters.ip" class="ip-input" placeholder="IP" clearable @keyup.enter="search" />
        <el-input v-model="filters.userId" class="user-input" placeholder="用户ID" clearable
                  @keyup.enter="search" />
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
        <el-table-column label="traceId" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <el-button link type="primary" class="trace-button" @click="copyTrace(row.traceId)">
              {{ row.traceId }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="错误码" width="170" show-overflow-tooltip>
          <template #default="{ row }">
            <el-tag size="small" :type="codeTagType(row.httpStatus)">{{ row.errorCode || '-' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="70" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.httpStatus)">{{ row.httpStatus || '-' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="message" label="错误提示" min-width="220" show-overflow-tooltip />
        <el-table-column label="接口" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="method">{{ row.requestMethod || '-' }}</span>
            <span>{{ row.requestUri || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="用户" width="130" show-overflow-tooltip>
          <template #default="{ row }">
            {{ row.username || (row.userId ? `用户#${row.userId}` : '-') }}
          </template>
        </el-table-column>
        <el-table-column prop="ip" label="IP" width="130" show-overflow-tooltip />
        <el-table-column label="耗时" width="90" align="right">
          <template #default="{ row }">{{ row.durationMs == null ? '-' : `${row.durationMs} ms` }}</template>
        </el-table-column>
        <el-table-column label="操作" width="80" fixed="right" align="center">
          <template #default="{ row }">
            <el-button type="primary" link @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无异常日志" :image-size="72" />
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

    <el-dialog v-model="detailVisible" title="异常详情" width="860px">
      <div v-loading="detailLoading">
        <el-descriptions v-if="detail" :column="2" border size="small">
          <el-descriptions-item label="traceId" :span="2">
            <span class="mono">{{ detail.traceId }}</span>
            <el-button link type="primary" @click="copyTrace(detail.traceId)">复制</el-button>
          </el-descriptions-item>
          <el-descriptions-item label="错误码">{{ detail.errorCode || '-' }}</el-descriptions-item>
          <el-descriptions-item label="HTTP 状态">{{ detail.httpStatus || '-' }}</el-descriptions-item>
          <el-descriptions-item label="异常类型" :span="2">{{ detail.errorType || '-' }}</el-descriptions-item>
          <el-descriptions-item label="错误提示" :span="2">{{ detail.message || '-' }}</el-descriptions-item>
          <el-descriptions-item label="请求">{{ detail.requestMethod }} {{ detail.requestUri }}</el-descriptions-item>
          <el-descriptions-item label="耗时">
            {{ detail.durationMs == null ? '-' : `${detail.durationMs} ms` }}
          </el-descriptions-item>
          <el-descriptions-item label="用户">
            {{ detail.username || '-' }}<span v-if="detail.userId">（ID {{ detail.userId }}）</span>
          </el-descriptions-item>
          <el-descriptions-item label="IP">{{ detail.ip || '-' }}</el-descriptions-item>
          <el-descriptions-item label="来源">{{ sourceText(detail.source) }}</el-descriptions-item>
          <el-descriptions-item label="时间">{{ fmtTime(detail.gmtCreate) }}</el-descriptions-item>
          <el-descriptions-item label="查询串" :span="2">
            <span class="mono">{{ detail.queryString || '-' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="请求参数" :span="2">
            <span class="mono">{{ detail.requestParams || '-' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="User-Agent" :span="2">
            <span class="mono">{{ detail.userAgent || '-' }}</span>
          </el-descriptions-item>
        </el-descriptions>
        <div v-if="detail" class="stack-title">异常堆栈</div>
        <pre v-if="detail" class="stack">{{ detail.stackTrace || '无堆栈（4xx 客户端错误只记录提示信息）' }}</pre>
      </div>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { Search } from '@element-plus/icons-vue';
import { formatApiError } from '../api/http';
import { getErrorLog, getErrorLogStats, listErrorLogs } from '../api/errorLogs';

const loading = ref(false);
const detailLoading = ref(false);
const rows = ref([]);
const total = ref(0);
const page = ref(1);
const size = ref(20);
const stats = reactive({ total: 0, today: 0, topCodes: [], daily: [] });

const filters = reactive({
  keyword: '',
  errorCode: '',
  source: null,
  ip: '',
  userId: '',
  range: []
});

const detailVisible = ref(false);
const detail = ref(null);

const last7Days = computed(() => (stats.daily || []).reduce((sum, item) => sum + Number(item.count || 0), 0));
const topCodeText = computed(() => {
  const first = stats.topCodes?.[0];
  return first ? `${first.errorCode}（${first.count} 次）` : '-';
});

function buildParams(includePaging) {
  const params = {};
  if (filters.keyword?.trim()) {params.keyword = filters.keyword.trim();}
  if (filters.errorCode?.trim()) {params.errorCode = filters.errorCode.trim();}
  if (filters.source) {params.source = filters.source;}
  if (filters.ip?.trim()) {params.ip = filters.ip.trim();}
  const userId = Number(filters.userId);
  if (filters.userId && Number.isFinite(userId)) {params.userId = userId;}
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
    const data = await listErrorLogs(buildParams(true));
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
    const data = await getErrorLogStats(buildParams(false));
    Object.assign(stats, data || {});
  } catch {
    // 统计失败不影响列表，静默降级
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
  filters.errorCode = '';
  filters.source = null;
  filters.ip = '';
  filters.userId = '';
  filters.range = [];
  page.value = 1;
  load();
  loadStats();
}

function onSizeChange() {
  page.value = 1;
  load();
}

async function openDetail(row) {
  detailVisible.value = true;
  detail.value = null;
  detailLoading.value = true;
  try {
    detail.value = await getErrorLog(row.id);
  } catch (e) {
    ElMessage.error(formatApiError(e));
    detailVisible.value = false;
  } finally {
    detailLoading.value = false;
  }
}

async function copyTrace(traceId) {
  if (!traceId) {return;}
  try {
    await navigator.clipboard.writeText(traceId);
    ElMessage.success('traceId 已复制');
  } catch {
    ElMessage.warning('复制失败，请手动选择');
  }
}

function fmtTime(value) {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '-';
}

function statusTagType(status) {
  if (!status) {return 'info';}
  return status >= 500 ? 'danger' : 'warning';
}

function codeTagType(status) {
  return statusTagType(status);
}

function sourceText(source) {
  if (source === 'GLOBAL_EXCEPTION_HANDLER') {return '统一异常处理器';}
  if (source === 'AUTH_INTERCEPTOR') {return '鉴权拦截器';}
  return source || '-';
}

onMounted(() => {
  load();
  loadStats();
});
</script>

<style scoped>
.error-logs-page { max-width: 1500px; }
.page-header { display: flex; align-items: flex-start; justify-content: space-between; margin-bottom: 16px; }
.page-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2d3d; }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: #8a97a6; }
.header-actions { display: flex; gap: 8px; }
.stat-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; margin-bottom: 16px; }
.stat-card { border: 1px solid #e9edf3; border-radius: 8px; }
.stat-label { font-size: 12px; color: #8a97a6; }
.stat-value { margin-top: 8px; font-size: 24px; font-weight: 600; color: #1f2d3d; }
.stat-value.small { font-size: 16px; line-height: 32px; }
.content-card { border: 1px solid #e9edf3; border-radius: 8px; }
.toolbar { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; margin-bottom: 16px; }
.search-input { width: 300px; }
.code-input { width: 160px; }
.ip-input { width: 140px; }
.user-input { width: 110px; }
.method { display: inline-block; min-width: 48px; color: #409eff; font-family: Consolas, Monaco, monospace; }
.trace-button { font-family: Consolas, Monaco, monospace; font-size: 12px; }
.pagination { margin-top: 14px; display: flex; justify-content: flex-end; }
.mono { font-family: Consolas, Monaco, monospace; font-size: 12px; word-break: break-all; }
.stack-title { margin: 16px 0 8px; font-size: 13px; font-weight: 600; color: #1f2d3d; }
.stack {
  max-height: 360px;
  overflow: auto;
  margin: 0;
  padding: 12px;
  border-radius: 6px;
  background: #1f2d3d;
  color: #e6edf3;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-all;
}
</style>
