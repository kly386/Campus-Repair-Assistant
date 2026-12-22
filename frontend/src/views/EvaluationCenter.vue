<!-- 1. 查看哪些已完成工单还没评价；
2. 提交星级和文字评价；
3. 查看符合条件的评价是否生成了知识候选，以及管理员审核结果。 -->
<template>
  <div class="evaluation-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">服务评价</h2>
        <p class="page-subtitle">完成维修后评分，评分与维修结论达标会回流为知识候选，经管理员审核后入库</p>
      </div>
      <el-button :loading="loading" @click="loadAll">刷新</el-button>
    </div>

    <el-card shadow="never" class="content-card">
      <el-tabs v-model="activeTab">
        <el-tab-pane name="pending">
          <template #label>
            <span>待评价<span v-if="pending.length" class="tab-badge">{{ pending.length }}</span></span>
          </template>
          <el-table :data="pending" v-loading="loading" size="small" class="data-table">
            <el-table-column prop="orderNo" label="工单号" min-width="160" show-overflow-tooltip />
            <el-table-column prop="title" label="故障标题" min-width="150" show-overflow-tooltip />
            <el-table-column label="维修结论" min-width="200" show-overflow-tooltip>
              <template #default="{ row }">{{ row.result || '—' }}</template>
            </el-table-column>
            <el-table-column label="完成时间" width="160">
              <template #default="{ row }">{{ fmtTime(row.finishTime || row.gmtModified) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="120" align="center">
              <template #default="{ row }">
                <el-button type="primary" link @click="openEvaluate(row)">去评价</el-button>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty description="暂无待评价工单" :image-size="72" />
            </template>
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="我的评价" name="mine">
          <el-table :data="mine" v-loading="loading" size="small" class="data-table">
            <el-table-column label="工单号" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">{{ orderNoOf(row.orderId) }}</template>
            </el-table-column>
            <el-table-column label="评分" width="170">
              <template #default="{ row }">
                <el-rate :model-value="row.score" disabled size="small" />
              </template>
            </el-table-column>
            <el-table-column prop="comment" label="评价内容" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">{{ row.comment || '未填写文字评价' }}</template>
            </el-table-column>
            <el-table-column label="评价时间" width="160">
              <template #default="{ row }">{{ fmtTime(row.gmtCreate) }}</template>
            </el-table-column>
            <template #empty>
              <el-empty description="还没有评价记录" :image-size="72" />
            </template>
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="我的知识贡献" name="candidates">
          <el-alert class="tip" type="info" :closable="false" show-icon
                    title="评分 ≥ 4 且维修结论非空时，系统会生成知识候选；审核通过后才会进入知识库。" />
          <el-table :data="candidates" v-loading="loading" size="small" class="data-table">
            <el-table-column prop="title" label="标题" min-width="150" show-overflow-tooltip />
            <el-table-column prop="question" label="问题描述" min-width="180" show-overflow-tooltip />
            <el-table-column prop="answer" label="维修结论" min-width="220" show-overflow-tooltip />
            <el-table-column label="来源工单" width="150" show-overflow-tooltip>
              <template #default="{ row }">{{ orderNoOf(row.sourceOrderId) }}</template>
            </el-table-column>
            <el-table-column label="审核状态" width="110" align="center">
              <template #default="{ row }">
                <el-tag :type="reviewTag(row.reviewStatus)" size="small">{{ reviewText(row.reviewStatus) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="生成时间" width="160">
              <template #default="{ row }">{{ fmtTime(row.gmtCreate) }}</template>
            </el-table-column>
            <template #empty>
              <el-empty description="暂无知识候选，去给已完成的工单打高分吧" :image-size="72" />
            </template>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <el-dialog v-model="dialogVisible" title="服务评价" width="460px">
      <template v-if="currentOrder">
        <el-descriptions :column="1" border size="small" class="order-brief">
          <el-descriptions-item label="工单号">{{ currentOrder.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="故障标题">{{ currentOrder.title || '—' }}</el-descriptions-item>
          <el-descriptions-item label="维修结论">{{ currentOrder.result || '—' }}</el-descriptions-item>
        </el-descriptions>
        <el-form label-width="72px" class="eval-form">
          <el-form-item label="评分" required>
            <el-rate v-model="form.score" :max="5" show-text :texts="rateTexts" />
          </el-form-item>
          <el-form-item label="评价">
            <el-input v-model="form.comment" type="textarea" :rows="4" maxlength="500"
                      show-word-limit placeholder="可选：说说本次维修体验" />
          </el-form-item>
        </el-form>
        <el-alert v-if="form.score >= 4 && currentOrder.result" type="success" :closable="false" show-icon
                  title="本次评价将生成知识候选，交由管理员审核后入库" />
      </template>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="confirmEvaluate">提交评价</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import {
  fetchMyEvaluations,
  fetchMyKnowledgeCandidates,
  fetchPendingEvaluations,
  submitEvaluation
} from '../api/evaluations';
import { fetchMyOrders } from '../api/orders';
import { formatApiError } from '../api/http';
import { track } from '../utils/track';

const REVIEW_TEXT = {
  PENDING: '待审核', APPROVED: '已通过', REJECTED: '已驳回', OFFLINE: '已下线'
};
const REVIEW_TAG = {
  PENDING: 'warning', APPROVED: 'success', REJECTED: 'danger', OFFLINE: 'info'
};

const activeTab = ref('pending');
const loading = ref(false);
const pending = ref([]);
const mine = ref([]);
const candidates = ref([]);
const orderMap = ref(new Map());

const dialogVisible = ref(false);
const submitting = ref(false);
const currentOrder = ref(null);
const form = reactive({ score: 5, comment: '' });
const rateTexts = ['很不满意', '不满意', '一般', '满意', '非常满意'];

function fmtTime(t) { return t ? String(t).replace('T', ' ').slice(0, 16) : '—'; }
//查询函数
function orderNoOf(orderId) {
  const order = orderMap.value.get(Number(orderId));
  return order ? order.orderNo : (orderId ? `#${orderId}` : '—');
}
function reviewText(v) { return REVIEW_TEXT[v] || v || '—'; }
function reviewTag(v) { return REVIEW_TAG[v] || ''; }

async function loadOrders() {
  try {
    const list = await fetchMyOrders();
    const map = new Map();
    for (const order of Array.isArray(list) ? list : []) {
      if (order && order.id !== null && order.id !== undefined) { map.set(Number(order.id), order); }
    }
    orderMap.value = map;
  } catch {
    orderMap.value = new Map();
  }
}

async function loadAll() {
  loading.value = true;
  try {
    await loadOrders();
    const [pendingList, mineList, candidateList] = await Promise.all([
      fetchPendingEvaluations().catch(() => []),
      fetchMyEvaluations().catch(() => []),
      fetchMyKnowledgeCandidates().catch(() => [])
    ]);
    pending.value = pendingList;
    mine.value = mineList;
    candidates.value = candidateList;
  } catch (error) {
    ElMessage.error('评价数据加载失败：' + formatApiError(error));
  } finally {
    loading.value = false;
  }
}

function openEvaluate(row) {
  currentOrder.value = row;
  form.score = 5;
  form.comment = '';
  dialogVisible.value = true;
  track('click', { targetType: 'order', targetId: row.id, page: '/evaluations' });
}

async function confirmEvaluate() {
  if (!currentOrder.value) { return; }
  if (!form.score) {
    ElMessage.warning('请选择评分');
    return;
  }
  submitting.value = true;
  try {
    //提交评价
    await submitEvaluation({
      orderId: currentOrder.value.id,
      score: form.score,
      comment: form.comment?.trim() || null
    });
    ElMessage.success('评价提交成功');
    dialogVisible.value = false;
    await loadAll();
    if (form.score >= 4 && currentOrder.value.result) {
      activeTab.value = 'candidates';//评价>=4且维修结论为非空，切换到知识候选标签页
    }
  } catch (error) {
    ElMessage.error(formatApiError(error));
  } finally {
    submitting.value = false;
  }
}

onMounted(loadAll);//加载页面时，初始化评价数据
</script>

<style scoped>
.evaluation-page { max-width: 1300px; }
.page-header { display: flex; justify-content: space-between; align-items: flex-end; gap: 16px; margin-bottom: 16px; }
.page-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2d3d; }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: #8a97a6; }
.content-card { border: 1px solid #e9edf3; border-radius: 8px; }
.content-card :deep(.el-card__body) { padding: 16px 20px 20px; }
.data-table { width: 100%; --el-table-header-bg-color: #fafbfc; }
.data-table :deep(th.el-table__cell) { color: #5f6b7a; font-weight: 600; background: #fafbfc; }
.tip { margin-bottom: 12px; }
.tab-badge {
  display: inline-block;
  margin-left: 6px;
  padding: 0 7px;
  border-radius: 9px;
  background: #f56c6c;
  color: #fff;
  font-size: 11px;
  line-height: 16px;
}
.order-brief { margin-bottom: 16px; }
.eval-form { margin-bottom: 8px; }
@media (max-width: 900px) {
  .page-header { flex-direction: column; align-items: stretch; }
}
</style>
