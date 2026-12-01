<template>
  <div class="workbench">
    <h2>接单工作台</h2>

    <!-- 概览卡片 -->
    <el-row :gutter="12" class="stats">
      <el-col :span="6"><el-card shadow="never"><el-statistic title="待接单" :value="countBy('ASSIGNED')" /></el-card></el-col>
      <el-col :span="6"><el-card shadow="never"><el-statistic title="上门中" :value="countBy('ON_THE_WAY')" /></el-card></el-col>
      <el-col :span="6"><el-card shadow="never"><el-statistic title="维修中" :value="countBy('PROCESSING')" /></el-card></el-col>
      <el-col :span="6"><el-card shadow="never"><el-statistic title="待验收" :value="countBy('PENDING_ACCEPT')" /></el-card></el-col>
    </el-row>

    <!-- 我的工单 -->
    <el-card shadow="never" style="margin-top: 16px">
      <template #header><span>我的工单</span></template>
      <el-table :data="orders" v-loading="loading" stripe>
        <el-table-column prop="orderNo" label="工单号" width="150" />
        <el-table-column prop="title" label="标题" min-width="130" show-overflow-tooltip />
        <el-table-column prop="building" label="楼栋" width="110" />
        <el-table-column prop="room" label="房间" width="80" />
        <el-table-column label="紧急" width="80">
          <template #default="{ row }">
            <el-tag :type="row.emergencyLevel === 'HIGH' ? 'danger' : row.emergencyLevel === 'MEDIUM' ? 'warning' : 'info'" size="small">
              {{ emergencyLabel(row.emergencyLevel) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="预约时间" width="160">
          <template #default="{ row }">{{ fmt(row.appointmentTime) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag size="small">{{ statusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="280" fixed="right">
          <template #default="{ row }">
            <el-button type="primary" link size="small" @click="openProgress(row)">进度</el-button>
            <el-button v-if="row.status === 'ASSIGNED'" v-permission="'order:progress'" type="primary" size="small"
              :loading="actingId === row.id" @click="onAccept(row)">接单并出发</el-button>


            <el-button v-if="row.status === 'ON_THE_WAY'" v-permission="'order:progress'" type="success" size="small"
              :loading="actingId === row.id" @click="onStart(row)">开始维修</el-button>
            <el-button v-if="row.status === 'PROCESSING'" v-permission="'order:progress'" type="success" size="small" :loading="actingId === row.id"
              @click="openComplete(row)">完成维修</el-button>
            <span v-if="!hasAction(row.status)" style="color:#999;font-size:13px">—</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 我的排班（本周） -->
    <el-card shadow="never" style="margin-top: 16px">
      <template #header><span>我的排班（未来 7 天）</span></template>
      <el-table :data="schedule" v-loading="loading" stripe>
        <el-table-column label="日期" width="130">
          <template #default="{ row }">{{ row.workDate }}</template>
        </el-table-column>
        <el-table-column label="时段" width="120">
          <template #default="{ row }">{{ slotLabel(row.timeSlot) }}</template>
        </el-table-column>
        <el-table-column prop="area" label="负责区域" />
        <el-table-column label="负载" width="160">
          <template #default="{ row }">{{ row.curOrders }} / {{ row.maxOrders }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 'FREE' ? 'success' : row.status === 'BUSY' ? 'warning' : 'info'">
              {{ row.status === 'FREE' ? '空闲' : row.status === 'BUSY' ? '繁忙' : '休息' }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 工单进度时间线 -->
    <el-drawer v-model="progressVisible" title="工单进度时间线" size="460px">
      <div v-loading="progressLoading">
      <template v-if="currentOrder">
        <el-descriptions :column="1" border size="small">
          <el-descriptions-item label="工单号">{{ currentOrder.orderNo }}</el-descriptions-item>
          <el-descriptions-item label="标题">{{ currentOrder.title }}</el-descriptions-item>
          <el-descriptions-item label="位置">{{ currentOrder.building || '-' }} {{ currentOrder.room || '' }}</el-descriptions-item>
          <el-descriptions-item label="当前状态">
            <el-tag size="small">{{ statusLabel(currentOrder.status) }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="维修结论">{{ currentOrder.result || '-' }}</el-descriptions-item>
        </el-descriptions>
        <div v-if="allowedNextStatuses.length" class="progress-next">
          <span>当前可流转：</span>
          <el-tag v-for="status in allowedNextStatuses" :key="status" type="info" effect="plain" size="small">
            {{ statusLabel(status) }}
          </el-tag>
        </div>
        <el-timeline v-if="timeline.length" class="progress-timeline">
          <el-timeline-item v-for="(item, index) in timeline" :key="item.id || index"
                            :timestamp="fmt(item.gmtCreate)" placement="top">
            <div class="progress-title">{{ timelineTitle(item) }}</div>
            <div v-if="item.remark" class="progress-remark">{{ item.remark }}</div>
          </el-timeline-item>
        </el-timeline>
        <el-empty v-else description="暂无进度记录" :image-size="60" />
      </template>
      </div>
    </el-drawer>

    <!-- 完成维修弹窗 -->
    <el-dialog v-model="completeVisible" title="完成维修" width="420px">
      <el-input v-model="completeResult" type="textarea" :rows="3" placeholder="填写维修结果说明（如：更换热水器温控器，已恢复正常）" />
      <template #footer>
        <el-button @click="completeVisible = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="doComplete">确认完成</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue';
import { ElMessage } from 'element-plus';
import { fetchMyOrders, acceptOrder, startRepair, completeOrder, fetchMySchedule } from '../api/worker';
import { fetchOrderProgress } from '../api/orders';
import { formatApiError } from '../api/http';

const orders = ref([]);
const schedule = ref([]);
const loading = ref(false);
const actingId = ref(null);
const acting = ref(false);
const completeVisible = ref(false);
const completeResult = ref('');
const completeTarget = ref(null);
const progressVisible = ref(false);
const progressLoading = ref(false);
const currentOrder = ref(null);
const timeline = ref([]);
const allowedNextStatuses = ref([]);

const EMERGENCY = { HIGH: '紧急', MEDIUM: '较急', LOW: '一般' };
const STATUS = {
  SUBMITTED: '待派单', ASSIGNED: '已派单', PENDING_ACCEPT: '待验收', ON_THE_WAY: '上门中',
  PROCESSING: '维修中', COMPLETED: '已完成', CANCELLED: '已取消', RESCHEDULED: '已改约'
};
const SLOTS = { MORNING: '上午', AFTERNOON: '下午', EVENING: '晚间' };
const emergencyLabel = (v) => EMERGENCY[v] || v;
const statusLabel = (v) => STATUS[v] || v;
const slotLabel = (v) => SLOTS[v] || v;
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '-');
const countBy = (s) => orders.value.filter((o) => o.status === s).length;
const hasAction = (s) => ['ASSIGNED', 'ON_THE_WAY', 'PROCESSING'].includes(s);

async function load() {
  loading.value = true;
  try {
    const [o, s] = await Promise.all([fetchMyOrders(), fetchMySchedule()]);
    orders.value = Array.isArray(o) ? o : [];
    schedule.value = Array.isArray(s) ? s : [];
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    loading.value = false;
  }
}

async function openProgress(row) {
  progressLoading.value = true;
  try {
    const progress = await fetchOrderProgress(row.id);
    currentOrder.value = progress.order;
    timeline.value = progress.timeline || [];
    allowedNextStatuses.value = progress.allowedNextStatuses || [];
    progressVisible.value = true;
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    progressLoading.value = false;
  }
}

function timelineTitle(item) {
  return item.fromStatus
    ? `${statusLabel(item.fromStatus)} → ${statusLabel(item.toStatus)}`
    : `创建工单：${statusLabel(item.toStatus)}`;
}

async function withLoading(row, fn, successMsg) {
  actingId.value = row.id;
  try {
    await fn(row);
    ElMessage.success(successMsg);
    await load();
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    actingId.value = null;
  }
}

const onAccept = (row) => withLoading(row, (current) => acceptOrder(current.id, current.version ?? 0), '接单成功，已标记上门中');
const onStart = (row) => withLoading(row, (current) => startRepair(current.id, current.version ?? 0), '已开始维修');

function openComplete(row) {
  completeTarget.value = row;
  completeResult.value = '';
  completeVisible.value = true;
}

async function doComplete() {
  if (!completeResult.value.trim()) {
    ElMessage.warning('请填写维修结果说明');
    return;
  }
  acting.value = true;
  try {
    await completeOrder(completeTarget.value.id, completeResult.value.trim(), completeTarget.value.version ?? 0);
    ElMessage.success('维修完成，等待学生验收');
    completeVisible.value = false;
    await load();
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    acting.value = false;
  }
}

onMounted(load);
</script>

<style scoped>
.workbench h2 {
  margin-bottom: 20px;
}
.progress-next { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; margin: 16px 0; color: #60798f; font-size: 13px; }
.progress-timeline { margin-top: 18px; }
.progress-title { color: #304d66; font-weight: 600; }
.progress-remark { margin-top: 4px; color: #8a9caf; font-size: 12px; }
</style>
