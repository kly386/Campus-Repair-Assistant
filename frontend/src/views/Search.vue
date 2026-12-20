<template>
  <div class="search-page">
    <section class="hero">
      <div class="hero-top">
        <div>
          <h1>全站搜索</h1>
          <p>Elasticsearch 全文检索 · 输入联想 · 关键词高亮 · 语义搜索 · 错别字容错 · 千万级深分页</p>
        </div>
        <div v-if="showAdmin && adminStatus" class="hero-badges">
          <span class="status-pill" :class="{ ok: adminStatus.esReachable }">
            <i></i>{{ adminStatus.esReachable ? 'ES 已连接' : 'ES 未连接' }}
          </span>
          <span class="status-pill">业务文档 {{ adminStatus.businessCount ?? '-' }}</span>
          <span class="status-pill">压测文档 {{ adminStatus.benchCount ?? '-' }}</span>
        </div>
      </div>

      <div class="search-line">
        <el-autocomplete
          v-model="query"
          class="search-autocomplete"
          :fetch-suggestions="fetchSuggestions"
          :trigger-on-focus="false"
          clearable
          placeholder="试试：热水器不出热水、宿舍漏水、路由器断网……"
          @select="onSuggestSelect"
          @keyup.enter="doSearch(1)"
        >
          <template #prefix>
            <el-icon><Search /></el-icon>
          </template>
          <template #default="{ item }">
            <div class="suggest-item">
              <span class="suggest-text">{{ item.value }}</span>
              <el-tag v-if="item.type" size="small" effect="plain">{{ suggestType(item.type) }}</el-tag>
            </div>
          </template>
        </el-autocomplete>
        <el-button class="search-btn" type="primary" :loading="loading" @click="doSearch(1)">
          搜索
        </el-button>
      </div>

      <div class="search-options">
        <el-radio-group v-model="mode" size="small" @change="doSearch(1)">
          <el-radio-button value="AUTO">智能纠错</el-radio-button>
          <el-radio-button value="FUZZY">错别字容错</el-radio-button>
          <el-radio-button value="FULLTEXT">全文检索</el-radio-button>
          <el-radio-button value="SEMANTIC">语义搜索</el-radio-button>
        </el-radio-group>
        <el-select v-model="docType" size="small" class="type-select" @change="doSearch(1)">
          <el-option label="全部类型" value="ALL" />
          <el-option label="报修工单" value="ORDER" />
          <el-option label="知识库" value="KNOWLEDGE" />
        </el-select>
        <el-switch v-model="highlight" size="small" active-text="高亮命中词" @change="doSearch(1)" />
      </div>

      <div class="hot-words">
        <span>试试：</span>
        <button v-for="word in hotWords" :key="word" type="button" @click="applyHotWord(word)">
          {{ word }}
        </button>
      </div>
    </section>

    <el-alert
      v-if="result?.typoCorrected"
      class="tip-alert"
      type="warning"
      :closable="false"
      show-icon
      :title="`已自动纠正为「${result.correctedQuery}」，并按纠正后的关键词检索`"
    />
    <el-alert
      v-if="result?.note"
      class="tip-alert"
      type="info"
      :closable="false"
      show-icon
      :title="result.note"
    />

    <section v-if="result" class="results-card">
      <div class="result-summary">
        <span>找到 <strong>{{ result.total }}</strong> 条结果</span>
        <span v-if="result.tookMs">ES 耗时 {{ result.tookMs }} ms</span>
        <span v-if="result.mode">模式 {{ modeLabel(result.mode) }}</span>
      </div>

      <el-skeleton v-if="loading" :rows="5" animated />
      <el-empty v-else-if="!result.items?.length" description="没有找到匹配内容，换个关键词试试" />

      <template v-else>
        <article
          v-for="hit in result.items"
          :key="hit.id"
          class="result-item"
          :data-track-type="hit.docType === 'ORDER' ? 'order' : hit.docType === 'KNOWLEDGE' ? 'knowledge' : 'search'"
          :data-track-id="hit.businessId || hit.id"
          data-track-page="/search"
          @click="openHit(hit)"
        >
          <div class="result-head">
            <el-tag size="small" :type="hit.docType === 'ORDER' ? 'warning' : 'success'" effect="light">
              {{ hit.docType === 'ORDER' ? '报修工单' : hit.docType === 'KNOWLEDGE' ? '知识库' : '压测数据' }}
            </el-tag>
            <h3 v-if="hit.titleHtml" v-html="hit.titleHtml"></h3>
            <h3 v-else>{{ hit.title }}</h3>
          </div>
          <p v-if="hit.contentHtml" class="result-content" v-html="hit.contentHtml"></p>
          <p v-else class="result-content">{{ hit.content }}</p>
          <div class="result-meta">
            <span v-if="hit.orderNo">工单号：{{ hit.orderNo }}</span>
            <span v-if="hit.building">位置：{{ hit.building }} {{ hit.room || '' }}</span>
            <span v-if="hit.createdAt">创建：{{ hit.createdAt }}</span>
            <span v-if="hit.score">相关度：{{ hit.score.toFixed(2) }}</span>
          </div>
        </article>
      </template>

      <div v-if="result.items?.length" class="pager-bar">
        <span class="pager-total">共 {{ result.total }} 条</span>
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="size"
          :total="result.total"
          :page-sizes="[10, 20, 50]"
          layout="sizes, prev, pager, next, jumper"
          background
          small
          @current-change="onPageChange"
          @size-change="onSizeChange"
        />
      </div>
    </section>

    <section v-if="showAdmin" class="admin-card">
      <div class="section-head">
        <div>
          <h2>搜索运维与千万级压测</h2>
          <p>维护 ES 索引、生成 1000 万条演示数据；仅管理员可见。</p>
        </div>
        <el-button size="small" :loading="statusLoading" @click="loadAdminStatus">刷新状态</el-button>
      </div>

      <div class="admin-grid">
        <div class="admin-block">
          <h3>业务索引</h3>
          <p class="muted">把 MySQL 现有工单和已审核知识库全量重建到 ES。双写与 binlog 同步也使用同一套文档结构。</p>
          <div class="button-row">
            <el-button type="primary" :loading="reindexing" @click="runReindex">全量重建索引</el-button>
          </div>
        </div>

        <div class="admin-block">
          <h3>压测数据</h3>
          <p class="muted">默认生成 1000 万条含“漏水”的文档，用于验证 offset=4100000 后取 10 条。</p>
          <div class="button-row">
            <el-input-number v-model="benchTotal" :min="1000" :max="50000000" :step="1000000" size="small" />
            <el-checkbox v-model="benchReset">先删除旧索引</el-checkbox>
            <el-button type="primary" :disabled="bench.running" @click="startBench">开始生成</el-button>
            <el-button :disabled="!bench.running" @click="cancelBench">取消</el-button>
            <el-button type="danger" plain :disabled="bench.running" @click="dropBench">删除压测索引</el-button>
          </div>
          <div class="bench-progress">
            <div class="bench-line">
              <span>{{ bench.message || '尚未生成压测数据' }}</span>
              <span>{{ bench.generated || 0 }} / {{ bench.total || benchTotal }}</span>
            </div>
            <el-progress :percentage="benchPercent" :status="bench.error ? 'exception' : undefined" />
            <div v-if="bench.error" class="bench-error">{{ bench.error }}</div>
            <div v-else-if="bench.elapsedMs" class="muted">
              用时 {{ (bench.elapsedMs / 1000).toFixed(1) }} 秒
              <span v-if="bench.indexedCount">，ES 实际文档数 {{ bench.indexedCount }}</span>
            </div>
          </div>
        </div>
      </div>

      <div class="cdc-line" v-if="adminStatus?.cdc">
        binlog CDC：{{ adminStatus.cdc.enabled ? (adminStatus.cdc.connected ? '已连接' : '已启用但未连接') : '未启用' }}
        <span class="muted">（{{ adminStatus.cdc.host }} / {{ adminStatus.cdc.database }}）</span>
      </div>
    </section>

    <section class="deep-card">
      <div class="section-head">
        <div>
          <h2>千万级深分页对比</h2>
          <p>同一个查询、同一个偏移量，对比 <code>from</code> 与 <code>search_after</code> 的耗时。</p>
        </div>
        <div class="deep-actions">
          <el-input-number v-model="deepOffset" :min="0" :max="9999999" :step="100000" size="small" />
          <el-button type="primary" :loading="deepLoading" @click="compareDeepPage">开始对比</el-button>
        </div>
      </div>

      <div class="deep-grid">
        <div class="deep-block">
          <h3>from（深度偏移）</h3>
          <template v-if="fromResult">
            <div class="timing">{{ fromResult.wallMs }} <small>ms</small></div>
            <p class="muted">ES took {{ fromResult.tookMs }} ms · 总数 {{ fromResult.total }}</p>
            <p class="note">{{ fromResult.note }}</p>
            <ol class="deep-list">
              <li v-for="hit in fromResult.items" :key="hit.id">#{{ hit.seq }} {{ hit.title }}</li>
            </ol>
          </template>
          <el-empty v-else description="尚未执行" :image-size="56" />
        </div>

        <div class="deep-block">
          <h3>search_after（游标）</h3>
          <template v-if="afterResult">
            <div class="timing">{{ afterResult.wallMs }} <small>ms</small></div>
            <p class="muted">ES took {{ afterResult.tookMs }} ms · 总数 {{ afterResult.total }}</p>
            <p class="note">{{ afterResult.note }}</p>
            <ol class="deep-list">
              <li v-for="hit in afterResult.items" :key="hit.id">#{{ hit.seq }} {{ hit.title }}</li>
            </ol>
          </template>
          <el-empty v-else description="尚未执行" :image-size="56" />
        </div>
      </div>
    </section>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Search } from '@element-plus/icons-vue';
import { useRouter } from 'vue-router';
import { hasPermission } from '../auth/session';
import { formatApiError } from '../api/http';
import {
  cancelBenchGenerate,
  deepPage,
  deleteBenchIndex,
  generateBenchData,
  reindexSearch,
  searchAdminStatus,
  searchDocuments,
  suggestSearch
} from '../api/search';

const router = useRouter();

defineOptions({ name: 'SearchView' });

const hotWords = ['热水器', '宿舍漏水', '路由器断网', '空调不制冷', '门锁打不开'];
const query = ref('');
const mode = ref('AUTO');
const docType = ref('ALL');
const highlight = ref(true);
const page = ref(1);
const size = ref(10);
const loading = ref(false);
const result = ref(null);

const showAdmin = computed(() => hasPermission('search:manage'));
const adminStatus = ref(null);
const statusLoading = ref(false);
const reindexing = ref(false);
const benchTotal = ref(10000000);
const benchReset = ref(false);
const bench = computed(() => adminStatus.value?.bench || {});
const benchPercent = computed(() => {
  const total = Number(bench.value.total || benchTotal.value || 1);
  const generated = Number(bench.value.generated || 0);
  return Math.min(100, Math.max(0, Math.round((generated / total) * 100)));
});

const deepOffset = ref(4100000);
const deepLoading = ref(false);
const fromResult = ref(null);
const afterResult = ref(null);

let statusTimer = null;

function suggestType(type) {
  return ({ COMPLETION: '联想', TITLE: '标题', CORRECTION: '纠错' })[type] || type;
}

function modeLabel(value) {
  return ({
    FULLTEXT: '全文检索',
    FUZZY: '错别字容错',
    AUTO: '智能纠错',
    SEMANTIC: '语义搜索',
    SEMANTIC_VECTOR: 'ES kNN 语义',
    SEMANTIC_FALLBACK: '同义词降级'
  })[value] || value;
}

async function fetchSuggestions(text, callback) {
  const keyword = String(text || '').trim();
  if (!keyword) {
    callback([]);
    return;
  }
  try {
    const items = await suggestSearch(keyword, 8);
    callback(items.map((item) => ({
      value: item.text,
      type: item.type,
      docType: item.docType,
      businessId: item.businessId
    })));
  } catch {
    callback([]);
  }
}

function onSuggestSelect(item) {
  query.value = item.value;
  doSearch(1);
}

function applyHotWord(word) {
  query.value = word;
  doSearch(1);
}

async function doSearch(targetPage = 1) {
  const keyword = query.value.trim();
  if (!keyword) {
    result.value = null;
    ElMessage.warning('请输入搜索关键词');
    return;
  }
  loading.value = true;
  page.value = targetPage;
  try {
    result.value = await searchDocuments({
      q: keyword,
      docType: docType.value,
      mode: mode.value,
      page: page.value,
      size: size.value,
      highlight: highlight.value
    });
  } catch (error) {
    ElMessage.error(formatApiError(error));
  } finally {
    loading.value = false;
  }
}

function onPageChange(value) {
  page.value = value;
  doSearch(value);
}

function onSizeChange(value) {
  size.value = value;
  doSearch(1);
}

function openHit(hit) {
  if (!hit.route) {
    return;
  }
  router.push(hit.route).catch(() => {});
}

async function loadAdminStatus(silent = false) {
  if (!showAdmin.value) {
    return;
  }
  if (!silent) {
    statusLoading.value = true;
  }
  try {
    adminStatus.value = await searchAdminStatus();
    syncStatusTimer();
  } catch (error) {
    if (!silent) {
      ElMessage.error(formatApiError(error));
    }
  } finally {
    statusLoading.value = false;
  }
}

function syncStatusTimer() {
  const running = Boolean(adminStatus.value?.bench?.running);
  if (running && !statusTimer) {
    statusTimer = setInterval(() => loadAdminStatus(true), 2500);
  } else if (!running && statusTimer) {
    clearInterval(statusTimer);
    statusTimer = null;
  }
}

async function runReindex() {
  reindexing.value = true;
  try {
    const data = await reindexSearch();
    ElMessage.success(`重建完成：工单 ${data.orders} 条、知识库 ${data.knowledge} 条`);
    await loadAdminStatus();
  } catch (error) {
    ElMessage.error(formatApiError(error));
  } finally {
    reindexing.value = false;
  }
}

async function startBench() {
  if (Number(benchTotal.value) >= 1000000) {
    try {
      await ElMessageBox.confirm(
        `将生成 ${Number(benchTotal.value).toLocaleString()} 条压测数据，可能持续较长时间，是否继续？`,
        '确认生成',
        { type: 'warning' }
      );
    } catch {
      return;
    }
  }
  try {
    const data = await generateBenchData({ total: benchTotal.value, reset: benchReset.value });
    if (adminStatus.value) {
      adminStatus.value.bench = data;
    }
    syncStatusTimer();
    ElMessage.success('压测数据生成任务已启动');
  } catch (error) {
    ElMessage.error(formatApiError(error));
  }
}

async function cancelBench() {
  try {
    await cancelBenchGenerate();
    ElMessage.info('已请求取消，当前批次结束后停止');
  } catch (error) {
    ElMessage.error(formatApiError(error));
  }
}

async function dropBench() {
  try {
    await ElMessageBox.confirm('删除压测索引后需要重新生成数据，是否继续？', '确认删除', { type: 'warning' });
    const data = await deleteBenchIndex();
    if (adminStatus.value) {
      adminStatus.value.bench = data;
    }
    ElMessage.success('压测索引已删除');
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(formatApiError(error));
    }
  }
}

async function compareDeepPage() {
  deepLoading.value = true;
  try {
    fromResult.value = await deepPage({
      q: '漏水',
      offset: deepOffset.value,
      size: 10,
      mode: 'FROM',
      pit: false
    });
    afterResult.value = await deepPage({
      q: '漏水',
      offset: deepOffset.value,
      size: 10,
      mode: 'SEARCH_AFTER',
      pit: false
    });
  } catch (error) {
    ElMessage.error(formatApiError(error));
  } finally {
    deepLoading.value = false;
  }
}

onMounted(() => {
  if (showAdmin.value) {
    loadAdminStatus(true);
  }
});

onBeforeUnmount(() => {
  if (statusTimer) {
    clearInterval(statusTimer);
    statusTimer = null;
  }
});
</script>

<style scoped>
.search-page { display: flex; flex-direction: column; gap: 18px; }
.hero,
.results-card,
.admin-card,
.deep-card {
  border: 1px solid #e2eef8;
  border-radius: 18px;
  background: #fff;
  box-shadow: 0 10px 26px rgba(69, 116, 155, .06);
}
.hero {
  padding: 26px 28px 22px;
  background:
    radial-gradient(circle at 92% 10%, rgba(94, 196, 189, .18), transparent 34%),
    linear-gradient(135deg, #f8fcff 0%, #eef8ff 100%);
}
.hero-top { display: flex; align-items: flex-start; justify-content: space-between; gap: 18px; }
.hero h1 { margin: 0; color: #23445e; font-size: 25px; letter-spacing: .5px; }
.hero p { margin: 8px 0 0; color: #7890a4; font-size: 13px; }
.hero-badges { display: flex; flex-wrap: wrap; gap: 8px; justify-content: flex-end; }
.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 11px;
  border: 1px solid #dcebf7;
  border-radius: 999px;
  background: rgba(255, 255, 255, .78);
  color: #648097;
  font-size: 12px;
  white-space: nowrap;
}
.status-pill i { width: 7px; height: 7px; border-radius: 50%; background: #d46d6d; }
.status-pill.ok i { background: #49b78a; }
.search-line { display: flex; gap: 10px; margin-top: 22px; }
.search-autocomplete { flex: 1; }
.search-autocomplete :deep(.el-input__wrapper) {
  height: 52px;
  border-radius: 14px;
  background: #fff;
  box-shadow: 0 6px 18px rgba(63, 114, 158, .08);
}
.search-autocomplete :deep(.el-input__inner) { font-size: 15px; }
.search-btn { height: 52px; padding: 0 30px; border-radius: 14px; font-size: 15px; }
.search-options { display: flex; flex-wrap: wrap; align-items: center; gap: 14px; margin-top: 15px; }
.type-select { width: 132px; }
.hot-words { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-top: 16px; color: #8da1b3; font-size: 12px; }
.hot-words button {
  border: 1px solid #dbebf8;
  border-radius: 999px;
  background: rgba(255, 255, 255, .8);
  color: #4d7da3;
  padding: 5px 11px;
  font-size: 12px;
  cursor: pointer;
}
.hot-words button:hover { border-color: #8ec2ea; color: #2677b8; background: #f4fbff; }
.suggest-item { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.suggest-text { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tip-alert { border-radius: 12px; }
.results-card { padding: 18px 22px 20px; min-height: 160px; }
.result-summary { display: flex; flex-wrap: wrap; gap: 18px; padding-bottom: 12px; border-bottom: 1px solid #eef4f9; color: #8a9daf; font-size: 12px; }
.result-summary strong { color: #2f7fc8; font-size: 14px; }
.result-item { padding: 16px 2px; border-bottom: 1px dashed #edf3f8; cursor: pointer; transition: background .18s, padding .18s; }
.result-item:last-of-type { border-bottom: none; }
.result-item:hover { background: #f7fcff; padding-left: 10px; padding-right: 10px; border-radius: 10px; }
.result-head { display: flex; align-items: flex-start; gap: 10px; }
.result-head h3 { margin: 0; color: #27577e; font-size: 16px; line-height: 1.5; font-weight: 600; }
.result-head h3 :deep(mark),
.result-content :deep(mark) { color: #9a5b00; background: #ffe7a8; border-radius: 3px; padding: 0 2px; }
.result-content { margin: 8px 0 9px; color: #5f768a; font-size: 13px; line-height: 1.65; }
.result-meta { display: flex; flex-wrap: wrap; gap: 14px; color: #9aabba; font-size: 12px; }
.pager-bar { display: flex; align-items: center; justify-content: space-between; padding-top: 16px; }
.pager-total { color: #8a9daf; font-size: 12px; }
.admin-card,
.deep-card { padding: 22px 24px; }
.section-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 18px; }
.section-head h2 { margin: 0; color: #274960; font-size: 18px; }
.section-head p { margin: 7px 0 0; color: #8a9daf; font-size: 12px; }
.admin-grid { display: grid; grid-template-columns: 1fr 1.4fr; gap: 16px; margin-top: 18px; }
.admin-block { border: 1px solid #e7f1f9; border-radius: 14px; background: #fbfdff; padding: 16px 18px; }
.admin-block h3 { margin: 0 0 8px; color: #365c77; font-size: 14px; }
.muted { color: #8fa2b4; font-size: 12px; line-height: 1.6; }
.button-row { display: flex; flex-wrap: wrap; align-items: center; gap: 9px; margin-top: 14px; }
.bench-progress { margin-top: 16px; }
.bench-line { display: flex; justify-content: space-between; gap: 12px; margin-bottom: 7px; color: #748a9d; font-size: 12px; }
.bench-error { margin-top: 6px; color: #cf5353; font-size: 12px; }
.cdc-line { margin-top: 14px; padding-top: 14px; border-top: 1px dashed #e7f1f9; color: #5c758a; font-size: 12px; }
.deep-actions { display: flex; align-items: center; gap: 10px; }
.deep-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; margin-top: 18px; }
.deep-block { border: 1px solid #e7f1f9; border-radius: 14px; background: #fbfdff; padding: 16px 18px; min-height: 150px; }
.deep-block h3 { margin: 0 0 10px; color: #365c77; font-size: 14px; }
.timing { color: #2f7fc8; font-size: 28px; font-weight: 700; line-height: 1.1; }
.timing small { font-size: 12px; font-weight: 400; color: #7f95a8; }
.note { margin: 8px 0; color: #8298aa; font-size: 12px; line-height: 1.55; }
.deep-list { margin: 10px 0 0; padding-left: 20px; color: #5f768a; font-size: 12px; line-height: 1.8; }
@media (max-width: 960px) {
  .admin-grid, .deep-grid { grid-template-columns: 1fr; }
  .hero-top, .section-head { flex-direction: column; }
}
</style>
