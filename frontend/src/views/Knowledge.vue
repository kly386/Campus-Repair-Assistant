<template>
  <div class="kb-page">
    <div class="page-header">
      <div class="title-block">
        <h2 class="page-title">知识库管理</h2>
        <p class="page-subtitle">结构化知识维护、审核、索引状态与检索测试</p>
      </div>
      <div class="header-actions">
        <el-button class="hdr-btn" @click="goDocuments">文档库</el-button>
        <el-button class="hdr-btn" :loading="cacheLoading" @click="loadCacheStatus">缓存状态</el-button>
        <el-button class="hdr-btn" :loading="cacheRefreshing" @click="doRefreshCache">重建缓存</el-button>
        <el-button class="hdr-btn" :loading="loading" @click="loadAll">刷新</el-button>
        <el-button class="hdr-btn" type="primary" @click="openCreate">新增知识</el-button>
      </div>
    </div>

    <!-- 精简统计总览（真实数据） -->
    <el-row :gutter="12" class="stats-row">
      <el-col :xs="12" :sm="8" :md="4">
        <el-card shadow="never" class="stat-card"><div class="stat-num">{{ stats.totalKnowledge }}</div><div class="stat-label">知识总数</div></el-card>
      </el-col>
      <el-col :xs="12" :sm="8" :md="4">
        <el-card shadow="never" class="stat-card warn"><div class="stat-num">{{ stats.pending }}</div><div class="stat-label">待审核</div></el-card>
      </el-col>
      <el-col :xs="12" :sm="8" :md="4">
        <el-card shadow="never" class="stat-card danger"><div class="stat-num">{{ stats.indexFailed }}</div><div class="stat-label">索引失败</div></el-card>
      </el-col>
      <el-col :xs="12" :sm="8" :md="4">
        <el-card shadow="never" class="stat-card ok"><div class="stat-num">{{ stats.solvedRateText }}</div><div class="stat-label">诊断解决率</div></el-card>
      </el-col>
      <el-col :xs="12" :sm="8" :md="4">
        <el-card shadow="never" class="stat-card"><div class="stat-num">{{ cacheStatus.state || '-' }}</div><div class="stat-label">缓存状态</div></el-card>
      </el-col>
      <el-col :xs="12" :sm="8" :md="4">
        <el-card shadow="never" class="stat-card"><div class="stat-num">{{ cacheStatus.totalRows ?? cacheStatus.vectorized ?? '-' }}</div><div class="stat-label">缓存文档数</div></el-card>
      </el-col>
    </el-row>

    <el-card class="content-card" shadow="never">
      <div class="toolbar">
        <el-tabs v-model="activeStatus" class="status-tabs" @tab-change="load">
          <el-tab-pane label="全部" name="" />
          <el-tab-pane label="待审核" name="PENDING" />
          <el-tab-pane label="已通过" name="APPROVED" />
          <el-tab-pane label="已驳回" name="REJECTED" />
          <el-tab-pane label="已下线" name="OFFLINE" />
        </el-tabs>
      </div>

      <div class="filters">
        <el-input v-model="keyword" class="filter-item" placeholder="搜索标题/关键词/问题/答案" clearable>
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-select v-model="filterEquipmentType" class="filter-item sm" clearable placeholder="设备类型">
          <el-option v-for="v in EQUIPMENT_TYPES" :key="v" :label="v" :value="v" />
        </el-select>
        <el-select v-model="filterFaultType" class="filter-item sm" clearable placeholder="故障类型">
          <el-option v-for="v in FAULT_TYPES" :key="v" :label="v" :value="v" />
        </el-select>
        <el-select v-model="filterSource" class="filter-item sm" clearable placeholder="来源">
          <el-option label="MANUAL" value="MANUAL" />
          <el-option label="ORDER" value="ORDER" />
        </el-select>
        <el-select v-model="filterIndexStatus" class="filter-item sm" clearable placeholder="索引状态">
          <el-option v-for="v in INDEX_STATUSES" :key="v" :label="v" :value="v" />
        </el-select>
      </div>

      <el-table :data="pagedList" v-loading="loading" size="small" class="kb-table" :row-class-name="rowClassName">
        <el-table-column prop="id" label="ID" width="68" align="center" />
        <el-table-column prop="title" label="标题" min-width="120" show-overflow-tooltip />
        <el-table-column prop="equipmentType" label="设备" width="90" show-overflow-tooltip>
          <template #default="{ row }">{{ row.equipmentType || '-' }}</template>
        </el-table-column>
        <el-table-column prop="faultType" label="故障类型" width="100" show-overflow-tooltip>
          <template #default="{ row }">{{ row.faultType || '-' }}</template>
        </el-table-column>
        <el-table-column prop="question" label="问题" min-width="160" show-overflow-tooltip />
        <el-table-column label="状态" width="90" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.reviewStatus)">{{ STATUS_TEXT[row.reviewStatus] || row.reviewStatus }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="索引" width="90" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="indexTagType(row.indexStatus)">{{ row.indexStatus || '-' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="contentVersion" label="版本" width="70" align="center">
          <template #default="{ row }">{{ row.contentVersion ?? '-' }}</template>
        </el-table-column>
        <el-table-column prop="source" label="来源" width="80" align="center" />
        <el-table-column label="操作" width="300" fixed="right" align="center">
          <template #default="{ row }">
            <div class="op-wrap">
              <el-button v-if="row.reviewStatus === 'PENDING'" class="op-btn" type="success" size="small" @click="doReview(row, 'APPROVED')">通过</el-button>
              <el-button v-if="row.reviewStatus === 'PENDING'" class="op-btn" type="danger" size="small" @click="doReview(row, 'REJECTED')">驳回</el-button>
              <el-button v-if="['OFFLINE', 'REJECTED'].includes(row.reviewStatus)" class="op-btn" type="success" size="small" plain @click="doReview(row, 'APPROVED')">上线</el-button>
              <el-button v-if="row.reviewStatus === 'APPROVED' && row.indexStatus === 'FAILED'" class="op-btn" type="warning" size="small" plain @click="doReview(row, 'APPROVED')">重试索引</el-button>
              <el-button class="op-btn" size="small" @click="openEdit(row)">编辑</el-button>
              <el-button class="op-btn" size="small" @click="openHistory(row)">历史</el-button>
              <el-button class="op-btn" type="danger" size="small" plain @click="doDelete(row)">删除</el-button>
            </div>
          </template>
        </el-table-column>
        <template #empty><el-empty description="暂无数据" :image-size="72" /></template>
      </el-table>

      <div class="pager-bar">
        <span class="pager-total">共 {{ filteredList.length }} 条</span>
        <el-pagination
          v-model:current-page="currentPage"
          v-model:page-size="pageSize"
          :page-sizes="[10, 20, 50, 100]"
          :total="filteredList.length"
          layout="sizes, prev, pager, next, jumper"
          background small
          @size-change="() => currentPage = 1"
        />
      </div>
    </el-card>

    <!-- 检索测试台（并入知识库管理页） -->
    <el-card class="content-card" shadow="never">
      <template #header>
        <div class="panel-head">
          <span>检索测试台</span>
          <span class="panel-sub">真实调用检索链路，不伪造相似度</span>
        </div>
      </template>
      <div class="rag-status-bar" style="margin: 0 0 10px 0; display:flex; gap:8px; align-items:center; flex-wrap:wrap;">
        <el-tag size="small" :type="ragStatus?.hybridEnabled ? 'success' : 'info'">Hybrid: {{ ragHybridLabel }}</el-tag>
        <el-tag size="small" :type="ragStatus?.chroma?.enabled ? 'success' : 'info'">Chroma: {{ ragChromaLabel }}</el-tag>
        <el-tag size="small" type="warning">Mode: {{ ragModeLabel }}</el-tag>
        <el-tag v-if="ragStatusError" size="small" type="danger">状态加载失败：{{ ragStatusError }}</el-tag>
        <el-button size="small" :loading="ragStatusLoading" @click="loadRagStatus">刷新状态</el-button>
        <el-button size="small" type="primary" plain :loading="ragSyncLoading" @click="runRagSync">同步 Chroma</el-button>
      </div>
      <div v-if="aiOverview" class="ai-overview-bar" style="margin: 0 0 10px 0; display:flex; gap:8px; flex-wrap:wrap;">
        <el-tag size="small" type="info">AI调用 {{ aiOverview.usage?.total ?? 0 }} (成功{{ aiOverview.usage?.success ?? 0 }}/失败{{ aiOverview.usage?.failed ?? 0 }})</el-tag>
        <el-tag size="small" type="success">反馈 {{ aiOverview.feedback?.total ?? 0 }} (好评{{ aiOverview.feedback?.up ?? 0 }}/差评{{ aiOverview.feedback?.down ?? 0 }})</el-tag>
        <el-tag size="small" type="warning">检索 {{ aiOverview.retrieval?.recentTotal ?? 0 }} (无结果{{ aiOverview.retrieval?.noResultCount ?? 0 }})</el-tag>
        <el-tag size="small">知识库 {{ aiOverview.retrieval?.avgLatencyMs ?? 0 }}ms</el-tag>
      </div>
      <el-form :inline="true" :model="retrievalForm" class="retrieval-form" @submit.prevent>
        <el-form-item label="问题">
          <el-input v-model="retrievalForm.question" placeholder="输入要测试的问题" style="width:360px" clearable />
        </el-form-item>
        <el-form-item label="分类ID">
          <el-input-number v-model="retrievalForm.categoryId" :min="1" :controls="false" placeholder="可选" style="width:120px" />
        </el-form-item>
        <el-form-item label="TopK" prop="topK">
          <el-input-number v-model="retrievalForm.topK" :min="1" :max="10" style="width:120px" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="retrievalLoading" @click="runRetrievalTest">测试检索</el-button>
        </el-form-item>
      </el-form>
      <div class="retrieval-hint">说明：分类ID 仅部分检索路径生效；开启 Chroma 混合检索时不按分类过滤。</div>

      <div v-if="retrievalResult" class="retrieval-meta">
        <el-tag size="small">模式: {{ retrievalResult.searchMode || '-' }}</el-tag>
        <el-tag size="small" type="info">模型: {{ retrievalResult.embeddingModel || '-' }}</el-tag>
        <el-tag size="small" type="warning">阈值: {{ fmtNum(retrievalResult.threshold) }}</el-tag>
        <el-tag size="small" type="success">最终 TopK: {{ retrievalResult.topK ?? '-' }}</el-tag>
        <el-tag v-if="retrievalResult.bm25Hits" size="small">BM25 候选: {{ retrievalResult.bm25Hits.length }} 条</el-tag>
        <el-tag v-if="retrievalResult.vectorHits" size="small">向量候选: {{ retrievalResult.vectorHits.length }} 条</el-tag>
        <el-tag v-if="retrievalResult.fusedHits" size="small">融合候选: {{ retrievalResult.fusedHits.length }} 条</el-tag>
      </div>

      <div v-if="retrievalResult" class="retrieval-result-title">最终融合结果（按 RRF 排序）</div>
      <el-table v-if="retrievalResult" :data="retrievalResult.hits || []" size="small" class="kb-table" style="margin-top:6px">
        <el-table-column prop="knowledgeId" label="知识ID" width="90" />
        <el-table-column prop="title" label="标题" min-width="140" show-overflow-tooltip />
        <el-table-column prop="question" label="问题" min-width="180" show-overflow-tooltip />
        <el-table-column label="相似度" width="100" align="center">
          <template #default="{ row }">{{ row.similarity == null ? 'N/A' : (row.similarity * 100).toFixed(2) + '%' }}</template>
        </el-table-column>
        <el-table-column label="排序分" width="100" align="center">
          <template #default="{ row }">{{ row.rankScore == null ? 'N/A' : Number(row.rankScore).toFixed(4) }}</template>
        </el-table-column>
        <el-table-column v-if="hasThresholdInfo" label="过阈值" width="90" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.passedThreshold != null" size="small" :type="row.passedThreshold ? 'success' : 'info'">{{ row.passedThreshold ? '是' : '否' }}</el-tag>
            <span v-else>N/A</span>
          </template>
        </el-table-column>
        <el-table-column label="采用" width="80" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="row.selected ? 'success' : ''">{{ row.selected ? '采用' : '未采用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="source" label="来源" width="120" />
        <template #empty><el-empty description="无命中结果" :image-size="60" /></template>
      </el-table>

      <el-collapse v-if="retrievalResult && candidateRows.length" class="retrieval-candidates">
        <el-collapse-item :title="`候选明细（向量 / BM25 / 融合，共 ${candidateRows.length} 条）`" name="candidates">
          <el-table :data="candidateRows" size="small" max-height="320">
            <el-table-column prop="stage" label="阶段" width="80" />
            <el-table-column prop="knowledgeId" label="知识ID" width="90" />
            <el-table-column prop="title" label="标题" min-width="140" show-overflow-tooltip />
            <el-table-column label="相似度" width="100" align="center">
              <template #default="{ row }">{{ row.similarity == null ? 'N/A' : (row.similarity * 100).toFixed(2) + '%' }}</template>
            </el-table-column>
            <el-table-column label="排序分" width="100" align="center">
              <template #default="{ row }">{{ row.rankScore == null ? 'N/A' : Number(row.rankScore).toFixed(4) }}</template>
            </el-table-column>
            <el-table-column label="采用" width="80" align="center">
              <template #default="{ row }">
                <el-tag size="small" :type="row.selected ? 'success' : ''">{{ row.selected ? '采用' : '未采用' }}</el-tag>
              </template>
            </el-table-column>
          </el-table>
        </el-collapse-item>
      </el-collapse>
    </el-card>

    <!-- 结构化编辑弹窗 -->
    <el-dialog v-model="editVisible" :title="editForm.id ? '编辑知识（结构化）' : '新增知识（结构化）'" width="860px" destroy-on-close top="4vh">
      <el-form :model="editForm" label-width="110px" class="kb-form" v-loading="detailLoading">
        <el-divider content-position="left">基本信息</el-divider>
        <el-row :gutter="12">
          <el-col :span="12"><el-form-item label="标题"><el-input v-model="editForm.title" maxlength="100" show-word-limit /></el-form-item></el-col>
          <el-col :span="12"><el-form-item label="关键词" required><el-input v-model="editForm.keyword" maxlength="100" show-word-limit /></el-form-item></el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="8"><el-form-item label="设备类型"><el-select v-model="editForm.equipmentType" clearable filterable allow-create default-first-option style="width:100%"><el-option v-for="v in EQUIPMENT_TYPES" :key="v" :label="v" :value="v" /></el-select></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="故障类型"><el-select v-model="editForm.faultType" clearable filterable allow-create default-first-option style="width:100%"><el-option v-for="v in FAULT_TYPES" :key="v" :label="v" :value="v" /></el-select></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="类别"><el-select v-model="editForm.categoryId" clearable style="width:100%"><el-option v-for="c in CATEGORIES" :key="c.id" :label="c.name" :value="c.id" /></el-select></el-form-item></el-col>
        </el-row>

        <el-divider content-position="left">故障描述</el-divider>
        <el-form-item label="问题" required><el-input v-model="editForm.question" maxlength="255" show-word-limit /></el-form-item>
        <el-form-item label="现象描述"><el-input v-model="editForm.symptom" type="textarea" :rows="2" /></el-form-item>
        <el-form-item label="同义表达"><el-select v-model="editForm.synonyms" multiple filterable allow-create default-first-option style="width:100%" placeholder="输入后回车添加" /></el-form-item>

        <el-divider content-position="left">可能原因</el-divider>
        <el-form-item label="可能原因">
          <div class="list-editor">
            <div v-for="(c, idx) in editForm.possibleCauses" :key="idx" class="list-row">
              <el-input v-model="editForm.possibleCauses[idx]" placeholder="原因描述" />
              <el-button type="danger" plain size="small" @click="editForm.possibleCauses.splice(idx,1)">删除</el-button>
            </div>
            <el-button size="small" @click="editForm.possibleCauses.push('')">添加原因</el-button>
          </div>
        </el-form-item>

        <el-divider content-position="left">安全与处理边界</el-divider>
        <el-row :gutter="12">
          <el-col :span="8"><el-form-item label="安全等级"><el-select v-model="editForm.safetyLevel" clearable style="width:100%"><el-option label="LOW" value="LOW" /><el-option label="MEDIUM" value="MEDIUM" /><el-option label="HIGH" value="HIGH" /></el-select></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="允许自检"><el-switch v-model="editForm.selfCheckAllowed" /></el-form-item></el-col>
        </el-row>
        <el-form-item label="必须报修条件"><el-input v-model="editForm.reportCondition" type="textarea" :rows="2" placeholder="HIGH 安全知识必须填写" /></el-form-item>
        <el-alert v-if="editForm.safetyLevel === 'HIGH'" title="HIGH 安全知识：不得包含学生自行维修步骤，且必须填写必须报修条件。" type="warning" :closable="false" show-icon style="margin-bottom:12px" />

        <el-divider content-position="left">处理建议</el-divider>
        <el-form-item label="答案" required><el-input v-model="editForm.answer" type="textarea" :rows="4" placeholder="处理步骤与建议" /></el-form-item>

        <el-divider content-position="left">结构化步骤</el-divider>
        <div class="steps-editor">
          <div v-for="(s, idx) in editForm.steps" :key="idx" class="step-card">
            <div class="step-head">
              <span>步骤 {{ idx + 1 }}</span>
              <el-button type="danger" plain size="small" @click="editForm.steps.splice(idx,1)">删除步骤</el-button>
            </div>
            <el-row :gutter="8">
              <el-col :span="12">
                <el-select v-model="s.riskLevel" placeholder="步骤风险等级" clearable style="width:100%">
                  <el-option v-for="level in RISK_LEVELS" :key="level" :label="level" :value="level" />
                </el-select>
              </el-col>
              <el-col :span="12">
                <el-form-item label="处理方式">
                  <el-switch
                    v-model="s.requiresProfessional"
                    active-text="专业人员处理"
                    inactive-text="学生可执行"
                  />
                </el-form-item>
              </el-col>
            </el-row>
            <el-input v-model="s.instruction" type="textarea" :rows="2" placeholder="操作或观察说明" />
            <el-input v-model="s.successCriteria" type="textarea" :rows="2" placeholder="成功判据（可选）" style="margin-top:8px" />
          </div>
          <el-button size="small" @click="addStep">添加步骤</el-button>
        </div>

        <el-divider content-position="left">审核与索引状态</el-divider>
        <el-row :gutter="12">
          <el-col :span="8"><el-form-item label="审核状态"><el-input :model-value="editForm.reviewStatus || '新建后PENDING'" disabled /></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="索引状态"><el-input :model-value="editForm.indexStatus || '-'" disabled /></el-form-item></el-col>
          <el-col :span="8"><el-form-item label="内容版本"><el-input :model-value="editForm.contentVersion ?? '-'" disabled /></el-form-item></el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <!-- 历史弹窗 -->
    <el-dialog v-model="historyVisible" :title="`修订历史：${historyRow?.title || historyRow?.question || ''}`" width="760px" destroy-on-close>
      <el-table :data="historyList" size="small" v-loading="historyLoading" stripe max-height="420">
        <el-table-column prop="id" label="历史ID" width="80" />
        <el-table-column prop="reviewStatus" label="状态" width="90" />
        <el-table-column prop="contentVersion" label="版本" width="70" />
        <el-table-column prop="question" label="问题" min-width="160" show-overflow-tooltip />
        <el-table-column prop="answer" label="答案" min-width="200" show-overflow-tooltip />
        <el-table-column prop="gmtCreate" label="时间" min-width="168" />
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" size="small" plain @click="doRollback(row)">回滚到此</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Search } from '@element-plus/icons-vue';
import {
  createKnowledge, deleteKnowledge, getDiagnosisStats, getKnowledgeAdminDetail,
  getKnowledgeCacheStatus, listKnowledge, listKnowledgeHistory, refreshKnowledgeCache,
  reviewKnowledge, rollbackKnowledge, testKnowledgeRetrieval, updateKnowledge
, getRagStatus, syncRagChroma, getRetrievalLogs, getAiOverview } from '../api/knowledge';
import { formatApiError } from '../api/http';
import { REPAIR_CATEGORIES, getRepairCategoryName } from '../constants/repairCategories';

const STATUS_TEXT = { PENDING: '待审核', APPROVED: '已通过', REJECTED: '已驳回', OFFLINE: '已下线' };
const CATEGORIES = REPAIR_CATEGORIES;
const EQUIPMENT_TYPES = ['空调', '热水器', '路由器', '灯具', '门锁', '马桶', '水龙头', '插座', '窗户', '风扇', '洗衣机', '其他'];
const FAULT_TYPES = ['无法启动', '漏水', '异响', '断网', '闪烁', '损坏', '堵塞', '发热', '松动', '其他'];
const INDEX_STATUSES = ['PENDING', 'READY', 'FAILED', 'STALE'];
const RISK_LEVELS = ['LOW', 'MEDIUM', 'HIGH'];

const router = useRouter();

function goDocuments() {
  router.push('/knowledge/documents');
}

const activeStatus = ref('');
const keyword = ref('');
const filterEquipmentType = ref('');
const filterFaultType = ref('');
const filterSource = ref('');
const filterIndexStatus = ref('');
const loading = ref(false);
const list = ref([]);
const currentPage = ref(1);
const pageSize = ref(20);

const stats = ref({ totalKnowledge: 0, pending: 0, indexFailed: 0, solvedRateText: '-' });
const cacheStatus = ref({});
const cacheLoading = ref(false);
const cacheRefreshing = ref(false);

const editVisible = ref(false);
const saving = ref(false);
const detailLoading = ref(false);
const editForm = ref(emptyForm());

const historyVisible = ref(false);
const historyLoading = ref(false);
const historyRow = ref(null);
const historyList = ref([]);

const retrievalForm = ref({ question: '', categoryId: undefined, topK: 5 });
const retrievalLoading = ref(false);

const ragStatus = ref(null);
const ragStatusError = ref('');
const ragStatusLoading = ref(false);
const ragSyncLoading = ref(false);
const retrievalResult = ref(null);
// 把向量 / BM25 / 融合三个阶段的候选拍平到一张表，默认折叠，避免刷屏
const candidateRows = computed(() => {
  const r = retrievalResult.value;
  if (!r) return [];
  const pick = (stage, list) => (Array.isArray(list) ? list.map(h => ({ ...h, stage })) : []);
  return [
    ...pick('向量', r.vectorHits),
    ...pick('BM25', r.bm25Hits),
    ...pick('融合', r.fusedHits)
  ];
});
// RRF 模式下 passedThreshold 通常为空，全空时就不显示“过阈值”这一列
const hasThresholdInfo = computed(() => {
  const hits = retrievalResult.value?.hits;
  return Array.isArray(hits) && hits.some(h => h?.passedThreshold != null);
});
const retrievalLogs = ref([]);
const retrievalLogsLoading = ref(false);
// 状态栏展示：未加载/加载失败时显示“未知”，避免被误读成 OFF。
const ragHybridLabel = computed(() => (!ragStatus.value ? '未知' : (ragStatus.value.hybridEnabled ? 'ON' : 'OFF')));
const ragChromaLabel = computed(() => (!ragStatus.value ? '未知' : (ragStatus.value.chroma?.enabled ? 'ON' : 'OFF')));
// Mode：优先展示真实检索结果；没测过则按当前配置推导（后端 index 无 mode 字段）。
const ragModeLabel = computed(() => {
  if (retrievalResult.value?.searchMode) return retrievalResult.value.searchMode;
  if (!ragStatus.value) return '-';
  if (ragStatus.value.hybridEnabled) return 'HYBRID';
  return ragStatus.value.chroma?.enabled ? 'VECTOR' : 'LIKE';
});

const aiOverview = ref(null);
const aiOverviewLoading = ref(false);
async function loadAiOverview() {
  aiOverviewLoading.value = true;
  try {
    const res = await getAiOverview();
    aiOverview.value = res?.data || null;
  } catch (e) {
    aiOverview.value = null;
  } finally {
    aiOverviewLoading.value = false;
  }
}

async function loadRetrievalLogs() {
  retrievalLogsLoading.value = true;
  try {
    const res = await getRetrievalLogs(30);
    retrievalLogs.value = res?.data || [];
  } catch (_) {
    retrievalLogs.value = [];
  } finally {
    retrievalLogsLoading.value = false;
  }
}

async function loadRagStatus() {
  ragStatusLoading.value = true;
  try {
    const res = await getRagStatus();
    ragStatus.value = res?.data || null;
    ragStatusError.value = '';
  } catch (e) {
    ragStatus.value = null;
    ragStatusError.value = formatApiError(e) || '请求失败';
  } finally {
    ragStatusLoading.value = false;
  }
}

async function runRagSync() {
  ragSyncLoading.value = true;
  try {
    const res = await syncRagChroma();
    ElMessage.success(res?.data?.message || '同步完成');
    await loadRagStatus();
  } catch (e) {
    ElMessage.warning(e?.response?.data?.msg || '同步失败（请确认 Chroma 已启用）');
  } finally {
    ragSyncLoading.value = false;
  }
}

function emptyForm() {
  return {
    id: null, title: '', keyword: '', question: '', answer: '', categoryId: null,
    equipmentType: '', faultType: '', symptom: '', synonyms: [], possibleCauses: [],
    safetyLevel: '', selfCheckAllowed: true, reportCondition: '',
    reviewStatus: '', indexStatus: '', contentVersion: null, steps: []
  };
}

function normalizeList(arr) {
  const rows = Array.isArray(arr) ? arr : [];
  list.value = [...rows].sort((a, b) => (Number(a.id) || 0) - (Number(b.id) || 0));
}

const filteredList = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return list.value.filter((it) => {
    if (kw && ![it.title, it.keyword, it.question, it.answer, it.equipmentType, it.faultType].some((f) => (f || '').toLowerCase().includes(kw))) return false;
    if (filterEquipmentType.value && it.equipmentType !== filterEquipmentType.value) return false;
    if (filterFaultType.value && it.faultType !== filterFaultType.value) return false;
    if (filterSource.value && it.source !== filterSource.value) return false;
    if (filterIndexStatus.value && it.indexStatus !== filterIndexStatus.value) return false;
    return true;
  });
});

const pagedList = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value;
  return filteredList.value.slice(start, start + pageSize.value);
});

watch([keyword, filterEquipmentType, filterFaultType, filterSource, filterIndexStatus, activeStatus], () => { currentPage.value = 1; });

function rowClassName({ row }) { return row.reviewStatus === 'PENDING' ? 'row-pending' : ''; }
function statusTagType(s) { return ({ PENDING: 'warning', APPROVED: 'success', REJECTED: 'danger', OFFLINE: 'info' })[s] || 'info'; }
function indexTagType(s) { return ({ READY: 'success', FAILED: 'danger', STALE: 'warning', PENDING: 'info' })[s] || 'info'; }
function fmtNum(v) { return v == null || Number.isNaN(Number(v)) ? '-' : Number(v).toFixed(4); }

function computeStats() {
  const all = list.value;
  stats.value.totalKnowledge = all.length;
  stats.value.pending = all.filter((x) => x.reviewStatus === 'PENDING').length;
  stats.value.indexFailed = all.filter((x) => x.indexStatus === 'FAILED').length;
}

function categoryName(id) {
  return getRepairCategoryName(id);
}

async function load() {
  loading.value = true;
  try {
    const resp = await listKnowledge({ status: activeStatus.value || undefined });
    const data = resp?.data || {};
    normalizeList(data.records || data.list || data || []);
    computeStats();
    const maxPage = Math.max(1, Math.ceil(filteredList.value.length / pageSize.value));
    if (currentPage.value > maxPage) currentPage.value = maxPage;
  } catch (e) {
    list.value = [];
    computeStats();
    ElMessage.error('知识列表加载失败：' + formatApiError(e));
  } finally {
    loading.value = false;
  }
}

async function loadDiagnosisStats() {
  try {
    const resp = await getDiagnosisStats();
    const d = resp?.data || resp || {};
    const rate = d.solvedRate;
    stats.value.solvedRateText = rate == null ? '-' : `${Number(rate).toFixed(1)}%`;
  } catch { stats.value.solvedRateText = '-'; }
}

async function loadCacheStatus() {
  cacheLoading.value = true;
  try {
    const resp = await getKnowledgeCacheStatus();
    cacheStatus.value = resp?.data || resp || {};
  } catch (e) {
    ElMessage.error('缓存状态获取失败：' + formatApiError(e));
  } finally { cacheLoading.value = false; }
}

async function doRefreshCache() {
  cacheRefreshing.value = true;
  try {
    await refreshKnowledgeCache();
    ElMessage.success('已触发缓存重建');
    await loadCacheStatus();
  } catch (e) { ElMessage.error('重建失败：' + formatApiError(e)); }
  finally { cacheRefreshing.value = false; }
}

async function loadAll() {
  await Promise.all([load(), loadDiagnosisStats(), loadCacheStatus(), loadRagStatus()]);
}

function openCreate() { editForm.value = emptyForm(); editVisible.value = true; }

async function openEdit(row) {
  editVisible.value = true;
  detailLoading.value = true;
  editForm.value = { ...emptyForm(), ...row, synonyms: [], possibleCauses: [], steps: [] };
  try {
    const resp = await getKnowledgeAdminDetail(row.id);
    const d = resp?.data || resp || {};
    editForm.value = {
      ...emptyForm(),
      ...d,
      synonyms: Array.isArray(d.synonyms) ? [...d.synonyms] : [],
      possibleCauses: Array.isArray(d.possibleCauses) ? [...d.possibleCauses] : [],
      steps: Array.isArray(d.steps) ? d.steps.map((s, i) => ({ ...s, stepOrder: s.stepOrder ?? i + 1 })) : []
    };
  } catch (e) {
    ElMessage.warning('详情加载失败，已回退列表字段：' + formatApiError(e));
  } finally { detailLoading.value = false; }
}

function addStep() {
  editForm.value.steps.push({
    stepOrder: editForm.value.steps.length + 1,
    instruction: '',
    successCriteria: '',
    riskLevel: 'LOW',
    requiresProfessional: false
  });
}

function validateForm(f) {
  if (!f.keyword || !f.question || !f.answer) {
    return '请填写关键词、问题、答案（必填）';
  }
  const steps = (f.steps || []).filter((s) => (s.instruction || '').trim());
  if (steps.some((s) => typeof s.requiresProfessional !== 'boolean')) {
    return '请明确每个步骤是否必须由专业人员处理';
  }
  if (f.safetyLevel === 'HIGH') {
    if (!f.reportCondition || !String(f.reportCondition).trim()) {
      return 'HIGH 安全知识必须填写必须报修条件';
    }
    const hasStudentStep = steps.some((s) => s.requiresProfessional !== true);
    if (hasStudentStep) {
      return 'HIGH 安全知识不能包含学生自行操作步骤';
    }
  }
  return '';
}

async function save() {
  const f = editForm.value;
  const err = validateForm(f);
  if (err) { ElMessage.warning(err); return; }
  saving.value = true;
  try {
    const payload = {
      title: f.title, keyword: f.keyword, question: f.question, answer: f.answer,
      categoryId: f.categoryId, source: 'MANUAL',
      equipmentType: f.equipmentType, faultType: f.faultType, symptom: f.symptom,
      synonyms: (f.synonyms || []).filter(Boolean),
      possibleCauses: (f.possibleCauses || []).map((x) => String(x).trim()).filter(Boolean),
      safetyLevel: f.safetyLevel || null,
      selfCheckAllowed: f.selfCheckAllowed !== false,
      reportCondition: f.reportCondition,
      steps: (f.steps || [])
        .filter((s) => (s.instruction || '').trim())
        .map((s, i) => ({
          stepOrder: i + 1,
          instruction: s.instruction.trim(),
          successCriteria: (s.successCriteria || '').trim() || null,
          riskLevel: s.riskLevel || null,
          requiresProfessional: s.requiresProfessional
        }))
    };
    if (f.id) { await updateKnowledge(f.id, payload); ElMessage.success('已保存'); }
    else { await createKnowledge(payload); ElMessage.success('已新增，状态：待审核'); }
    editVisible.value = false;
    await load();
  } catch (e) { ElMessage.error('保存失败：' + formatApiError(e)); }
  finally { saving.value = false; }
}

async function doReview(row, status) {
  const text = STATUS_TEXT[status] || status;
  try { await ElMessageBox.confirm(`确定将「${row.title || row.question || ('#' + row.id)}」置为${text}吗？`, '操作确认', { type: 'warning' }); }
  catch { return; }
  try { await reviewKnowledge(row.id, status); ElMessage.success(`已${text}`); await load(); }
  catch (e) { ElMessage.error('操作失败：' + formatApiError(e)); }
}

async function doDelete(row) {
  try { await ElMessageBox.confirm(`确定删除「${row.title || row.question || ('#' + row.id)}」吗？删除后不可恢复。`, '删除确认', { type: 'warning' }); }
  catch { return; }
  try { await deleteKnowledge(row.id); ElMessage.success('已删除'); await load(); }
  catch (e) { ElMessage.error('删除失败：' + formatApiError(e)); }
}

async function openHistory(row) {
  historyRow.value = row; historyVisible.value = true; historyLoading.value = true;
  try {
    const resp = await listKnowledgeHistory(row.id);
    const data = resp?.data || {};
    const arr = data.records || data.list || data || [];
    historyList.value = Array.isArray(arr) ? arr : [];
  } catch (e) { historyList.value = []; ElMessage.error('历史加载失败：' + formatApiError(e)); }
  finally { historyLoading.value = false; }
}

async function doRollback(history) {
  try { await ElMessageBox.confirm(`确定回滚到历史 #${history.id} 吗？`, '回滚确认', { type: 'warning' }); }
  catch { return; }
  try { await rollbackKnowledge(history.id); ElMessage.success('已回滚'); historyVisible.value = false; await load(); }
  catch (e) { ElMessage.error('回滚失败：' + formatApiError(e)); }
}

async function runRetrievalTest() {
  const q = (retrievalForm.value.question || '').trim();
  if (!q) { ElMessage.warning('请输入测试问题'); return; }
  retrievalLoading.value = true;
  try {
    const resp = await testKnowledgeRetrieval({
      question: q,
      categoryId: retrievalForm.value.categoryId || undefined,
      topK: retrievalForm.value.topK || 5
    });
    retrievalResult.value = resp?.data || resp || null;
  } catch (e) { ElMessage.error('检索测试失败：' + formatApiError(e)); }
  finally { retrievalLoading.value = false; }
}

onMounted(loadAll);
</script>

<style scoped>
.kb-page { max-width: 1400px; }
.page-header { display: flex; align-items: flex-end; justify-content: space-between; gap: 16px; margin-bottom: 16px; }
.page-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2d3d; }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: #8c96a3; }
.header-actions { display: flex; gap: 8px; flex-wrap: wrap; }
.hdr-btn { min-width: 88px; }
.stats-row { margin-bottom: 12px; }
.stat-card { text-align: center; border: 1px solid #e9edf3; }
.stat-card :deep(.el-card__body) { padding: 12px 8px; }
.stat-num { font-size: 20px; font-weight: 700; color: #303133; line-height: 1.2; }
.stat-label { font-size: 12px; color: #909399; margin-top: 4px; }
.stat-card.warn .stat-num { color: #e6a23c; }
.stat-card.danger .stat-num { color: #f56c6c; }
.stat-card.ok .stat-num { color: #67c23a; }
.content-card { border: 1px solid #e9edf3; border-radius: 8px; margin-bottom: 12px; }
.content-card :deep(.el-card__body) { padding: 16px 20px; }
.toolbar { display: flex; justify-content: space-between; gap: 16px; margin-bottom: 10px; }
.status-tabs { flex: 1; min-width: 0; }
.status-tabs :deep(.el-tabs__header) { margin: 0; }
.filters { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; }
.filter-item { width: 260px; }
.filter-item.sm { width: 150px; }
.kb-table { width: 100%; margin-bottom: 8px; }
.kb-table :deep(th.el-table__cell) { color: #5f6b7a; font-weight: 600; background: #fafbfc; }
.kb-table :deep(.el-table__row.row-pending > td.el-table__cell) { background-color: #fffaf2; }
.pager-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-top: 14px; padding-top: 14px; border-top: 1px solid #f0f2f5; }
.pager-total { font-size: 13px; color: #909399; }
.op-wrap { display: flex; justify-content: center; flex-wrap: wrap; gap: 4px; }
.op-btn { margin: 0; padding: 4px 8px; }
.panel-head { display: flex; align-items: baseline; gap: 10px; font-weight: 600; }
.panel-sub { font-size: 12px; color: #909399; font-weight: normal; }
.retrieval-form { margin-bottom: 4px; }
.retrieval-hint { font-size: 12px; color: #909399; margin: 0 0 8px; }
.retrieval-meta { display: flex; gap: 8px; flex-wrap: wrap; margin-bottom: 8px; }
.retrieval-result-title { font-size: 13px; font-weight: 600; color: #606266; margin-top: 6px; }
.retrieval-candidates { margin-top: 10px; }
.kb-form :deep(.el-divider__text) { font-size: 13px; color: #606266; }
.list-editor, .steps-editor { width: 100%; }
.list-row { display: flex; gap: 8px; margin-bottom: 8px; }
.step-card { border: 1px solid #ebeef5; border-radius: 6px; padding: 10px; margin-bottom: 10px; background: #fafafa; }
.step-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; font-size: 13px; font-weight: 600; }
@media (max-width: 900px) {
  .page-header { flex-direction: column; align-items: stretch; }
  .filter-item, .filter-item.sm { width: 100%; }
}
</style>
