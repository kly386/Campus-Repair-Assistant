<template>
  <div class="behavior-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">行为分析</h2>
        <p class="page-subtitle">
          基于行为日志的旁路统计：行为趋势、页面/资源热度、活跃用户与兴趣标签，不修改业务数据
        </p>
      </div>
      <div class="header-actions">
        <el-select v-model="days" style="width: 130px" @change="load">
          <el-option label="近 7 天" :value="7" />
          <el-option label="近 30 天" :value="30" />
          <el-option label="近 90 天" :value="90" />
        </el-select>
        <el-button :loading="loading" @click="load">刷新</el-button>
      </div>
    </div>

    <div class="stat-grid">
      <el-card v-for="item in statCards" :key="item.label" shadow="never" class="stat-card">
        <div class="stat-label">{{ item.label }}</div>
        <div class="stat-value" :style="{ color: item.color }">{{ item.value }}</div>
        <div class="stat-extra">{{ item.extra }}</div>
      </el-card>
    </div>

    <div class="chart-grid">
      <el-card shadow="never" class="content-card">
        <div class="card-title">
          行为趋势
          <span class="card-sub">每日事件数与活跃用户数</span>
        </div>
        <div ref="trendRef" v-loading="loading" class="chart-canvas"></div>
      </el-card>
      <el-card shadow="never" class="content-card">
        <div class="card-title">
          事件类型分布
          <span class="card-sub">点击 / 点赞 / 收藏 / 分享 / 浏览 / 停留</span>
        </div>
        <div ref="pieRef" v-loading="loading" class="chart-canvas"></div>
      </el-card>
    </div>

    <div class="table-grid">
      <el-card shadow="never" class="content-card">
        <div class="card-title">页面热度 Top 10</div>
        <el-table :data="data.topPages" size="small" empty-text="暂无页面数据" max-height="360">
          <el-table-column prop="page" label="页面" min-width="180" show-overflow-tooltip />
          <el-table-column prop="count" label="事件数" width="100" align="right" />
          <el-table-column prop="users" label="用户数" width="90" align="right" />
        </el-table>
      </el-card>

      <el-card shadow="never" class="content-card">
        <div class="card-title">资源热度 Top 10</div>
        <el-table :data="data.topTargets" size="small" empty-text="暂无资源交互" max-height="360">
          <el-table-column label="类型" width="80">
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{ targetLabel(row.targetType) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="label" label="资源" min-width="180" show-overflow-tooltip />
          <el-table-column prop="count" label="交互" width="80" align="right" />
          <el-table-column prop="users" label="用户" width="80" align="right" />
        </el-table>
      </el-card>
    </div>

    <el-card shadow="never" class="content-card">
      <div class="card-title">
        活跃用户 Top 10
        <span class="card-sub">行为次数来自 track_event，活跃度/标签来自 user_profile 快照</span>
      </div>
      <el-table :data="data.topUsers" size="small" empty-text="暂无活跃用户">
        <el-table-column label="用户" min-width="130">
          <template #default="{ row }">
            {{ row.username || (row.userId ? `用户#${row.userId}` : '-') }}
          </template>
        </el-table-column>
        <el-table-column prop="total" label="总事件" width="90" align="right" />
        <el-table-column prop="clickCnt" label="点击" width="80" align="right" />
        <el-table-column prop="likeCnt" label="点赞" width="80" align="right" />
        <el-table-column prop="favoriteCnt" label="收藏" width="80" align="right" />
        <el-table-column prop="shareCnt" label="分享" width="80" align="right" />
        <el-table-column label="活跃度" width="90">
          <template #default="{ row }">
            <el-tag v-if="row.activeLevel" size="small" effect="plain">{{ row.activeLevel }}</el-tag>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column prop="interestTags" label="兴趣标签" min-width="200" show-overflow-tooltip />
      </el-table>
    </el-card>

    <el-card shadow="never" class="content-card">
      <div class="card-title">
        兴趣标签分布
        <span class="card-sub">来自所有用户画像快照的标签聚合，可用于运营选题与推荐冷启动</span>
      </div>
      <div v-if="data.topTags?.length" class="tag-cloud">
        <el-tag v-for="(tag, index) in data.topTags" :key="tag.tag" size="large" effect="plain"
                :type="index < 3 ? 'success' : 'info'">
          {{ tag.tag }} · {{ tag.count }}
        </el-tag>
      </div>
      <el-empty v-else description="暂无画像标签" :image-size="64" />
    </el-card>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import * as echarts from 'echarts';
import { getBehaviorOverview } from '../api/behavior';
import { formatApiError } from '../api/http';

const days = ref(7);
const loading = ref(false);
const data = reactive({
  totalEvents: 0,
  todayEvents: 0,
  activeUsers: 0,
  clickCnt: 0,
  likeCnt: 0,
  favoriteCnt: 0,
  shareCnt: 0,
  stayCnt: 0,
  avgStayMs: 0,
  daily: [],
  typeStats: [],
  topPages: [],
  topTargets: [],
  topUsers: [],
  topTags: []
});

const trendRef = ref(null);
const pieRef = ref(null);
let trendChart = null;
let pieChart = null;

const TYPE_TEXT = {
  pageview: '页面浏览',
  impression: '曝光',
  click: '点击',
  like: '点赞',
  favorite: '收藏',
  share: '分享',
  stay: '停留'
};

const statCards = computed(() => [
  { label: '总事件数', value: data.totalEvents ?? 0, extra: `近 ${data.days || days.value} 天`, color: '#409eff' },
  { label: '今日事件', value: data.todayEvents ?? 0, extra: '今天 00:00 起', color: '#67c23a' },
  { label: '活跃用户', value: data.activeUsers ?? 0, extra: '有行为去重用户', color: '#e6a23c' },
  { label: '点击 / 点赞', value: `${data.clickCnt ?? 0} / ${data.likeCnt ?? 0}`, extra: 'click / like', color: '#f56c6c' },
  {
    label: '收藏 / 分享',
    value: `${data.favoriteCnt ?? 0} / ${data.shareCnt ?? 0}`,
    extra: 'favorite / share',
    color: '#909399'
  },
  { label: '平均停留', value: formatMs(data.avgStayMs), extra: `样本 ${data.stayCnt ?? 0} 次`, color: '#606266' }
]);

function formatMs(ms) {
  const value = Number(ms || 0);
  if (value < 1000) {return `${value} ms`;}
  if (value < 60000) {return `${(value / 1000).toFixed(1)} s`;}
  return `${(value / 60000).toFixed(1)} min`;
}

function targetLabel(type) {
  return ({ knowledge: '知识', order: '工单', repair: '报修', page: '页面', search: '搜索' })[type] || type || '-';
}

async function load() {
  loading.value = true;
  try {
    const result = await getBehaviorOverview(days.value);
    Object.assign(data, result || {});
  } catch (err) {
    ElMessage.error('行为分析加载失败：' + formatApiError(err));
  } finally {
    loading.value = false;
    await nextTick();
    renderCharts();
  }
}

function renderCharts() {
  if (!trendRef.value || !pieRef.value) {
    return;
  }
  if (!trendChart) {trendChart = echarts.init(trendRef.value);}
  if (!pieChart) {pieChart = echarts.init(pieRef.value);}

  const daily = data.daily || [];
  trendChart.setOption({
    tooltip: { trigger: 'axis' },
    legend: { bottom: 0, data: ['事件数', '活跃用户'], textStyle: { fontSize: 11 } },
    grid: { left: 44, right: 20, top: 24, bottom: 42 },
    xAxis: {
      type: 'category',
      data: daily.map((item) => item.day),
      axisLabel: { fontSize: 11 }
    },
    yAxis: { type: 'value', minInterval: 1 },
    series: [
      {
        name: '事件数',
        type: 'bar',
        barMaxWidth: 26,
        itemStyle: { color: '#409eff', borderRadius: [4, 4, 0, 0] },
        data: daily.map((item) => item.events)
      },
      {
        name: '活跃用户',
        type: 'line',
        smooth: true,
        symbolSize: 6,
        itemStyle: { color: '#67c23a' },
        data: daily.map((item) => item.users)
      }
    ]
  }, true);

  const typeStats = data.typeStats || [];
  pieChart.setOption({
    tooltip: {
      trigger: 'item',
      formatter: (params) => `${params.name}：${params.value}（${params.percent}%）`
    },
    legend: { bottom: 0, textStyle: { fontSize: 11 } },
    series: [{
      type: 'pie',
      radius: ['42%', '68%'],
      center: ['50%', '44%'],
      avoidLabelOverlap: true,
      itemStyle: { borderRadius: 6, borderColor: '#fff', borderWidth: 2 },
      label: { fontSize: 11 },
      data: typeStats.map((item) => ({
        name: TYPE_TEXT[item.eventType] || item.eventType,
        value: item.count
      }))
    }]
  }, true);
}

function onResize() {
  trendChart?.resize();
  pieChart?.resize();
}

onMounted(() => {
  load();
  window.addEventListener('resize', onResize);
});

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize);
  trendChart?.dispose();
  pieChart?.dispose();
  trendChart = null;
  pieChart = null;
});
</script>

<style scoped>
.behavior-page {
  max-width: 1500px;
}

.page-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 16px;
}

.page-title {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  color: #1f2d3d;
}

.page-subtitle {
  margin: 4px 0 0;
  font-size: 13px;
  color: #8a97a6;
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.stat-card,
.content-card {
  border: 1px solid #e9edf3;
  border-radius: 8px;
}

.stat-label {
  font-size: 12px;
  color: #8a97a6;
}

.stat-value {
  margin-top: 8px;
  font-size: 24px;
  font-weight: 600;
  line-height: 1.2;
}

.stat-extra {
  margin-top: 4px;
  font-size: 11px;
  color: #b6bfca;
}

.card-title {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 12px;
  font-size: 14px;
  font-weight: 600;
  color: #1f2d3d;
}

.card-sub {
  font-size: 11px;
  font-weight: 400;
  color: #8a97a6;
}

.chart-grid,
.table-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 16px;
}

.content-card {
  margin-bottom: 16px;
}

.chart-canvas {
  width: 100%;
  height: 300px;
}

.tag-cloud {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

@media (max-width: 1200px) {
  .stat-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 900px) {
  .chart-grid,
  .table-grid {
    grid-template-columns: 1fr;
  }

  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
