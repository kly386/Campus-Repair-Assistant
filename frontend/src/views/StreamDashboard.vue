<template>
  <div ref="screenRef" class="stream-dashboard">
    <div class="dashboard-header">
      <div class="title-row">
        <h2>实时流计算大屏</h2>
        <el-tag :type="available ? 'success' : 'info'" effect="dark" size="small">
          {{ available ? 'Flink 运行中' : '流作业未启动' }}
        </el-tag>
      </div>
      <div class="header-right">
        <el-tag :type="connStatus === 'online' ? 'success' : (connStatus === 'stale' ? 'warning' : 'danger')" size="small" effect="dark">
          {{ connStatus === 'online' ? '实时连接' : (connStatus === 'stale' ? '数据延迟' : (connStatus === 'connecting' ? '连接中' : '已断线')) }}
        </el-tag>
        <span class="refresh-time">更新于 {{ refreshTime || '-' }}</span>
        <el-button size="small" @click="requestScreenFullscreen(screenRef)">投屏</el-button>
        <el-switch v-model="autoRefresh" active-text="自动刷新" />
        <el-button size="small" :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
      </div>
    </div>

    <el-alert
      v-if="!available"
      class="stream-tip"
      type="info"
      show-icon
      :closable="false"
      title="流计算作业未启动"
      description="请先执行 docs/sql/stream-dashboard.sql 并运行 stream-job（generator 模式即可演示）。本页为空态，不影响其它功能。"
    />

    <el-row :gutter="16">
      <el-col :span="4" v-for="card in statCards" :key="card.label">
        <el-card shadow="hover" class="stat-card">
          <div class="stat-value" :style="{ color: card.color }">{{ card.value }}</div>
          <div class="stat-label">{{ card.label }}</div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="16" class="chart-row">
      <el-col :span="24">
        <el-card shadow="hover" header="实时窗口事件量（Flink 滚动窗口）">
          <div ref="trendRef" class="chart"></div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="16" class="chart-row">
      <el-col :span="8">
        <el-card shadow="hover" header="报修楼栋实时 Top5">
          <div ref="buildingRef" class="chart"></div>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card shadow="hover" header="故障类别实时分布">
          <div ref="categoryRef" class="chart"></div>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card shadow="hover" header="工单状态实时分布">
          <div ref="statusRef" class="chart"></div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="16" class="chart-row">
      <el-col :span="24">
        <el-card shadow="hover" header="超时预警（状态停留超阈值，Flink 状态定时器）">
          <el-table :data="alerts" size="small" empty-text="暂无超时预警">
            <el-table-column prop="orderId" label="工单ID" width="100" />
            <el-table-column prop="building" label="楼栋" width="160" />
            <el-table-column prop="status" label="当前状态" width="140" />
            <el-table-column prop="stuckMinutes" label="停留(分钟)" width="120" />
            <el-table-column prop="alertTime" label="预警时间" />
          </el-table>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import * as echarts from 'echarts/core';
// 与大屏同一套按需注册，避免全量引入把公共 echarts chunk 撑到 1MB
import { install as BarChart } from 'echarts/lib/chart/bar/install.js';
import { install as LineChart } from 'echarts/lib/chart/line/install.js';
import { install as PieChart } from 'echarts/lib/chart/pie/install.js';
import { install as GridComponent } from 'echarts/lib/component/grid/install.js';
import { install as TooltipComponent } from 'echarts/lib/component/tooltip/install.js';
import { install as LegendComponent } from 'echarts/lib/component/legend/install.js';
import { install as AxisPointerComponent } from 'echarts/lib/component/axisPointer/install.js';
import { install as CanvasRenderer } from 'echarts/lib/renderer/installCanvasRenderer.js';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import { getStreamOverview } from '../api/stream';
import { formatApiError } from '../api/http';
import { createScreenSocket } from '../utils/screenSocket';
import { bindScreenFit, requestScreenFullscreen } from '../utils/screenFit';

echarts.use([
  BarChart, LineChart, PieChart,
  GridComponent, TooltipComponent, LegendComponent, AxisPointerComponent,
  CanvasRenderer
]);

const STATUS_LABEL = {
  SUBMITTED: '已提交', ASSIGNED: '已派单', ON_THE_WAY: '上门中',
  PROCESSING: '维修中', PENDING_ACCEPT: '待验收', COMPLETED: '已完成',
  CANCELLED: '已取消', RESCHEDULED: '已改约'
};

const loading = ref(false);
const autoRefresh = ref(true);
const available = ref(false);
const refreshTime = ref('');
const summary = ref({});
const alerts = ref([]);

const statCards = ref([
  { label: '在途工单', value: 0, color: '#409eff' },
  { label: '今日新增', value: 0, color: '#67c23a' },
  { label: '最近窗口事件', value: 0, color: '#e6a23c' },
  { label: '未处置预警', value: 0, color: '#f56c6c' },
  { label: '平均处理时长', value: '-', color: '#409eff' }
]);

const trendRef = ref();
const buildingRef = ref();
const categoryRef = ref();
const statusRef = ref();
const screenRef = ref();
const connStatus = ref('connecting');
const charts = new Map();
let screenSocket = null;
let unbindFit = null;

async function load() {
  loading.value = true;
  try {
    const resp = await getStreamOverview();
    applyData(resp.data || {});
  } catch (err) {
    connStatus.value = 'offline';
    ElMessage.error('流计算数据加载失败：' + formatApiError(err));
  } finally {
    loading.value = false;
  }
}

function applyData(data, ts) {
  available.value = Boolean(data.available);
  summary.value = data.summary || {};
  alerts.value = data.alerts || [];
  refreshTime.value = ts ? new Date(ts).toLocaleTimeString() : (data.updatedAt || new Date().toLocaleTimeString());
  charts.forEach((chart) => chart.setOption({ animation: false, animationDurationUpdate: 0 }));
  renderStatCards();
  renderTrend(data.trend || []);
  renderBar(buildingRef.value, data.buildingTop || [], '报修楼栋');
  renderPie(categoryRef.value, data.categoryTop || [], '故障类别');
  renderPie(statusRef.value, translateNames(data.statusDistribution || []), '工单状态');
}

function applySnapshot(raw) {
  let envelope;
  try {
    envelope = JSON.parse(raw);
  } catch {
    return;
  }
  if (!envelope?.data?.stream) {
    return;
  }
  applyData(envelope.data.stream, envelope.ts);
}

function renderStatCards() {
  const s = summary.value;
  statCards.value = [
    { label: '在途工单', value: s.onlineOrders ?? 0, color: '#409eff' },
    { label: '今日新增', value: s.todayNew ?? 0, color: '#67c23a' },
    { label: '最近窗口事件', value: s.lastWindowCount ?? 0, color: '#e6a23c' },
    { label: '未处置预警', value: s.timeoutCount ?? 0, color: '#f56c6c' },
    { label: '平均处理时长', value: s.avgFinishMinutes ? `${s.avgFinishMinutes} 分` : '-', color: '#409eff' }
  ];
}

function translateNames(list) {
  return list.map((it) => ({ ...it, name: STATUS_LABEL[it.name] || it.name }));
}

function renderTrend(list) {
  const chart = getChart('trend', trendRef.value);
  if (!chart) {
    return;
  }
  chart.setOption({
    tooltip: { trigger: 'axis' },
    grid: { left: 40, right: 20, top: 30, bottom: 30 },
    xAxis: { type: 'category', data: list.map((it) => it.time) },
    yAxis: { type: 'value', minInterval: 1 },
    series: [{
      name: '窗口事件量', type: 'line', smooth: true, data: list.map((it) => it.value),
      areaStyle: { opacity: 0.15 }, itemStyle: { color: '#409eff' }
    }]
  });
}

function renderBar(el, list, name) {
  const chart = getChart('building', el);
  if (!chart) {
    return;
  }
  const data = [...list].reverse();
  chart.setOption({
    tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' } },
    grid: { left: 90, right: 30, top: 10, bottom: 30 },
    xAxis: { type: 'value', minInterval: 1 },
    yAxis: { type: 'category', data: data.map((it) => it.name) },
    series: [{
      name, type: 'bar', barMaxWidth: 18, data: data.map((it) => it.value),
      itemStyle: { color: '#67c23a' }, label: { show: true, position: 'right' }
    }]
  });
}

function renderPie(el, list, name) {
  const key = el === categoryRef.value ? 'category' : 'status';
  const chart = getChart(key, el);
  if (!chart) {
    return;
  }
  chart.setOption({
    tooltip: { trigger: 'item', formatter: '{b}: {c} ({d}%)' },
    legend: { bottom: 0, type: 'scroll' },
    series: [{
      name, type: 'pie', radius: ['38%', '62%'], center: ['50%', '44%'],
      data: list, label: { formatter: '{b} {d}%', fontSize: 12 }
    }]
  });
}

function getChart(key, el) {
  if (!el) {
    return null;
  }
  if (!charts.has(key)) {
    charts.set(key, echarts.init(el));
  }
  return charts.get(key);
}

let timer;
let resizeTimer;

function startTimer() {
  stopTimer();
  if (autoRefresh.value) {
    timer = setInterval(load, 5000);
  }
}

function stopTimer() {
  if (timer) {
    clearInterval(timer);
    timer = null;
  }
}

watch(autoRefresh, startTimer);

onMounted(() => {
  load();
  startTimer();
  window.addEventListener('resize', handleResize);
  unbindFit = bindScreenFit(screenRef.value);
  screenSocket = createScreenSocket({
    onSnapshot: applySnapshot,
    onStatus: (status) => { connStatus.value = status; }
  });
});

onBeforeUnmount(() => {
  stopTimer();
  clearTimeout(resizeTimer);
  window.removeEventListener('resize', handleResize);
  if (screenSocket) {
    screenSocket.close();
    screenSocket = null;
  }
  if (unbindFit) {
    unbindFit();
    unbindFit = null;
  }
  charts.forEach((c) => c.dispose());
  charts.clear();
});

function handleResize() {
  clearTimeout(resizeTimer);
  resizeTimer = setTimeout(() => {
    charts.forEach((c) => c.resize());
  }, 150);
}
</script>

<style scoped>
.stream-dashboard {
  overflow: hidden;
}
.stream-dashboard h2 {
  margin: 0;
}
.dashboard-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 16px;
}
.title-row {
  display: flex;
  align-items: center;
  gap: 12px;
}
.header-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.refresh-time {
  font-size: 12px;
  color: #909399;
}
.stream-tip {
  margin-bottom: 16px;
}
.stat-card {
  text-align: center;
}
.stat-value {
  font-size: 26px;
  font-weight: bold;
}
.stat-label {
  margin-top: 8px;
  color: #666;
  font-size: 13px;
}
.chart-row {
  margin-top: 16px;
}
.chart {
  height: 300px;
}
</style>
