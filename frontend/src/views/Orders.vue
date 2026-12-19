<template>
  <div class="orders-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">工单管理</h2>
        <p class="page-subtitle">查看报修进度、状态流转、联系方式与处理结果</p>
      </div>
      <div class="header-actions">
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button v-if="canCreate" type="primary" @click="$router.push('/repair')">新建报修</el-button>
      </div>
    </div>

    <el-card shadow="never" class="content-card">
      <div class="toolbar">
        <el-tabs v-model="activeStatus" class="status-tabs" @tab-change="load">
          <el-tab-pane label="全部" name="ALL" />
          <el-tab-pane label="待派单" name="SUBMITTED" />
          <el-tab-pane label="已派单" name="ASSIGNED" />
          <el-tab-pane label="上门中" name="ON_THE_WAY" />
          <el-tab-pane label="处理中" name="PROCESSING" />
          <el-tab-pane label="待验收" name="PENDING_ACCEPT" />
          <el-tab-pane label="已完成" name="COMPLETED" />
          <el-tab-pane label="已改约" name="RESCHEDULED" />
          <el-tab-pane label="已取消" name="CANCELLED" />
        </el-tabs>
        <el-input v-model="keyword" class="search-input" placeholder="搜索工单号/标题/楼栋/房间/电话" clearable>
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
      </div>

      <el-table :data="filteredOrders" v-loading="loading" size="small" class="orders-table"
                @row-click="onRowClick">
        <el-table-column prop="orderNo" label="工单号" min-width="160" show-overflow-tooltip />
        <el-table-column prop="title" label="故障标题" min-width="140" show-overflow-tooltip />
        <el-table-column label="故障类型" width="110">
          <template #default="{ row }">{{ categoryName(row.categoryId) }}</template>
        </el-table-column>
        <el-table-column label="位置" min-width="120">
          <template #default="{ row }">{{ locationText(row) }}</template>
        </el-table-column>
        <el-table-column label="紧急度" width="88" align="center">
          <template #default="{ row }">
            <el-tag :type="emergencyTag(row.emergencyLevel)" size="small">{{ emergencyText(row.emergencyLevel) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag :type="statusTag(row.status)" size="small">{{ statusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="contactPhone" label="联系电话" width="120" show-overflow-tooltip />
        <el-table-column label="预约时间" width="160">
          <template #default="{ row }">{{ fmtTime(row.appointmentTime) }}</template>
        </el-table-column>
        <el-table-column label="提交时间" width="160">
          <template #default="{ row }">{{ fmtTime(row.gmtCreate) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="360" fixed="right" align="center">
          <template #default="{ row }">
            <el-button type="primary" link @click="openDetail(row)">详情</el-button>
            <el-button type="primary" link @click="openProgress(row)">进度</el-button>
            <template v-if="row.status === 'PENDING_ACCEPT' && canReview">
              <el-button v-permission="'order:progress'" type="success" link :loading="actingId === row.id"
                         @click="acceptOrder(row)">确认完成</el-button>
              <el-button v-permission="'order:progress'" type="warning" link :loading="actingId === row.id"
                         @click="reworkOrder(row)">返修</el-button>
            </template>
            <el-button v-if="row.status === 'COMPLETED' && canEvaluate" v-permission="'order:evaluate'"
                       type="success" link @click="openEvaluation(row)">评价</el-button>
            <el-button v-if="canReschedule(row.status)" v-permission="'dispatch:reschedule'" type="warning" link
                       :loading="actingId === row.id" @click="openReschedule(row)">改约</el-button>
            <el-button v-if="canCancel(row.status)" v-permission="'order:progress'" type="danger" link
                       :loading="actingId === row.id" @click="cancelOrder(row)">取消</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无工单" :image-size="72" />
        </template>
      </el-table>
    </el-card>

    <el-drawer v-model="detailVisible" title="工单详情" size="520px">
      <el-descriptions v-if="current" :column="1" border size="small">
        <el-descriptions-item label="工单号">{{ current.orderNo || '-' }}</el-descriptions-item>
        <el-descriptions-item label="标题">{{ current.title || '-' }}</el-descriptions-item>
        <el-descriptions-item label="故障类型">{{ categoryName(current.categoryId) }}</el-descriptions-item>
        <el-descriptions-item label="故障描述">{{ current.description || '-' }}</el-descriptions-item>
        <el-descriptions-item label="位置">{{ locationText(current) }}</el-descriptions-item>
        <el-descriptions-item label="联系电话">{{ current.contactPhone || '-' }}</el-descriptions-item>
        <el-descriptions-item label="备用电话">{{ current.backupPhone || '-' }}</el-descriptions-item>
        <el-descriptions-item label="紧急度">{{ emergencyText(current.emergencyLevel) }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ statusText(current.status) }}</el-descriptions-item>
        <el-descriptions-item label="预约时间">{{ fmtTime(current.appointmentTime) }}</el-descriptions-item>
        <el-descriptions-item label="提交时间">{{ fmtTime(current.gmtCreate) }}</el-descriptions-item>
        <el-descriptions-item label="完成时间">{{ fmtTime(current.finishTime) }}</el-descriptions-item>
        <el-descriptions-item label="师傅ID">{{ current.workerId || '-' }}</el-descriptions-item>
        <el-descriptions-item label="维修结果">{{ current.result || '-' }}</el-descriptions-item>
      </el-descriptions>
    </el-drawer>

    <el-drawer v-model="drawerVisible" title="工单进度时间线" size="480px">
      <template v-if="currentOrder">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="工单号">{{ currentOrder.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="标题">{{ currentOrder.title }}</el-descriptions-item>
          <el-descriptions-item label="当前状态">
            <el-tag :type="statusTag(currentOrder.status)">{{ statusText(currentOrder.status) }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="维修结论">{{ currentOrder.result || '-' }}</el-descriptions-item>
        </el-descriptions>

        <div v-if="currentEvaluation" class="evaluation-summary">
          <span class="evaluation-label">我的评价</span>
          <el-rate :model-value="currentEvaluation.score" disabled size="small" />
          <span class="evaluation-comment">{{ currentEvaluation.comment || '未填写文字评价' }}</span>
        </div>

        <div v-if="allowedNextStatuses.length" class="next-actions">
          <span>当前可流转：</span>
          <el-button v-for="status in allowedNextStatuses" :key="status" size="small" type="primary" plain
                     v-permission="'order:progress'" :loading="actingId === currentOrder.id"
                     @click="applyNextStatus(status)">{{ statusText(status) }}</el-button>
        </div>

        <el-timeline v-if="timeline.length" class="timeline">
          <el-timeline-item v-for="(item, index) in timeline" :key="item.id || index"
                            :timestamp="fmtTime(item.gmtCreate)" placement="top">
            <div class="timeline-title">
              {{ timelineTitle(item) }}
            </div>
            <div v-if="item.remark" class="timeline-remark">{{ item.remark }}</div>
          </el-timeline-item>
        </el-timeline>
        <el-empty v-else description="暂无状态流转记录" />
      </template>
    </el-drawer>

    <el-dialog v-model="rescheduleVisible" title="工单改约" width="460px">
      <el-form label-width="96px">
        <el-form-item label="工单号">
          <span>{{ rescheduleOrder?.orderNo }}</span>
        </el-form-item>
        <el-form-item label="当前预约">
          <span>{{ fmtTime(rescheduleOrder?.appointmentTime) }}</span>
        </el-form-item>
        <el-form-item label="新预约时间" required>
          <el-date-picker v-model="rescheduleTime" type="datetime" value-format="YYYY-MM-DDTHH:mm:ss"
                          placeholder="选择新的预约时间" style="width: 100%" />
        </el-form-item>
      </el-form>
      <el-alert type="info" :closable="false" show-icon
                title="改约会自动检测师傅时段冲突；有师傅时保留原师傅，无师傅时重新自动派单。" />
      <template #footer>
        <el-button @click="rescheduleVisible = false">取消</el-button>
        <el-button type="primary" :loading="rescheduling" @click="doReschedule">确认改约</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="evaluationVisible" title="服务评价" width="460px">
      <template v-if="evaluationOrder">
        <div v-if="existingEvaluation" class="evaluation-readonly">
          <el-descriptions :column="1" border>
            <el-descriptions-item label="工单号">{{ evaluationOrder.orderNo }}</el-descriptions-item>
            <el-descriptions-item label="评分">
              <el-rate :model-value="existingEvaluation.score" disabled />
            </el-descriptions-item>
            <el-descriptions-item label="评价">
              {{ existingEvaluation.comment || '未填写文字评价' }}
            </el-descriptions-item>
          </el-descriptions>
          <el-alert type="success" :closable="false" show-icon
                    title="该工单已评价，不可重复提交" />
        </div>
        <el-form v-else label-width="72px">
          <el-form-item label="评分" required>
            <el-rate v-model="evaluationForm.score" :max="5" show-text :texts="rateTexts" />
          </el-form-item>
          <el-form-item label="评价">
            <el-input v-model="evaluationForm.comment" type="textarea" :rows="4" maxlength="500"
                      show-word-limit placeholder="可选：说说本次维修体验" />
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="evaluationVisible = false">关闭</el-button>
        <el-button v-if="!existingEvaluation" type="primary" :loading="evaluationSubmitting"
                   @click="confirmEvaluation">提交评价</el-button>
      </template>
    </el-dialog>
  </div>
</template>
<script setup>
import { computed, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Search } from '@element-plus/icons-vue';
import { listOrdersByStatus, listOrdersByStudent, fetchOrderProgress, transitionOrder } from '../api/orders';
import { reschedule } from '../api/dispatch';
import { fetchOrderEvaluation, submitEvaluation } from '../api/evaluations';
import { authState, hasPermission } from '../auth/session';
import { formatApiError } from '../api/http';
import { track } from '../utils/track';
import { getRepairCategoryName } from '../constants/repairCategories';

const STATUS_TEXT = {
  SUBMITTED: '待派单', ASSIGNED: '已派单', ON_THE_WAY: '上门中', PROCESSING: '处理中',
  PENDING_ACCEPT: '待验收', COMPLETED: '已完成', CANCELLED: '已取消', RESCHEDULED: '已改约'
};
const STATUS_TAG = {
  SUBMITTED: 'warning', ASSIGNED: 'primary', ON_THE_WAY: 'primary', PROCESSING: 'primary',
  PENDING_ACCEPT: 'warning', COMPLETED: 'success', CANCELLED: 'info', RESCHEDULED: 'info'
};
const EMERGENCY_TEXT = { LOW: '一般', MEDIUM: '较急', HIGH: '紧急' };
const EMERGENCY_TAG = { LOW: 'info', MEDIUM: 'warning', HIGH: 'danger' };
const loading = ref(false);
const orders = ref([]);
const keyword = ref('');
const activeStatus = ref('ALL');
const detailVisible = ref(false);
const current = ref(null);

const actingId = ref(null);
const drawerVisible = ref(false);
const currentOrder = ref(null);
const currentEvaluation = ref(null);
const timeline = ref([]);
const allowedNextStatuses = ref([]);

const rescheduleVisible = ref(false);
const rescheduling = ref(false);
const rescheduleOrder = ref(null);
const rescheduleTime = ref('');

const evaluationVisible = ref(false);
const evaluationSubmitting = ref(false);
const evaluationOrder = ref(null);
const existingEvaluation = ref(null);
const evaluationForm = ref({ score: 5, comment: '' });
const rateTexts = ['很不满意', '不满意', '一般', '满意', '非常满意'];

const role = computed(() => String(authState.user?.role || '').toUpperCase());
const canCreate = computed(() => hasPermission('order:create'));
const isStudent = computed(() => role.value === 'STUDENT');

const currentRoles = computed(() => {
  const roles = authState.user?.roles || [];
  return roles.length ? roles : [authState.user?.role].filter(Boolean);
});
const canReview = computed(() => currentRoles.value.some((item) => item === 'STUDENT' || item === 'ADMIN'));
const canEvaluate = computed(() => currentRoles.value.includes('STUDENT'));

const filteredOrders = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  let list = orders.value;
  if (activeStatus.value !== 'ALL') list = list.filter((o) => o.status === activeStatus.value);
  if (!kw) return list;
  return list.filter((o) => [o.orderNo, o.title, o.building, o.room, o.contactPhone, o.backupPhone, o.description]
    .some((v) => String(v || '').toLowerCase().includes(kw)));
});

/** 行点击也计入工单热度；按钮自身已有埋点，避免重复 */
function onRowClick(row, _column, event) {
  if (event?.target?.closest?.('button, a, .el-button')) return;
  track('click', { targetType: 'order', targetId: row.id, page: '/orders' });
}

function categoryName(id) {
  return getRepairCategoryName(id);
}
function emergencyText(v) { return EMERGENCY_TEXT[String(v || '').toUpperCase()] || v || '-'; }
function emergencyTag(v) { return EMERGENCY_TAG[String(v || '').toUpperCase()] || 'info'; }
function statusText(v) { return STATUS_TEXT[v] || v || '-'; }
function statusTag(v) { return STATUS_TAG[v] || ''; }
function locationText(row) { return [row.building, row.room].filter(Boolean).join(' ') || '-'; }
function fmtTime(t) { return t ? String(t).replace('T', ' ').slice(0, 16) : '-'; }
function timelineTitle(item) {
  return item.fromStatus
    ? `${statusText(item.fromStatus)} → ${statusText(item.toStatus)}`
    : `创建工单：${statusText(item.toStatus)}`;
}
function canCancel(status) { return ['SUBMITTED', 'ASSIGNED', 'ON_THE_WAY', 'PROCESSING'].includes(status); }
function canReschedule(status) { return ['SUBMITTED', 'ASSIGNED', 'RESCHEDULED'].includes(status); }
function openDetail(row) {
  current.value = row;
  detailVisible.value = true;
  // 埋点：查看工单详情，用于画像里的「报修高频」与点击热度
  track('click', { targetType: 'order', targetId: row.id, page: '/orders' });
}

async function load() {
  loading.value = true;
  try {
    let data = [];
    if (isStudent.value && authState.user?.userId) {
      const resp = await listOrdersByStudent(authState.user.userId);
      data = Array.isArray(resp) ? resp : [];
    } else {
      const statuses = activeStatus.value === 'ALL'
        ? ['SUBMITTED', 'ASSIGNED', 'PENDING_ACCEPT', 'ON_THE_WAY', 'PROCESSING', 'RESCHEDULED', 'COMPLETED', 'CANCELLED']
        : [activeStatus.value];
      const results = await Promise.all(statuses.map((s) => listOrdersByStatus(s).catch(() => [])));
      data = results.flatMap((r) => Array.isArray(r) ? r : []);
    }
    const map = new Map();
    for (const o of data) { if (o && o.id != null) map.set(o.id, o); }
    orders.value = Array.from(map.values()).sort((a, b) => {
      const ta = new Date(a.gmtCreate || 0).getTime();
      const tb = new Date(b.gmtCreate || 0).getTime();
      return tb - ta || (Number(b.id) || 0) - (Number(a.id) || 0);
    });
  } catch (e) {
    orders.value = [];
    ElMessage.error('工单加载失败：' + formatApiError(e));
  } finally {
    loading.value = false;
  }
}

async function openProgress(row) {
  try {
    const progress = await fetchOrderProgress(row.id);
    currentOrder.value = progress.order;
    timeline.value = progress.timeline || [];
    allowedNextStatuses.value = progress.allowedNextStatuses || [];
    drawerVisible.value = true;
    currentEvaluation.value = null;
    try {
      currentEvaluation.value = (await fetchOrderEvaluation(row.id)) || null;
    } catch {
      currentEvaluation.value = null;
    }
  } catch (error) {
    ElMessage.error(formatApiError(error));
  }
}

async function openEvaluation(row) {
  evaluationOrder.value = row;
  evaluationForm.value = { score: 5, comment: '' };
  existingEvaluation.value = null;
  evaluationVisible.value = true;
  try {
    existingEvaluation.value = (await fetchOrderEvaluation(row.id)) || null;
  } catch (error) {
    ElMessage.error(formatApiError(error));
  }
}

async function confirmEvaluation() {
  if (!evaluationOrder.value) return;
  if (!evaluationForm.value.score) {
    ElMessage.warning('请选择评分');
    return;
  }
  evaluationSubmitting.value = true;
  try {
    const payload = {
      orderId: evaluationOrder.value.id,
      score: evaluationForm.value.score,
      comment: evaluationForm.value.comment?.trim() || null
    };
    await submitEvaluation(payload);
    ElMessage.success('评价提交成功');
    evaluationVisible.value = false;
    await load();
  } catch (error) {
    ElMessage.error(formatApiError(error));
  } finally {
    evaluationSubmitting.value = false;
  }
}

function idempotencyKey() {
  return globalThis.crypto?.randomUUID?.().replaceAll('-', '')
    || `progress-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

async function runTransition(row, targetStatus, remark = null, result = null) {
  actingId.value = row.id;
  try {
    await transitionOrder(row.id, {
      targetStatus,
      idempotencyKey: idempotencyKey(),
      expectedVersion: row.version ?? 0,
      remark,
      result
    });
    ElMessage.success(`工单已更新为「${statusText(targetStatus)}」`);
    if (drawerVisible.value) {
      await openProgress(row);
    }
    await load();
  } catch (error) {
    ElMessage.error(formatApiError(error));
  } finally {
    actingId.value = null;
  }
}

async function acceptOrder(row) {
  try {
    await ElMessageBox.confirm('确认维修已完成并验收通过？', '确认验收', { type: 'success' });
    await runTransition(row, 'COMPLETED', '学生确认验收通过');
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(formatApiError(error));
  }
}

async function reworkOrder(row) {
  try {
    const { value } = await ElMessageBox.prompt('请填写返修原因', '返修', {
      inputPlaceholder: '例如：问题仍然存在，请再次处理',
      inputValidator: (input) => Boolean(input?.trim()) || '返修原因不能为空'
    });
    await runTransition(row, 'PROCESSING', value.trim());
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(formatApiError(error));
  }
}

async function cancelOrder(row) {
  try {
    const { value } = await ElMessageBox.prompt('请填写取消原因', '取消工单', {
      inputPlaceholder: '请填写取消原因',
      inputValidator: (input) => Boolean(input?.trim()) || '取消原因不能为空'
    });
    await runTransition(row, 'CANCELLED', value.trim());
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(formatApiError(error));
  }
}

function openReschedule(row) {
  rescheduleOrder.value = row;
  rescheduleTime.value = row?.appointmentTime || '';
  rescheduleVisible.value = true;
}

async function doReschedule() {
  if (!rescheduleOrder.value) return;
  if (!rescheduleTime.value) {
    ElMessage.warning('请选择新的预约时间');
    return;
  }
  rescheduling.value = true;
  try {
    await reschedule(rescheduleOrder.value.id, rescheduleTime.value);
    ElMessage.success('改约成功（已通过冲突检测）');
    rescheduleVisible.value = false;
    await load();
    if (drawerVisible.value) {
      await openProgress({ ...rescheduleOrder.value });
    }
  } catch (error) {
    ElMessage.error(formatApiError(error));
  } finally {
    rescheduling.value = false;
  }
}

async function applyNextStatus(target) {
  if (!currentOrder.value) return;
  const row = currentOrder.value;
  if (target === 'RESCHEDULED') {
    openReschedule(row);
    return;
  }
  if (target === 'COMPLETED') {
    await acceptOrder(row);
    return;
  }
  if (target === 'PROCESSING') {
    await reworkOrder(row);
    return;
  }
  if (target === 'CANCELLED') {
    await cancelOrder(row);
    return;
  }
  try {
    if (target === 'PENDING_ACCEPT') {
      const { value } = await ElMessageBox.prompt('请填写维修结论', '提交待验收', {
        inputPlaceholder: '例如：已更换损坏部件并测试正常',
        inputValidator: (input) => Boolean(input?.trim()) || '维修结论不能为空'
      });
      await runTransition(row, target, null, value.trim());
      return;
    }
    await runTransition(row, target, `推进至${statusText(target)}`);
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(formatApiError(error));
  }
}

onMounted(load);
</script>
<style scoped>
.orders-page { max-width: 1400px; }
.page-header { display: flex; justify-content: space-between; align-items: flex-end; gap: 16px; margin-bottom: 16px; }
.page-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2d3d; }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: #8a97a6; }
.header-actions { display: flex; gap: 8px; }
.content-card { border: 1px solid #e9edf3; border-radius: 8px; }
.content-card :deep(.el-card__body) { padding: 16px 20px 20px; }
.toolbar { display: flex; justify-content: space-between; align-items: flex-end; gap: 16px; margin-bottom: 14px; }
.status-tabs { flex: 1; min-width: 0; }
.status-tabs :deep(.el-tabs__header) { margin: 0; }
.status-tabs :deep(.el-tabs__nav-wrap::after) { height: 1px; background: #e9edf3; }
.search-input { width: 280px; flex-shrink: 0; margin-bottom: 6px; }
.orders-table { width: 100%; --el-table-header-bg-color: #fafbfc; }
.orders-table :deep(th.el-table__cell) { color: #5f6b7a; font-weight: 600; background: #fafbfc; }
.evaluation-summary { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; margin-top: 16px; padding: 10px 12px; background: #f6fbff; border: 1px solid #e3f0fb; border-radius: 10px; }
.evaluation-label { color: #60798f; font-size: 13px; font-weight: 600; }
.evaluation-comment { color: #71869a; font-size: 12px; }
.evaluation-readonly { display: flex; flex-direction: column; gap: 14px; }
.next-actions { display: flex; gap: 8px; align-items: center; margin: 18px 0; color: #60798f; font-size: 13px; }
.timeline { margin-top: 20px; }
.timeline-title { color: #304d66; font-weight: 600; }
.timeline-remark { margin-top: 5px; color: #8a9caf; font-size: 12px; }
@media (max-width: 900px) {
  .page-header, .toolbar { flex-direction: column; align-items: stretch; }
  .search-input { width: 100%; margin-bottom: 0; }
}
</style>
