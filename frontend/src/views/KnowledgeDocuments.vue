<template>
  <div class="doc-page">
    <div class="page-header">
      <div class="title-block">
        <h2 class="page-title">文档知识库</h2>
        <p class="page-subtitle">上传 PDF / DOCX / TXT，自动解析分块、人工审核后索引发布，检索结果可追溯到文档与页码</p>
      </div>
      <div class="header-actions">
        <el-button class="hdr-btn" @click="goBack">
          <el-icon><ArrowLeft /></el-icon> 返回知识库
        </el-button>
        <el-button class="hdr-btn" :loading="loading" @click="load">
          <el-icon><Refresh /></el-icon> 刷新
        </el-button>
        <el-button class="hdr-btn" type="primary" @click="openUpload">上传文档</el-button>
      </div>
    </div>

    <el-card class="content-card" shadow="never">
      <div class="filters">
        <el-input v-model="keyword" class="filter-item" placeholder="搜索文档名" clearable>
          <template #prefix><el-icon><Search /></el-icon></template>
        </el-input>
        <el-select v-model="filterStatus" class="filter-item sm" clearable placeholder="文档状态">
          <el-option v-for="(text, value) in STATUS_TEXT" :key="value" :label="text" :value="value" />
        </el-select>
        <el-button class="query-btn" @click="load">查询</el-button>
      </div>

      <el-table
        ref="tableRef"
        :data="filteredList"
        v-loading="loading"
        size="small"
        row-key="id"
        class="doc-table"
        @expand-change="onExpandChange"
      >
        <el-table-column type="expand">
          <template #default="{ row }">
            <!-- 展开面板的数据是懒加载的：onExpandChange 里首次展开才调 loadChunks(row.id)，
                 “刷新分块”按钮传 force=true 强制重新拉取 -->
            <div class="chunk-panel">
              <div class="chunk-head">
                <span class="chunk-title">分块预览（{{ chunksOf(row.id).length }}）</span>
                <el-button size="small" :loading="chunkLoading[row.id]" @click="loadChunks(row.id, true)">刷新分块</el-button>
              </div>
              <el-table :data="chunksOf(row.id)" size="small" v-loading="chunkLoading[row.id]">
                <el-table-column prop="chunkIndex" label="#" width="54" align="center" />
                <el-table-column label="位置" width="150">
                  <template #default="{ row: chunk }">
                    <span v-if="chunk.pageNumber">第 {{ chunk.pageNumber }} 页</span>
                    <span v-if="chunk.sectionTitle" class="section-title">{{ chunk.sectionTitle }}</span>
                    <span v-if="!chunk.pageNumber && !chunk.sectionTitle">-</span>
                  </template>
                </el-table-column>
                <el-table-column label="内容" min-width="280">
                  <template #default="{ row: chunk }">
                    <!-- 优先展示人工修订后的 editedContent，没有才回落到解析原始 chunkContent -->
                    <div class="chunk-content">{{ chunk.editedContent || chunk.chunkContent }}</div>
                    <el-tag v-if="chunk.editedContent" size="small" type="warning" class="edited-tag">已人工修订</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="审核" width="88" align="center">
                  <template #default="{ row: chunk }">
                    <el-tag size="small" :type="reviewTagType(chunk.reviewStatus)">{{ chunk.reviewStatus }}</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="索引" width="130" align="center">
                  <template #default="{ row: chunk }">
                    <el-tag size="small" :type="indexTagType(chunk.vectorIndexStatus)">V {{ chunk.vectorIndexStatus }}</el-tag>
                    <el-tag size="small" :type="indexTagType(chunk.bm25IndexStatus)" class="ml4">B {{ chunk.bm25IndexStatus }}</el-tag>
                  </template>
                </el-table-column>
                <el-table-column prop="tokenCount" label="Token" width="70" align="center" />
                <el-table-column label="操作" width="220" align="center">
                  <template #default="{ row: chunk }">
                    <div class="chunk-op-wrap">
                      <el-button
                        v-if="chunk.reviewStatus === 'PENDING'"
                        class="chunk-op-btn" link type="success"
                        @click="doReviewChunk(row, chunk, true)"
                      >通过</el-button>
                      <el-button
                        v-if="chunk.reviewStatus === 'PENDING'"
                        class="chunk-op-btn" link type="danger"
                        @click="doReviewChunk(row, chunk, false)"
                      >拒绝</el-button>
                      <el-button class="chunk-op-btn" link type="primary" @click="openChunkEdit(row, chunk)">编辑</el-button>
                      <el-button
                        class="chunk-op-btn" link type="danger"
                        :disabled="chunk.chunkStatus === 'DELETED'"
                        @click="doDeleteChunk(row, chunk)"
                      >删除</el-button>
                    </div>
                  </template>
                </el-table-column>
                <template #empty><el-empty description="暂无分块" :image-size="64" /></template>
              </el-table>
            </div>
          </template>
        </el-table-column>

        <el-table-column prop="id" label="ID" width="64" align="center" />
        <el-table-column prop="documentName" label="文档名" min-width="180" show-overflow-tooltip />
        <el-table-column prop="fileType" label="类型" width="70" align="center" />
        <el-table-column label="状态" width="96" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.documentStatus)">{{ STATUS_TEXT[row.documentStatus] || row.documentStatus }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="chunkCount" label="分块" width="64" align="center" />
        <el-table-column label="版本" width="120" align="center">
          <template #default="{ row }">
            v{{ row.version }}
            <el-tag v-if="row.currentVersionFlag" size="small" type="success" class="ml4">当前</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="modelVersion" label="模型版本" width="120" show-overflow-tooltip />
        <el-table-column label="上传时间" width="160">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="280" fixed="right" align="center">
          <template #default="{ row }">
            <div class="op-wrap">
              <!-- 固定主操作槽位：不同状态下也不会造成按钮左右跳动 -->
              <div class="op-primary">
                <!-- 文档状态机分支：CHUNKED/REVIEWING → 审核；UPLOADED/FAILED → 重新解析；
                     INDEX_FAILED → 重试索引；其余状态（解析中/索引中/已发布等）只留占位 -->
                <template v-if="['CHUNKED', 'REVIEWING'].includes(row.documentStatus)">
                  <el-button
                    class="op-approve"
                    size="small"
                    type="success"
                    @click="doReviewDocument(row, true)"
                  >通过</el-button>
                  <el-button
                    class="op-reject"
                    size="small"
                    type="danger"
                    plain
                    @click="doReviewDocument(row, false)"
                  >拒绝</el-button>
                </template>
                <el-button
                  v-else-if="['UPLOADED', 'FAILED'].includes(row.documentStatus)"
                  class="op-single"
                  size="small"
                  type="primary"
                  plain
                  @click="doParse(row)"
                >重新解析</el-button>
                <el-button
                  v-else-if="row.documentStatus === 'INDEX_FAILED'"
                  class="op-single"
                  size="small"
                  type="warning"
                  plain
                  @click="doRetryIndex(row)"
                >重试索引</el-button>
                <span v-else class="op-placeholder"></span>
              </div>

              <el-button class="chunk-view-btn" size="small" plain @click="toggleExpand(row)">
                {{ expandedRows.has(row.id) ? '收起分块' : '查看分块' }}
              </el-button>

              <el-dropdown trigger="click" @command="(command) => handleDocumentAction(row, command)">
                <el-button class="more-btn" text circle aria-label="更多操作">
                  <el-icon><MoreFilled /></el-icon>
                </el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <!-- 二选一：未停用只提供“停用”；已停用才放开“重新启用 / 永久删除” -->
                    <el-dropdown-item v-if="row.documentStatus !== 'OFFLINE'" command="offline">
                      停用文档
                    </el-dropdown-item>
                    <template v-else>
                      <el-dropdown-item command="enable">重新启用</el-dropdown-item>
                      <el-dropdown-item command="delete" divided>永久删除</el-dropdown-item>
                    </template>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
            </div>
          </template>
        </el-table-column>
        <template #empty><el-empty description="暂无文档，先上传一份 PDF / DOCX / TXT" :image-size="80" /></template>
      </el-table>
    </el-card>

    <!-- 上传：auto-upload=false 表示选完文件不立即上传，点“上传并解析”才由 doUpload 手动提交；
         弹窗关闭（@closed）时统一 resetUpload 清空文件与进度 -->
    <el-dialog v-model="uploadVisible" title="上传文档" width="520px" @closed="resetUpload">
      <el-upload
        ref="uploadRef"
        drag
        :auto-upload="false"
        :limit="1"
        accept=".pdf,.docx,.txt"
        :on-change="onFileChange"
        :on-remove="() => { uploadFile = null; uploadPercent = 0; }"
      >
        <el-icon class="upload-icon"><UploadFilled /></el-icon>
        <div class="el-upload__text">拖拽文件到此处，或 <em>点击选择</em></div>
        <template #tip>
          <div class="el-upload__tip">支持 PDF / DOCX / TXT，单文件不超过 50MB；重复文件按 SHA-256 拦截。</div>
        </template>
      </el-upload>
      <div class="upload-row">
        <span class="label">所属类别</span>
        <el-select v-model="uploadCategoryId" clearable placeholder="可选">
          <el-option v-for="c in CATEGORIES" :key="c.id" :label="c.name" :value="c.id" />
        </el-select>
      </div>
      <el-progress v-if="uploading" :percentage="uploadPercent" :stroke-width="10" class="upload-progress" />
      <template #footer>
        <el-button @click="uploadVisible = false">取消</el-button>
        <el-button type="primary" :loading="uploading" :disabled="!uploadFile" @click="doUpload">
          {{ uploading ? '上传中…' : '上传并解析' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 分块编辑 -->
    <el-dialog v-model="chunkEditVisible" title="编辑分块" width="640px">
      <el-input v-model="chunkEditContent" type="textarea" :rows="10" placeholder="编辑后的内容需重新审核" />
      <template #footer>
        <el-button @click="chunkEditVisible = false">取消</el-button>
        <el-button type="primary" :loading="chunkEditSaving" @click="saveChunkEdit">保存并重置审核</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
/**
 * 文档知识库页（管理员端，原始文档管理）
 *
 * 页面职责：管理“上传文档 → 异步解析 → 分块 → 人工审核 → 索引发布”这条链路的原始资料，
 * 让知识库的每条检索结果都能追溯回具体文档与页码。
 *
 * 主要功能区：
 *   1. 文档列表：文档名/状态筛选、状态与版本标签、上传时间、按状态展示的主操作按钮
 *   2. 展开行分块面板：分块位置（页码 / 小节标题）、内容（含“已人工修订”标记）、
 *      向量(V)/BM25(B) 双索引状态、单分块的通过 / 拒绝 / 编辑 / 删除
 *   3. 上传弹窗：拖拽选择单文件（PDF/DOCX/TXT、≤50MB、重复文件按 SHA-256 拦截）、可选所属类别、上传进度条
 *   4. 分块编辑弹窗：人工修订分块内容，保存后审核状态会被重置、需重新审核
 *   5. 状态轮询：列表里存在 UPLOADED/PARSING/INDEXING 等进行中文档时每 4 秒自动刷新，
 *      全部进入终态后自动停表；页面卸载时清理定时器
 *
 * 调用的后端接口群（均来自 frontend/src/api/knowledgeDocuments.js）：
 *   - 列表 / 上传 / 解析：listDocuments、uploadDocument、parseDocument
 *   - 分块：listDocumentChunks、updateDocumentChunk、deleteDocumentChunk、reviewDocumentChunk
 *   - 文档级操作：reviewDocument、offlineDocument、enableDocument、retryDocumentIndex、deleteDocument
 *   - 错误文案归一化：formatApiError（../api/http）
 */

import { computed, onMounted, onUnmounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ArrowLeft, Refresh, Search, UploadFilled, MoreFilled } from '@element-plus/icons-vue';
import {
  deleteDocument, deleteDocumentChunk, enableDocument, listDocumentChunks, listDocuments, offlineDocument,
  parseDocument, retryDocumentIndex, reviewDocument, reviewDocumentChunk, updateDocumentChunk, uploadDocument
} from '../api/knowledgeDocuments';
import { REPAIR_CATEGORIES } from '../constants/repairCategories';
import { formatApiError } from '../api/http';

// ------------------------------ 字典与常量 ------------------------------
// 文档状态机全集（后端 document_status），用于筛选下拉与状态标签文案
const STATUS_TEXT = {
  UPLOADED: '已上传',
  PARSING: '解析中',
  CHUNKED: '已分块',
  REVIEWING: '审核中',
  INDEXING: '索引中',
  INDEX_FAILED: '索引失败',
  PUBLISHED: '已发布',
  REJECTED: '已拒绝',
  FAILED: '解析失败',
  OFFLINE: '已停用'
};
const CATEGORIES = REPAIR_CATEGORIES;
// 处于“进行中”的状态：命中任意一个就开 4 秒轮询，全部离开后自动停表
const POLLING_STATUSES = new Set(['UPLOADED', 'PARSING', 'INDEXING']);

// ------------------------------ 列表与筛选状态 ------------------------------
const router = useRouter();
const loading = ref(false);
const list = ref([]);              // 服务端返回的全量文档（状态筛选/关键词都在前端 computed 里做）
const keyword = ref('');
const filterStatus = ref('');
const tableRef = ref();            // el-table 引用，toggleExpand 靠它切换展开行

// 上传弹窗状态
const uploadVisible = ref(false);
const uploading = ref(false);
const uploadPercent = ref(0);
const uploadFile = ref(null);      // el-upload 的 raw File，真正提交给 uploadDocument 的对象
const uploadCategoryId = ref(null);
const uploadRef = ref();

// 分块数据：按 documentId 分别缓存，避免展开多行时互相覆盖
const chunksByDoc = ref({});
const chunkLoading = ref({});      // 每个文档一个 loading 标记
const expandedRows = ref(new Set()); // 当前已展开的文档 id 集合（用于按钮文案与兜底逻辑）

// 分块编辑弹窗：target 里同时记 documentId 与 chunkId，保存时直接拼接口路径
const chunkEditVisible = ref(false);
const chunkEditSaving = ref(false);
const chunkEditContent = ref('');
const chunkEditTarget = ref(null);

let pollTimer = null;              // 进行中文档的状态轮询定时器，卸载时必须清理

/** 前端过滤：状态精确匹配 + 文档名子串（不区分大小写），不发请求 */
const filteredList = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return list.value.filter((doc) => {
    if (filterStatus.value && doc.documentStatus !== filterStatus.value) {
      return false;
    }
    if (kw && !String(doc.documentName || '').toLowerCase().includes(kw)) {
      return false;
    }
    return true;
  });
});

// ------------------------------ 工具函数与文档级操作 ------------------------------

/** 把 ISO 时间（2025-01-01T12:00:00）转成 “2025-01-01 12:00:00”，空值显示 “-” */
function formatTime(value) {
  if (!value) {
    return '-';
  }
  return String(value).replace('T', ' ').slice(0, 19);
}

/** 重新启用已停用文档：后端会连带重建索引，恢复检索前先要用户确认 */
async function doEnable(row) {
  try {
    await ElMessageBox.confirm(
      `启用「${row.documentName}」将重新构建索引，完成后恢复检索，是否继续？`,
      '启用文档', { type: 'warning' });
  } catch {
    return;
  }
  try {
    await enableDocument(row.id);
    ElMessage.success('已提交启用，正在重建索引');
    await load();
  } catch (e) {
    ElMessage.error('启用失败：' + formatApiError(e));
  }
}

/** 索引失败（INDEX_FAILED）时的手动重试入口，无需确认框 */
async function doRetryIndex(row) {
  try {
    await retryDocumentIndex(row.id);
    ElMessage.success('已提交索引重试');
    await load();
  } catch (e) {
    ElMessage.error('索引重试失败：' + formatApiError(e));
  }
}

/** 永久删除文档（原始文件 + 分块 + 索引一并清除）：强确认 + 危险按钮样式，仅对已停用文档开放 */
async function doDeleteDocument(row) {
  try {
    await ElMessageBox.confirm(
      `永久删除「${row.documentName}」会清除原始文件、分块和索引，且无法恢复。确定继续吗？`,
      '永久删除文档', { type: 'error', confirmButtonText: '永久删除', confirmButtonClass: 'el-button--danger' });
  } catch {
    return;
  }
  try {
    await deleteDocument(row.id);
    ElMessage.success('文档及其文件、分块和索引已永久删除');
    await load();
  } catch (e) {
    ElMessage.error('永久删除失败：' + formatApiError(e));
  }
}

// 以下三个都是 el-tag 的 type 映射：文档状态 / 分块审核状态 / 索引状态
function statusTagType(status) {
  if (status === 'PUBLISHED') {
    return 'success';
  }
  if (status === 'FAILED' || status === 'INDEX_FAILED' || status === 'REJECTED') {
    return 'danger';
  }
  if (status === 'PARSING' || status === 'INDEXING' || status === 'REVIEWING') {
    return 'warning';
  }
  if (status === 'OFFLINE') {
    return 'info';
  }
  return '';
}

function reviewTagType(status) {
  if (status === 'APPROVED') {
    return 'success';
  }
  if (status === 'REJECTED') {
    return 'danger';
  }
  return 'warning';
}

function indexTagType(status) {
  if (status === 'READY') {
    return 'success';
  }
  if (status === 'FAILED') {
    return 'danger';
  }
  if (status === 'SKIPPED') {
    return 'info';
  }
  return 'warning';
}

/**
 * 拉取文档列表（一次取全量，前端过滤 + 分页都不走服务端）。
 * 成功后顺带调用 schedulePolling()，由它决定是否需要开/关 4 秒轮询。
 */
async function load() {
  loading.value = true;
  try {
    const resp = await listDocuments({});
    list.value = resp?.data || [];
    schedulePolling();
  } catch (e) {
    list.value = [];
    ElMessage.error('文档列表加载失败：' + formatApiError(e));
  } finally {
    loading.value = false;
  }
}

/**
 * 状态轮询调度（唯一开关定时器的地方）：
 * 只要还有 UPLOADED/PARSING/INDEXING 的文档就起一个 4s 的 setInterval 反复 load()；
 * 全部进入终态则 clearInterval 归零。
 * 用 !loading.value 挡住“上一轮还没回来又发新请求”的重复请求。
 */
function schedulePolling() {
  const needPolling = list.value.some((doc) => POLLING_STATUSES.has(doc.documentStatus));
  if (needPolling && !pollTimer) {
    pollTimer = setInterval(() => {
      if (!loading.value) {
        load();
      }
    }, 4000);
  } else if (!needPolling && pollTimer) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

function goBack() {
  router.push('/knowledge');
}

// ------------------------------------------------------------------ 上传

function openUpload() {
  uploadVisible.value = true;
}

/** el-upload 的 on-change 回调：只取原始 File 对象存起来，此时并未真正上传 */
function onFileChange(file) {
  uploadFile.value = file.raw;
  uploadPercent.value = 0;
}

/** 弹窗关闭 / 重新打开前的复位：清文件、进度、类别，并让 el-upload 清掉已选列表 */
function resetUpload() {
  uploadFile.value = null;
  uploadPercent.value = 0;
  uploading.value = false;
  uploadCategoryId.value = null;
  uploadRef.value?.clearFiles();
}

/**
 * 提交上传：FormData 里带 file 与可选 categoryId，第三个参数是上传进度回调
 * （uploadDocument 内部用 axios onUploadProgress 把百分比写进 uploadPercent）。
 * 成功即关弹窗并刷新列表——后端收到后会自动进入解析流程，进度靠上面的轮询跟踪。
 */
async function doUpload() {
  if (!uploadFile.value) {
    return;
  }
  uploading.value = true;
  uploadPercent.value = 0;
  try {
    const resp = await uploadDocument(uploadFile.value, uploadCategoryId.value,
      (percent) => { uploadPercent.value = percent; });
    ElMessage.success(resp?.message || '上传成功，已开始解析');
    uploadVisible.value = false;
    await load();
  } catch (e) {
    ElMessage.error('上传失败：' + formatApiError(e));
  } finally {
    uploading.value = false;
  }
}

// -------------------------------------------------------------- 文档操作

/** 下拉菜单命令分发：offline / enable / delete 三条路径分别对应下面三个函数 */
function handleDocumentAction(row, command) {
  if (command === 'offline') return doOffline(row);
  if (command === 'enable') return doEnable(row);
  if (command === 'delete') return doDeleteDocument(row);
}

/** UPLOADED / FAILED 状态下重新触发异步解析；提交成功后刷新列表（状态进入 PARSING 会自动开始轮询） */
async function doParse(row) {
  try {
    await parseDocument(row.id);
    ElMessage.success('已提交解析，请稍后刷新');
    await load();
  } catch (e) {
    ElMessage.error('提交解析失败：' + formatApiError(e));
  }
}

/**
 * 整份文档审核：通过（进入索引流程）或拒绝。
 * 确认 → reviewDocument(id, approved) → 刷新列表；
 * 若该文档的分块面板正处于展开状态，再强制刷新一次分块，保证分块审核状态同步。
 */
async function doReviewDocument(row, approved) {
  const action = approved ? '审核通过并进入索引' : '拒绝整份文档';
  try {
    await ElMessageBox.confirm(`确定要${action}「${row.documentName}」吗？`, '文档审核', { type: 'warning' });
  } catch {
    return;
  }
  try {
    const resp = await reviewDocument(row.id, approved);
    ElMessage.success(resp?.message || (approved ? '审核通过，正在索引' : '已拒绝'));
    await load();
    if (expandedRows.value.has(row.id)) {
      await loadChunks(row.id, true);
    }
  } catch (e) {
    ElMessage.error('审核失败：' + formatApiError(e));
  }
}

/** 停用文档：立即从检索中移除（不删数据），确认后调 offlineDocument 并刷新 */
async function doOffline(row) {
  try {
    await ElMessageBox.confirm(
      `停用后「${row.documentName}」将立即不可被检索，是否继续？`, '停用文档', { type: 'warning' });
  } catch {
    return;
  }
  try {
    await offlineDocument(row.id);
    ElMessage.success('文档已停用');
    await load();
  } catch (e) {
    ElMessage.error('停用失败：' + formatApiError(e));
  }
}

// -------------------------------------------------------------- 分块操作

/** 取某个文档的分块数组（模板里多处用），没有缓存时返回空数组 */
function chunksOf(documentId) {
  return chunksByDoc.value[documentId] || [];
}

/**
 * 加载指定文档的分块并写入 chunksByDoc。
 * force=false 时走缓存（已加载过就直接返回），force=true 用于“刷新分块”和审核/编辑/删除后的回刷。
 * 采用整体替换对象的写法触发响应式更新（分块表是按 documentId 分别取的）。
 */
async function loadChunks(documentId, force = false) {
  if (!force && chunksByDoc.value[documentId]) {
    return;
  }
  chunkLoading.value = { ...chunkLoading.value, [documentId]: true };
  try {
    const resp = await listDocumentChunks(documentId);
    chunksByDoc.value = { ...chunksByDoc.value, [documentId]: resp?.data || [] };
  } catch (e) {
    ElMessage.error('分块加载失败：' + formatApiError(e));
  } finally {
    chunkLoading.value = { ...chunkLoading.value, [documentId]: false };
  }
}

/**
 * 展开行变化回调：Element Plus 传 (row, expandedRows)，
 * 用 expandedRows 里是否包含当前行来区分“展开/收起”。
 * 展开时懒加载该文档的分块并记入 expandedRows；收起时从集合里移除。
 */
async function onExpandChange(row, expanded) {
  const rows = Array.isArray(expanded) ? expanded : [];
  const isOpen = rows.some((item) => item.id === row.id);
  const next = new Set(expandedRows.value);
  if (isOpen) {
    next.add(row.id);
    await loadChunks(row.id);
  } else {
    next.delete(row.id);
  }
  expandedRows.value = next;
}

/**
 * “查看分块 / 收起分块”按钮：优先通过 tableRef.toggleRowExpansion 让表格自己切换，
 * 从而复用 onExpandChange 的懒加载；拿不到表格引用时走兜底分支（见函数内注释）。
 */
async function toggleExpand(row) {
  const opened = expandedRows.value.has(row.id);
  if (tableRef.value) {
    tableRef.value.toggleRowExpansion(row, !opened);
    return;
  }
  // 兜底：直接加载分块
  expandedRows.value = new Set([...expandedRows.value, row.id]);
  await loadChunks(row.id, true);
}

/** 单个分块的通过 / 拒绝：无需确认，成功后强制刷新该文档的分块列表 */
async function doReviewChunk(doc, chunk, approved) {
  try {
    await reviewDocumentChunk(doc.id, chunk.id, approved);
    ElMessage.success(approved ? '分块已通过' : '分块已拒绝');
    await loadChunks(doc.id, true);
  } catch (e) {
    ElMessage.error('分块审核失败：' + formatApiError(e));
  }
}

/** 打开分块编辑弹窗：记住 documentId/chunkId，内容以人工修订版优先、否则用解析原文预填 */
function openChunkEdit(doc, chunk) {
  chunkEditTarget.value = { documentId: doc.id, chunkId: chunk.id };
  chunkEditContent.value = chunk.editedContent || chunk.chunkContent || '';
  chunkEditVisible.value = true;
}

/**
 * 保存分块修订：内容非空校验 → updateDocumentChunk(documentId, chunkId, content)
 * → 关弹窗并强制刷新分块。后端保存后会把该分块审核状态重置，必须重新审核（见按钮文案）。
 */
async function saveChunkEdit() {
  if (!chunkEditTarget.value) {
    return;
  }
  if (!chunkEditContent.value.trim()) {
    ElMessage.warning('分块内容不能为空');
    return;
  }
  chunkEditSaving.value = true;
  try {
    await updateDocumentChunk(chunkEditTarget.value.documentId, chunkEditTarget.value.chunkId,
      chunkEditContent.value);
    ElMessage.success('分块已保存，需重新审核');
    chunkEditVisible.value = false;
    await loadChunks(chunkEditTarget.value.documentId, true);
  } catch (e) {
    ElMessage.error('保存失败：' + formatApiError(e));
  } finally {
    chunkEditSaving.value = false;
  }
}

/** 删除分块：确认 → deleteDocumentChunk → 刷新；已删除（chunkStatus=DELETED）的行按钮置灰 */
async function doDeleteChunk(doc, chunk) {
  try {
    await ElMessageBox.confirm('删除后该分块不会进入索引，是否继续？', '删除分块', { type: 'warning' });
  } catch {
    return;
  }
  try {
    await deleteDocumentChunk(doc.id, chunk.id);
    ElMessage.success('分块已删除');
    await loadChunks(doc.id, true);
  } catch (e) {
    ElMessage.error('删除失败：' + formatApiError(e));
  }
}

// 首次进入即拉取列表；卸载时务必清掉轮询定时器，否则后台标签页会一直空跑请求
onMounted(load);
onUnmounted(() => {
  if (pollTimer) {
    clearInterval(pollTimer);
  }
  pollTimer = null;
});
</script>

<style scoped>
.doc-page { padding: 4px 2px 24px; }
.page-header { display: flex; justify-content: space-between; align-items: flex-end; gap: 16px; margin-bottom: 14px; }
.page-title { margin: 0; font-size: 20px; font-weight: 700; }
.page-subtitle { margin: 6px 0 0; color: #8a94a6; font-size: 12px; }
.header-actions { display: flex; gap: 8px; }
.content-card { border-radius: 10px; }
.filters { display: flex; flex-wrap: wrap; gap: 10px; margin-bottom: 12px; }
.filter-item { width: 240px; }
.filter-item.sm { width: 170px; }\n.filters .query-btn { width: 104px; }
.doc-table :deep(.el-table__expanded-cell) { padding: 8px 16px 16px; background: #fafbfc; }
.chunk-panel { border-left: 3px solid #d8e2f0; padding-left: 12px; }
.chunk-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px; }
.chunk-title { font-weight: 600; font-size: 13px; color: #46536b; }
.chunk-content { white-space: pre-wrap; line-height: 1.55; font-size: 12px; color: #3d4657; }
.section-title { display: block; color: #7a8599; font-size: 12px; }
.edited-tag { margin-top: 4px; }
.ml4 { margin-left: 4px; }
.op-wrap {
  width: 100%;
  display: grid;
  grid-template-columns: 104px 92px 28px;
  align-items: center;
  justify-content: center;
  column-gap: 6px;
  white-space: nowrap;
}
.op-primary {
  width: 104px;
  min-width: 104px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
}
.op-primary :deep(.el-button) {
  margin: 0;
  min-width: 48px;
  padding-left: 8px;
  padding-right: 8px;
}
.op-primary :deep(.op-single) {
  width: 100%;
  min-width: 0;
}
.op-placeholder {
  display: block;
  width: 100%;
  height: 1px;
}
.chunk-view-btn {
  width: 92px;
  margin: 0;
  padding-left: 8px;
  padding-right: 8px;
}
.more-btn {
  width: 28px;
  height: 28px;
  margin: 0;
  padding: 0;
  color: #7b8798;
  border-radius: 6px;
}
.more-btn:hover {
  color: var(--el-color-primary);
  background: #f2f6fc;
}
.chunk-op-wrap {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: nowrap;
  gap: 10px;
  white-space: nowrap;
}
.chunk-op-btn { margin: 0; padding: 2px 0; }
.doc-table :deep(.el-table__fixed-right::before) {
  display: none;
}
.doc-table :deep(.el-table__fixed-right) {
  box-shadow: none;
}
.upload-icon { font-size: 44px; color: #a7b3c7; }
.upload-row { display: flex; align-items: center; gap: 12px; margin-top: 14px; }
.upload-row .label { color: #5b667c; font-size: 13px; }
.upload-progress { margin-top: 14px; }
</style>
