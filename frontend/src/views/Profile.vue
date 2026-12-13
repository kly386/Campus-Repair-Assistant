<template>
  <div class="profile-page">
    <div class="page-header">
      <div class="title-block">
        <h2 class="page-title">我的画像</h2>
        <p class="page-subtitle">行为埋点采集 → 内存实时特征 → 定时快照落库</p>
      </div>
      <div class="header-actions">
        <el-tag :type="profile.realtime ? 'success' : 'info'" effect="plain" class="src-tag">
          {{ profile.realtime ? '实时（内存）' : '快照（数据库）' }}
        </el-tag>
        <el-button class="hdr-btn" :loading="loading" @click="loadAll">刷新</el-button>
      </div>
    </div>

    <div class="stat-grid">
      <el-card v-for="item in statCards" :key="item.label" class="stat-card" shadow="never">
        <div class="stat-label">{{ item.label }}</div>
        <div class="stat-value" :style="{ color: item.color }">{{ item.value }}</div>
        <div class="stat-extra">{{ item.extra }}</div>
      </el-card>
    </div>

    <el-card class="content-card" shadow="never">
      <div class="card-title">兴趣标签与活跃度</div>
      <div class="tag-row">
        <span class="tag-label">活跃度</span>
        <el-tag :type="levelType" effect="dark">{{ profile.activeLevel || '低活跃' }}</el-tag>
        <span class="tag-label">兴趣标签</span>
        <el-tag v-for="tag in tags" :key="tag" effect="plain" class="interest-tag">{{ tag }}</el-tag>
        <span v-if="!tags.length" class="empty-hint">暂无标签，先点几个赞试试</span>
      </div>
      <div class="tag-row secondary">
        <span class="tag-label">最常交互</span>
        <span class="plain-value">{{ targetLabel(profile.hotTargetType) }}</span>
        <span class="tag-label">最常访问</span>
        <span class="plain-value">{{ profile.hotPage || '—' }}</span>
        <span class="tag-label">快照时间</span>
        <span class="plain-value">{{ formatTime(profile.snapshotTime) }}</span>
      </div>
    </el-card>

    <el-card class="content-card" shadow="never">
      <div class="card-title">
        我的交互图
        <span class="card-sub">近 30 天用户-页面-资源关系，边越粗代表行为权重越高</span>
      </div>
      <div class="graph-layout">
        <div ref="graphRef" v-loading="graphLoading" class="graph-canvas"></div>
        <div class="graph-side">
          <div class="graph-side-title">交互 Top 资源</div>
          <el-empty v-if="!graph.topTargets?.length" description="还没有交互数据" :image-size="56" />
          <div v-for="target in graph.topTargets" :key="`${target.targetType}:${target.targetId}`"
               class="top-target">
            <el-tag size="small" effect="plain">{{ targetLabel(target.targetType) }}</el-tag>
            <span class="top-target-label">{{ target.label }}</span>
            <span class="top-target-count">{{ target.count }} 次</span>
          </div>
        </div>
      </div>
    </el-card>

    <el-card class="content-card" shadow="never">
      <div class="card-title">
        为你推荐（画像打分）
        <span class="card-sub">内容热度 + 你的点击/点赞/收藏/分享 + 类别偏好 + 新鲜度</span>
      </div>
      <el-empty v-if="!recommend.length" description="暂无已审核知识条目" :image-size="72" />
      <div v-else class="rec-grid">
        <div
          v-for="item in recommend"
          :key="item.id"
          class="rec-card"
          @click="onCardClick(item)"
        >
          <div class="rec-title">{{ item.title || item.keyword || '知识条目' }}</div>
          <div class="rec-meta">
            <el-tag size="small" type="success" effect="plain">推荐分 {{ item.score }}</el-tag>
            <span class="rec-reason">{{ item.reason }}</span>
          </div>
          <div v-if="item.signals?.length" class="rec-signals">
            <el-tag v-for="signal in item.signals" :key="signal" size="small" effect="plain" type="info">
              {{ signal }}
            </el-tag>
          </div>
          <div class="rec-question">{{ item.question }}</div>
          <div class="rec-answer">{{ item.answer }}</div>
          <div class="rec-actions" @click.stop>
            <el-button
              size="small"
              :type="liked.has(item.id) ? 'primary' : ''"
              @click="onAction('like', item)"
            >
              点赞
            </el-button>
            <el-button
              size="small"
              :type="favorited.has(item.id) ? 'warning' : ''"
              @click="onAction('favorite', item)"
            >
              收藏
            </el-button>
            <el-button size="small" @click="onAction('share', item)">分享</el-button>
          </div>
        </div>
      </div>
    </el-card>

    <el-card class="content-card" shadow="never">
      <div class="card-title">
        最近埋点
        <span class="card-sub">每 10 秒自动刷新，页面切到后台时暂停轮询</span>
      </div>
      <el-table :data="events" size="small" class="event-table">
        <el-table-column prop="eventType" label="事件" width="110" />
        <el-table-column prop="targetType" label="对象类型" width="110" />
        <el-table-column prop="targetId" label="对象ID" width="90" />
        <el-table-column prop="page" label="页面" min-width="140" show-overflow-tooltip />
        <el-table-column label="停留" width="100">
          <template #default="{ row }">{{ row.durationMs ? `${row.durationMs} ms` : '—' }}</template>
        </el-table-column>
        <el-table-column prop="eventTime" label="时间" width="200" />
        <template #empty>
          <el-empty description="暂无埋点数据" :image-size="64" />
        </template>
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import * as echarts from 'echarts';
import { getInteractionGraph, getMyEvents, getMyProfile, getRecommended } from '../api/profile';
import { getApiErrorInfo } from '../api/http';
import { track } from '../utils/track';

const REFRESH_MS = 10000;

const loading = ref(false);
const profile = reactive({
  realtime: false,
  eventTotal: 0,
  clickCnt: 0,
  likeCnt: 0,
  favoriteCnt: 0,
  shareCnt: 0,
  stayCnt: 0,
  avgStayMs: 0,
  hotTargetType: '',
  hotPage: '',
  activeLevel: '低活跃',
  interestTags: '',
  snapshotTime: null
});
const tags = computed(() =>
  String(profile.interestTags || '')
    .split(',')
    .map((tag) => tag.trim())
    .filter(Boolean)
);
const events = ref([]);
const recommend = ref([]);
const liked = reactive(new Set());
const favorited = reactive(new Set());

const graphRef = ref(null);
const graphLoading = ref(false);
const graph = reactive({ nodes: [], edges: [], topTargets: [] });

let timer = null;
let graphChart = null;
let graphObserver = null;

const statCards = computed(() => [
  { label: '总事件数', value: profile.eventTotal ?? 0, extra: '所有埋点累计', color: '#409eff' },
  { label: '点击', value: profile.clickCnt ?? 0, extra: 'click', color: '#409eff' },
  { label: '点赞', value: profile.likeCnt ?? 0, extra: 'like', color: '#f56c6c' },
  { label: '收藏', value: profile.favoriteCnt ?? 0, extra: 'favorite', color: '#e6a23c' },
  { label: '分享', value: profile.shareCnt ?? 0, extra: 'share', color: '#67c23a' },
  { label: '平均停留', value: formatMs(profile.avgStayMs), extra: `样本 ${profile.stayCnt ?? 0} 次`, color: '#909399' }
]);

const levelType = computed(() => {
  if (profile.activeLevel === '高活跃') {return 'danger';}
  if (profile.activeLevel === '中活跃') {return 'warning';}
  return 'info';
});

function formatMs(ms) {
  const value = Number(ms || 0);
  if (value < 1000) {return `${value} ms`;}
  if (value < 60000) {return `${(value / 1000).toFixed(1)} s`;}
  return `${(value / 60000).toFixed(1)} min`;
}

function formatTime(value) {
  if (!value) {return '—';}
  return String(value).replace('T', ' ').slice(0, 19);
}

function targetLabel(type) {
  const map = {
    user: '用户', page: '页面', order: '工单', knowledge: '知识条目',
    repair: '报修', search: '搜索'
  };
  return map[type] || type || '—';
}

async function loadProfile() {
  const data = await getMyProfile();
  Object.assign(profile, data);
}

async function loadEvents() {
  events.value = await getMyEvents();
}

async function loadAll() {
  loading.value = true;
  try {
    await Promise.all([loadProfile(), loadEvents(), loadGraph()]);
  } catch (err) {
    ElMessage.error('画像加载失败：' + getApiErrorInfo(err).message);
  } finally {
    loading.value = false;
  }
}

async function loadGraph() {
  graphLoading.value = true;
  try {
    const data = await getInteractionGraph(30);
    Object.assign(graph, data || {});
  } catch {
    Object.assign(graph, { nodes: [], edges: [], topTargets: [] });
  } finally {
    graphLoading.value = false;
    await nextTick();
    renderGraph();
  }
}

/** 用 ECharts 力导向图展示用户-页面-资源关系，边宽代表行为权重 */
function renderGraph() {
  if (!graphRef.value) {
    return;
  }
  if (!graphChart) {
    graphChart = echarts.init(graphRef.value);
    if (window.ResizeObserver) {
      graphObserver = new ResizeObserver(() => graphChart?.resize());
      graphObserver.observe(graphRef.value);
    }
  }
  const nodes = graph.nodes || [];
  if (!nodes.length) {
    graphChart.clear();
    return;
  }
  const nameById = new Map(nodes.map((node) => [node.id, node.name]));
  const categoryIndex = { user: 0, page: 1, knowledge: 2, order: 3, repair: 3 };
  const nodeData = nodes.map((node) => {
    const weight = Number(node.weight || 1);
    return {
      id: node.id,
      name: node.name,
      value: weight,
      category: categoryIndex[node.category] ?? 4,
      symbolSize: Math.min(46, 14 + Math.log2(weight + 1) * 7)
    };
  });
  const links = (graph.edges || []).map((edge) => ({
    source: edge.source,
    target: edge.target,
    value: edge.count,
    lineStyle: {
      width: Math.min(6, 1 + Math.log2(Number(edge.count || 1) + 1)),
      opacity: edge.type === 'context' ? 0.28 : 0.55,
      curveness: 0.08
    }
  }));
  graphChart.setOption({
    tooltip: {
      confine: true,
      formatter: (params) => {
        if (params.dataType === 'edge') {
          const from = nameById.get(params.data.source) || params.data.source;
          const to = nameById.get(params.data.target) || params.data.target;
          return `${from} → ${to}<br/>交互 ${params.data.value} 次`;
        }
        return `${params.name}<br/>行为权重 ${params.value}`;
      }
    },
    legend: {
      bottom: 0,
      data: ['用户', '页面', '知识', '工单', '其他'],
      textStyle: { fontSize: 11 }
    },
    series: [{
      type: 'graph',
      layout: 'force',
      roam: true,
      draggable: true,
      categories: [{ name: '用户' }, { name: '页面' }, { name: '知识' }, { name: '工单' }, { name: '其他' }],
      data: nodeData,
      links,
      force: { repulsion: 130, edgeLength: [50, 150], gravity: 0.09 },
      label: {
        show: true,
        fontSize: 11,
        formatter: (params) => (params.name && params.name.length > 14
          ? `${params.name.slice(0, 14)}…`
          : params.name)
      },
      lineStyle: { color: 'source', opacity: 0.5 },
      emphasis: { focus: 'adjacency', lineStyle: { width: 4 } }
    }]
  }, true);
}

async function loadRecommend() {
  try {
    const list = await getRecommended();
    recommend.value = list;
    // 曝光埋点：推荐位展示即记录一次 impression
    list.forEach((item) => track('impression', { targetType: 'knowledge', targetId: item.id }));
  } catch {
    recommend.value = [];
  }
}

function onCardClick(item) {
  track('click', { targetType: 'knowledge', targetId: item.id });
}

async function onAction(type, item) {
  if (type === 'like') {
    if (liked.has(item.id)) {
      liked.delete(item.id);
    } else {
      liked.add(item.id);
    }
  }
  if (type === 'favorite') {
    if (favorited.has(item.id)) {
      favorited.delete(item.id);
    } else {
      favorited.add(item.id);
    }
  }
  track(type, { targetType: 'knowledge', targetId: item.id });
  if (type === 'share') {
    const link = `${location.origin}/dashboard#knowledge-${item.id}`;
    try {
      await navigator.clipboard?.writeText(link);
      ElMessage.success('链接已复制');
    } catch {
      ElMessage.info(link);
    }
  }
  // 交互后立刻刷新画像，体现「实时特征」
  loadProfile().catch(() => {});
}

onMounted(() => {
  loadAll();
  loadRecommend();
  // 前端定时器只做轻量轮询；页面隐藏时暂停，避免后台空跑（PPT 定时器坑点）
  timer = setInterval(() => {
    if (!document.hidden) {
      loadProfile().catch(() => {});
      loadEvents().catch(() => {});
    }
  }, REFRESH_MS);
});

onBeforeUnmount(() => {
  // 组件卸载必须清理定时器，否则路由切走后仍在轮询
  clearInterval(timer);
  timer = null;
  graphObserver?.disconnect();
  graphObserver = null;
  graphChart?.dispose();
  graphChart = null;
});
</script>

<style scoped>
.profile-page {
  padding: 16px 20px 32px;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-end;
  margin-bottom: 14px;
}

.page-title {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
}

.page-subtitle {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.src-tag {
  font-size: 12px;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}

.stat-card {
  border-radius: 8px;
}

.stat-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.stat-value {
  margin-top: 6px;
  font-size: 24px;
  font-weight: 600;
  line-height: 1.2;
}

.stat-extra {
  margin-top: 4px;
  font-size: 11px;
  color: var(--el-text-color-placeholder);
}

.content-card {
  margin-bottom: 12px;
  border-radius: 8px;
}

.card-title {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 12px;
  font-size: 14px;
  font-weight: 600;
}

.card-sub {
  font-size: 11px;
  font-weight: 400;
  color: var(--el-text-color-secondary);
}

.tag-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.tag-row.secondary {
  margin-top: 12px;
  font-size: 12px;
  color: var(--el-text-color-regular);
}

.tag-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.empty-hint {
  font-size: 12px;
  color: var(--el-text-color-placeholder);
}

.rec-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: 12px;
}

.rec-card {
  padding: 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  cursor: pointer;
  transition: box-shadow 0.2s, border-color 0.2s;
}

.rec-card:hover {
  border-color: var(--el-color-primary-light-5);
  box-shadow: 0 2px 12px rgb(0 0 0 / 6%);
}

.rec-title {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 6px;
}

.rec-question {
  font-size: 12px;
  color: var(--el-text-color-regular);
  margin-bottom: 6px;
}

.rec-answer {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.rec-actions {
  margin-top: 10px;
  display: flex;
  gap: 8px;
}

.graph-layout {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(220px, 1fr);
  gap: 16px;
}

.graph-canvas {
  width: 100%;
  height: 340px;
}

.graph-side {
  border-left: 1px dashed var(--el-border-color-lighter);
  padding-left: 14px;
}

.graph-side-title {
  margin-bottom: 10px;
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-regular);
}

.top-target {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 0;
  border-bottom: 1px dashed var(--el-border-color-lighter);
  font-size: 12px;
}

.top-target-label {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.top-target-count {
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}

.rec-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.rec-reason {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.rec-signals {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-bottom: 6px;
}

@media (max-width: 900px) {
  .graph-layout {
    grid-template-columns: 1fr;
  }

  .graph-side {
    border-left: none;
    padding-left: 0;
  }
}

.event-table {
  width: 100%;
}
</style>
