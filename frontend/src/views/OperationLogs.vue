<template>
  <div class="operation-logs-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">操作日志</h2>
        <p class="page-subtitle">记录每次接口调用的接口码、资源、耗时、页面上下文与结果</p>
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
        <div class="stat-label">今日调用</div>
        <div class="stat-value">{{ stats.today ?? '-' }}</div>
      </el-card>
      <el-card shadow="never" class="stat-card">
        <div class="stat-label">今日失败</div>
        <div class="stat-value danger">{{ stats.todayFailures ?? '-' }}</div>
      </el-card>
      <el-card shadow="never" class="stat-card">
        <div class="stat-label">近 7 天高频接口</div>
        <div class="stat-value small">{{ topApiText }}</div>
      </el-card>
    </div>

    <el-card shadow="never" class="content-card">
      <div class="toolbar">
        <el-input v-model="filters.keyword" class="search-input"
                  placeholder="traceId / 接口码 / 接口路径 / 账号 / 资源ID"
                  clearable @keyup.enter="search">
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-input v-model="filters.apiCode" class="code-input" placeholder="接口码" clearable
                  @keyup.enter="search" />
        <el-input v-model="filters.resourceType" class="type-input" placeholder="资源类别" clearable
                  @keyup.enter="search" />
        <el-input v-model="filters.resourceId" class="type-input" placeholder="资源ID" clearable
                  @keyup.enter="search" />
        <el-input v-model="filters.userId" class="user-input" placeholder="用户ID" clearable
                  @keyup.enter="search" />
        <el-input v-model="filters.ip" class="ip-input" placeholder="IP" clearable @keyup.enter="search" />
        <el-select v-model="filters.success" placeholder="全部结果" clearable style="width: 130px">
          <el-option label="成功" :value="true" />
          <el-option label="失败" :value="false" />
        </el-select>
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
        <el-table-column label="traceId" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <el-button link type="primary" class="trace-button" @click="copyTrace(row.traceId)">
              {{ row.traceId }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="接口码" min-width="180" show-overflow-tooltip>
          <template #default="{ row }"><span class="mono">{{ row.apiCode || '-' }}</span></template>
        </el-table-column>
        <el-table-column prop="action" label="行为" width="110" show-overflow-tooltip />
        <el-table-column label="接口" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="method">{{ row.httpMethod || '-' }}</span>
            <span>{{ row.apiPath || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="资源" width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.resourceType">{{ row.resourceType }}</span>
            <span v-if="row.resourceId" class="resource-id">#{{ row.resourceId }}</span>
            <span v-if="!row.resourceType && !row.resourceId">-</span>
          </template>
        </el-table-column>
        <el-table-column label="用户" width="120" show-overflow-tooltip>
          <template #default="{ row }">
            {{ row.username || (row.userId ? `用户#${row.userId}` : '-') }}
          </template>
        </el-table-column>
        <el-table-column prop="ip" label="IP" width="125" show-overflow-tooltip />
        <el-table-column prop="pagePath" label="页面" width="130" show-overflow-tooltip />
        <el-table-column label="耗时" width="90" align="right">
          <template #default="{ row }">{{ row.durationMs == null ? '-' : `${row.durationMs} ms` }}</template>
        </el-table-column>
        <el-table-column label="结果" width="80" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="row.success ? 'success' : 'danger'">
              {{ row.success ? '成功' : (row.httpStatus || '失败') }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80" fixed="right" align="center">
          <template #default="{ row }">
            <el-button type="primary" link @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无操作日志" :image-size="72" />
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

    <el-dialog v-model="detailVisible" title="操作详情" width="820px">
      <div v-loading="detailLoading">
        <el-descriptions v-if="detail" :column="2" border size="small">
          <el-descriptions-item label="traceId" :span="2">
            <span class="mono">{{ detail.traceId }}</span>
            <el-button link type="primary" @click="copyTrace(detail.traceId)">复制</el-button>
          </el-descriptions-item>
          <el-descriptions-item label="接口码" :span="2">{{ detail.apiCode || '-' }}</el-descriptions-item>
          <el-descriptions-item label="行为">{{ detail.action || '-' }}</el-descriptions-item>
          <el-descriptions-item label="结果">
            <el-tag size="small" :type="detail.success ? 'success' : 'danger'">
              {{ detail.success ? '成功' : '失败' }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="请求" :span="2">
            {{ detail.httpMethod }} {{ detail.apiPath }}
          </el-descriptions-item>
          <el-descriptions-item label="资源类别">{{ detail.resourceType || '-' }}</el-descriptions-item>
          <el-descriptions-item label="资源ID">{{ detail.resourceId || '-' }}</el-descriptions-item>
          <el-descriptions-item label="页面路径">{{ detail.pagePath || '-' }}</el-descriptions-item>
          <el-descriptions-item label="耗时">
            {{ detail.durationMs == null ? '-' : `${detail.durationMs} ms` }}
          </el-descriptions-item>
          <el-descriptions-item label="用户">
            {{ detail.username || '-' }}<span v-if="detail.userId">（ID {{ detail.userId }}）</span>
          </el-descriptions-item>
          <el-descriptions-item label="IP">{{ detail.ip || '-' }}</el-descriptions-item>
          <el-descriptions-item label="HTTP 状态">{{ detail.httpStatus || '-' }}</el-descriptions-item>
          <el-descriptions-item label="失败错误码">{{ detail.errorCode || '-' }}</el-descriptions-item>
          <el-descriptions-item label="失败原因" :span="2">{{ detail.errorMessage || '-' }}</el-descriptions-item>
          <el-descriptions-item label="时间" :span="2">{{ fmtTime(detail.gmtCreate) }}</el-descriptions-item>
          <el-descriptions-item label="请求参数" :span="2">
            <span class="mono">{{ detail.requestParams || '-' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="User-Agent" :span="2">
            <span class="mono">{{ detail.userAgent || '-' }}</span>
          </el-descriptions-item>
        </el-descriptions>
      </div>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { Search } from '@element-plus/icons-vue';
import { formatApiError } from '../api/http';
import { getOperationLog, getOperationLogStats, listOperationLogs } from '../api/operationLogs';

const loading = ref(false);
const detailLoading = ref(false);
const rows = ref([]);
const total = ref(0);
const page = ref(1);
const size = ref(20);
const stats = reactive({ total: 0, today: 0, todayFailures: 0, topApis: [], daily: [] });

const filters = reactive({
  keyword: '',
  apiCode: '',
  resourceType: '',
  resourceId: '',
  userId: '',
  ip: '',
  success: null,
  range: []
});

const detailVisible = ref(false);
const detail = ref(null);

const topApiText = computed(() => {
  const first = stats.topApis?.[0];
  return first ? `${first.apiCode}（${first.count} 次）` : '-';
});

function buildParams(includePaging) {
  const params = {};
  if (filters.keyword?.trim()) {params.keyword = filters.keyword.trim();}
  if (filters.apiCode?.trim()) {params.apiCode = filters.apiCode.trim();}
  if (filters.resourceType?.trim()) {params.resourceType = filters.resourceType.trim();}
  if (filters.resourceId?.trim()) {params.resourceId = filters.resourceId.trim();}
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
    const data = await listOperationLogs(buildParams(true));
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
    const data = await getOperationLogStats(buildParams(false));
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
  filters.apiCode = '';
  filters.resourceType = '';
  filters.resourceId = '';
  filters.userId = '';
  filters.ip = '';
  filters.success = null;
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
    detail.value = await getOperationLog(row.id);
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

onMounted(() => {
  load();
  loadStats();
});
</script>

<style scoped>
.operation-logs-page { max-width: 1600px; }
.page-header { display: flex; align-items: flex-start; justify-content: space-between; margin-bottom: 16px; }
.page-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2d3d; }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: #8a97a6; }
.header-actions { display: flex; gap: 8px; }
.stat-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; margin-bottom: 16px; }
.stat-card { border: 1px solid #e9edf3; border-radius: 8px; }
.stat-label { font-size: 12px; color: #8a97a6; }
.stat-value { margin-top: 8px; font-size: 24px; font-weight: 600; color: #1f2d3d; }
.stat-value.small { font-size: 15px; line-height: 32px; }
.stat-value.danger { color: #f56c6c; }
.content-card { border: 1px solid #e9edf3; border-radius: 8px; }
.toolbar { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; margin-bottom: 16px; }
.search-input { width: 290px; }
.code-input { width: 170px; }
.type-input { width: 130px; }
.user-input { width: 100px; }
.ip-input { width: 130px; }
.method { display: inline-block; min-width: 48px; color: #409eff; font-family: Consolas, Monaco, monospace; }
.resource-id { margin-left: 4px; color: #8a97a6; }
.trace-button { font-family: Consolas, Monaco, monospace; font-size: 12px; }
.pagination { margin-top: 14px; display: flex; justify-content: flex-end; }
.mono { font-family: Consolas, Monaco, monospace; font-size: 12px; word-break: break-all; }
</style>
