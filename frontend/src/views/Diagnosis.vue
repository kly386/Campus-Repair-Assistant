<template>
  <div class="diagnosis-layout" :class="{ 'sidebar-collapsed': historyCollapsed }">
    <!-- 左侧会话侧栏：historyCollapsed 控制整体折叠（窄屏由 syncSidebarForViewport 自动收起），
         折叠后隐藏品牌区 / 历史列表 / 底部状态，只保留“新建对话”与刷新图标按钮 -->
    <aside class="conversation-sidebar">
      <div class="sidebar-top">
        <div v-if="!historyCollapsed" class="sidebar-brand">
          <span class="sidebar-brand-icon"><el-icon><ChatDotRound /></el-icon></span>
          <span>维修助手</span>
        </div>
        <el-button class="collapse-btn" text circle @click="historyCollapsed = !historyCollapsed" :title="historyCollapsed ? '展开侧边栏' : '收起侧边栏'">
          <el-icon><DArrowLeft v-if="!historyCollapsed" /><DArrowRight v-else /></el-icon>
        </el-button>
      </div>

      <el-button class="new-chat-btn" :class="{ 'icon-only': historyCollapsed }" type="primary" @click="startNewConversation">
        <el-icon><Plus /></el-icon>
        <span v-if="!historyCollapsed">新建对话</span>
      </el-button>

      <div v-if="!historyCollapsed" class="sidebar-section">
        <div class="sidebar-section-title">
          <span>最近对话</span>
          <el-button text circle size="small" title="刷新历史记录" @click="loadHistory">
            <el-icon><Refresh /></el-icon>
          </el-button>
        </div>
        <div v-loading="historyLoading" class="sidebar-history">
          <el-empty v-if="!historyLoading && !historyList.length" :image-size="48" description="还没有历史对话" />
          <button
            v-for="c in historyList"
            :key="c.id"
            type="button"
            class="sidebar-history-item"
            :class="{ active: String(c.id) === String(conversationId) }"
            @click="loadConversation(c)"
          >
            <span class="sidebar-history-title">{{ c.title || '未命名会话' }}</span>
            <span class="sidebar-history-preview">{{ c.lastMessagePreview || '暂无消息' }}</span>
            <span class="sidebar-history-time">{{ formatTime(c.lastMessageAt || c.gmtCreate) }}</span>
            <!-- @click.stop：点“更多”按钮时不能触发外层历史项的 loadConversation -->
            <span class="sidebar-history-actions" @click.stop>
              <el-dropdown trigger="click" @command="(command) => handleHistoryCommand(command, c)">
                <el-button text circle size="small" title="更多操作"><el-icon><MoreFilled /></el-icon></el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item command="rename">重命名</el-dropdown-item>
                    <el-dropdown-item command="pin">{{ c.pinned ? '取消置顶' : '置顶' }}</el-dropdown-item>
                    <el-dropdown-item command="archive">{{ c.archived ? '取消归档' : '归档' }}</el-dropdown-item>
                    <el-dropdown-item command="delete" divided>删除</el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
            </span>
          </button>
        </div>
      </div>
      <div v-else class="collapsed-sidebar-actions">
        <el-button text circle title="刷新历史记录" @click="loadHistory"><el-icon><Refresh /></el-icon></el-button>
      </div>
      <div v-if="!historyCollapsed" class="sidebar-footer">
        <span class="sidebar-status-dot"></span>
        <span>AI 维修知识助手</span>
      </div>
    </aside>

    <main class="diagnosis-main">
    <div class="page-head">
      <div class="head-left">
        <div class="hero-icon"><el-icon><ChatDotRound /></el-icon></div>
        <div class="head-text">
          <h2>维修助手</h2>
          <p class="subtitle">描述设备问题，AI 将结合知识库提供排查建议；复杂问题可继续追问或转报修。</p>
        </div>
      </div>
      <div class="status-row">
        <!-- 连接徽标：class 直接绑 wsStatus（connecting / connected / fallback）换配色，文案取自 connText -->
        <span class="conn-badge" :class="wsStatus">
          <i class="dot" />{{ connText }}
        </span>
        <div v-if="stats.feedback" class="stats-chip">
          <span>分析 <b>{{ stats.total }}</b></span>
          <el-divider direction="vertical" />
          <span>解决率 <b>{{ stats.solvedRate }}%</b></span>
          <template v-if="stats.aborted">
            <el-divider direction="vertical" />
            <span>中止 {{ stats.aborted }}</span>
          </template>
        </div>
      </div>
    </div>

    <el-card class="chat-card">
      <div
        ref="chatAreaRef"
        class="chat-area"
      >
        <div
          v-for="(msg, i) in messages"
          :key="i"
          :class="['msg-row', msg.role]"
        >
          <div
            v-if="msg.role === 'system'"
            class="msg-system"
          >
            {{ msg.text }}
          </div>
          <template v-else>
            <div v-if="msg.role === 'assistant'" class="msg-avatar ai">
              <el-icon><ChatDotRound /></el-icon>
            </div>
            <div class="bubble" :class="msg.role">
            <div
              v-if="!msg.aborted"
              class="msg-text"
              :class="{ streaming: msg.streaming }"
            >
              {{ msg.text }}
            </div>
            <div v-if="msg.attachments && msg.attachments.length" class="msg-attachments">
              <div v-for="att in msg.attachments" :key="att.id" class="att-item">
                <el-tag size="small" class="att-tag" @click="openAttachment(att)">{{ att.originalFilename || ('附件#' + att.id) }}</el-tag>
                <el-button v-if="att.mediaType==='IMAGE' && !att._url && !att.previewUrl" link size="small" @click="previewAttachment(att)">预览</el-button>
                <img v-if="att.previewUrl || att._url" :src="att.previewUrl || att._url" class="att-img" @click="openAttachment(att)" />
              </div>
            </div>

            <!-- 以下 5 条提示条互不排斥，标志位来自后端 meta / done 事件：
                 lowConfidence=置信度低、needsContext=需补充信息、emergency=有安全风险、
                 degraded=AI 不可用已降级、aborted=用户主动停止生成 -->
            <div
              v-if="msg.lowConfidence"
              class="notice warn"
            >
              我先给个大概判断哈，仅供参考；要是还不行，直接报修就好，别勉强自己弄。
            </div>
            <div
              v-if="msg.needsContext"
              class="notice info"
            >
              请先补充关键信息（设备/现象/影响范围），我再给更准确的判断。
            </div>
            <div
              v-if="msg.emergency"
              class="notice danger"
            >
              检测到可能存在安全风险：请先停止操作并保证人身安全，必要时联系宿管/维修人员。
            </div>
            <div
              v-if="msg.degraded"
              class="notice info"
            >
              实时 AI 生成暂不可用，已自动切换为知识库/本地引导回复。
            </div>
            <div
              v-if="msg.aborted"
              class="notice info"
            >
              已停止生成，本次回答未完整保存，可继续补充信息重新提问。
            </div>

            <!-- 引用来源 / 诊断信息 -->
            <div
              v-if="!msg.aborted && msg.matches && msg.matches.length"
              class="ref-block"
            >
              <div
                class="ref-toggle"
                @click="msg.showRefs = !msg.showRefs"
              >
                <span>参考了 {{ msg.matches.length }} 条知识库内容{{ msg.showRefs ? '（收起）' : '（展开）' }}</span>
                <el-tag
                  v-if="searchModeLabel(msg.searchMode)"
                  size="small"
                  type="success"
                >
                  {{ searchModeLabel(msg.searchMode) }}
                </el-tag>
              </div>
              <div
                v-if="msg.showRefs"
                class="match-list"
              >
                <div
                  v-for="m in msg.matches"
                  :key="m.id"
                  class="match-card"
                >
                  <div class="match-title">
                    {{ m.title }}
                    <el-tag
                      v-if="m.similarity != null"
                      size="small"
                      type="success"
                      class="sim-tag"
                    >
                      相似度 {{ (m.similarity * 100).toFixed(1) }}%
                    </el-tag>
                  </div>
                  <div class="match-a">
                    {{ m.snippet || m.answer || m.question || '暂无摘要' }}
                  </div>
                </div>
              </div>
            </div>

            <!-- 追问建议 -->
            <div
              v-if="!msg.aborted && !msg.closed && msg.suggestions && msg.suggestions.length && msg.done"
              class="suggestions"
            >
              <span class="suggest-label">你可以点选继续：</span>
              <button
                v-for="(s, si) in msg.suggestions"
                :key="si"
                class="suggest-chip"
                type="button"
                @click="chooseSuggestion(s)"
              >
                {{ s }}
              </button>
            </div>

            <!-- 反馈 + 转报修 -->
            <div
              v-if="!msg.aborted && !msg.closed && !msg.triedBefore && msg.done && !msg.feedbackDone"
              class="feedback-area"
            >
              <span>这个回答有帮助吗？</span>
              <el-button
                size="small"
                type="success"
                @click="feedback(msg, true)"
              >
                有帮助
              </el-button>
              <el-button
                size="small"
                type="info"
                @click="feedback(msg, false)"
              >
                没帮助
              </el-button>
              <el-button
                size="small"
                type="warning"
                plain
                @click="goRepair(msg)"
              >
                直接报修
              </el-button>
            </div>
            <div
              v-else-if="msg.feedbackDone && !msg.aborted"
              class="feedback-done"
            >
              已收到你的反馈，谢谢
            </div>
            </div>
            <div v-if="msg.role === 'user'" class="msg-avatar me">我</div>
          </template>
        </div>

        <!-- 等待占位气泡：stage='search' 表示还在检索知识库，收到 meta 事件后切到 'generate' 表示生成中 -->
        <div
          v-if="loading"
          class="msg-row assistant"
        >
          <div class="msg-avatar ai"><el-icon><ChatDotRound /></el-icon></div>
          <div class="bubble assistant typing">
            {{ stage === 'search' ? '正在检索知识库…' : '正在生成回答…' }}
          </div>
        </div>
      </div>

      <div class="composer">
        <div v-if="hotQuestions.length" class="hot-questions">
          <span class="hot-label">大家都在问</span>
          <button
            v-for="(item, i) in hotQuestions"
            :key="i"
            type="button"
            class="hot-chip"
            :disabled="loading"
            @click="ask(item.question)"
          >
            {{ item.question }}
          </button>
        </div>

        <div v-if="pendingAttachments.length" class="pending-attachments">
          <div v-for="att in pendingAttachments" :key="att.id" class="pending-item">
            <img
              v-if="att.previewUrl"
              :src="att.previewUrl"
              class="pending-thumb"
              @click="openAttachment(att)"
            />
            <el-tag
              closable
              size="small"
              @close="removePendingAttachment(att)"
              >{{ att.originalFilename || ('附件#' + att.id) }}</el-tag>
          </div>
        </div>

        <div class="input-area">
          <!-- 隐藏的原生 file input：由“图片”按钮的 pickImage() 以 click() 触发，选完在 onImageSelected 上传 -->
          <input ref="imageInputRef" type="file" accept="image/*" style="display:none" @change="onImageSelected" />
          <el-button
            class="tool-btn"
            :icon="Picture"
            :loading="uploadingImage"
            :disabled="loading"
            @click="pickImage"
          >图片</el-button>
          <el-button
            class="tool-btn"
            :icon="Microphone"
            :type="recording ? 'danger' : 'default'"
            :loading="transcribing"
            :disabled="loading || uploadingImage"
            @click="toggleVoice"
          >{{ recording ? '停止' : (transcribing ? '识别中' : '语音') }}</el-button>
          <el-input
            ref="questionInputRef"
            v-model="question"
            class="composer-input"
            size="large"
            placeholder="例如：洗澡水一会烫一会凉，怎么办"
            maxlength="200"
            :disabled="loading"
            @keyup.enter="ask"
          />
          <el-button
            type="primary"
            size="large"
            class="send-btn"
            :icon="Promotion"
            :loading="loading"
            @click="ask"
          >
            发送
          </el-button>
          <!-- 停止按钮只在实时通道（WS）下出现：SSE 是单向 fetch 流，没有上行通路发 abort，
               abortRequested 防止重复点击；具体原因见 stopGeneration 的说明 -->
          <el-button
            v-if="loading && activeIsWs"
            type="danger"
            plain
            size="large"
            class="stop-btn"
            :disabled="abortRequested"
            @click="stopGeneration"
          >
            {{ abortRequested ? '正在停止...' : '停止' }}
          </el-button>
        </div>
      </div>
    </el-card>
    </main>
  </div>
</template>

<script setup>
/**
 * 自助诊断页（学生端 · 维修助手对话）
 *
 * 页面职责：以多轮对话方式做宿舍设施故障的自助排查——AI 结合知识库流式给出排查建议，
 * 支持图片/语音附件、诊断过程提示、历史会话管理、回答反馈与“一键转报修”接力。
 *
 * 主要功能区：
 *   1. 左侧会话侧栏：新建对话、最近对话列表（重命名 / 置顶 / 归档 / 删除）、窄屏自动折叠
 *   2. 聊天区：气泡消息与流式打字、引用知识库来源（可展开）、追问建议、
 *      提示条（低置信 / 需补充信息 / 紧急风险 / 降级回复 / 已中止）、热点问题
 *   3. 输入区：图片上传、语音录制 + 转写、发送、以及仅在实时通道下的“停止生成”
 *   4. 连接状态徽标：正在连接 / 已连接 / 兼容模式（fallback）
 *
 * 调用的后端接口群：
 *   - 实时通道：WebSocket  `ws(s)://<host>/ws/diagnosis`，子协议 campus-diag.<token>.<指纹>
 *   - SSE 降级通道：POST /api/knowledge/session/stream（fetch 手动带 Authorization / X-Client-Fingerprint）
 *   - 同步兜底：POST /knowledge/session（经 axios，baseURL=/api）
 *   - 会话与消息（../api/knowledge）：listAiConversations、listAiConversationMessages、
 *     patchAiConversation、deleteAiConversation、feedbackAiConversation
 *   - 附件与语音（../api/knowledge）：uploadAiAttachment、deleteAiAttachment、
 *     getAiAttachmentUrl、transcribeAiAudio
 *   - 页面数据：http.get('/knowledge/hot-questions')、http.get('/knowledge/diagnosis/stats')
 *   - 反馈（诊断侧）：WS feedback 上行 / PUT /knowledge/session/{id}/solved
 *   - 转报修：结论写入 sessionStorage('repairHandoff')，URL 只带一次性 nonce 跳 /repair
 */

import { ref, computed, nextTick, onMounted, onBeforeUnmount } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ChatDotRound, DArrowLeft, DArrowRight, Microphone, MoreFilled, Picture, Plus, Promotion, Refresh } from '@element-plus/icons-vue';
import http from '../api/http';
import { listAiConversations, listAiConversationMessages, deleteAiConversation, uploadAiAttachment, patchAiConversation, getAiAttachmentUrl, deleteAiAttachment, transcribeAiAudio, feedbackAiConversation } from '../api/knowledge';
import { getAccessToken, getClientFingerprint } from '../auth/session';

const router = useRouter();
// ------------------------------ 输入框与聊天区状态 ------------------------------
const question = ref('');              // 输入框内容，ask() 成功入队后立即清空
const questionInputRef = ref(null);    // 用于语音转写 / 占位建议后自动聚焦

const loading = ref(false);            // 是否有进行中的问答（控制输入禁用与占位气泡）
const stage = ref('search');           // search=检索知识库中，generate=生成回答中（meta 事件推进）
const chatAreaRef = ref(null);         // 聊天滚动容器，scrollBottom 靠它
const hotQuestions = ref([]);          // 热门问题快捷入口，点击等价于 ask(item.question)
const stats = ref({ total: 0, feedback: 0, solvedRate: 0, aborted: 0 }); // 顶部统计条

// ------------------------------ 侧栏与会话历史 ------------------------------
const historyOpen = ref(false); // 兼容旧逻辑
const historyCollapsed = ref(false);
const historyLoading = ref(false);
const historyList = ref([]);
let sidebarMedia = null;

/** 窄屏默认收起左侧会话栏，避免它挤占聊天区域；用户仍可手动展开。 */
function syncSidebarForViewport(event) {
  if (event.matches) {
    historyCollapsed.value = true;
  }
}

// ------------------------------ 图片 / 附件状态 ------------------------------
const imageInputRef = ref(null);
const uploadingImage = ref(false);
const pendingAttachmentIds = ref([]);   // 随下一条消息一起提交的附件 id 列表
const pendingAttachments = ref([]);     // 与上面一一对应的展示信息（文件名 / 类型 / 预览地址）
// 本地图片预览用的 object URL，组件卸载时统一释放，避免内存泄漏
const objectUrls = new Set();
/** 为本地 File 生成预览地址并登记，卸载时批量 revoke */
function makePreviewUrl(file) {
  if (!file || typeof URL === 'undefined' || !URL.createObjectURL) return '';
  const url = URL.createObjectURL(file);
  objectUrls.add(url);
  return url;
}
/** 释放单个预览地址（删除附件、发送后清理时调用），未登记过的直接忽略 */
function revokePreviewUrl(url) {
  if (!url || !objectUrls.has(url)) return;
  try { URL.revokeObjectURL(url); } catch (_) {}
  objectUrls.delete(url);
}

// ------------------------------ 语音录制状态 ------------------------------
const recording = ref(false);
const transcribing = ref(false);
let mediaRecorder = null;
let voiceChunks = [];
let voiceStream = null;
let voiceTimer = null;

const VOICE_MAX_MS = 60000; // 单次录音上限 60 秒，到点自动停止并转写

/** 停止并释放麦克风轨道（录音结束 / 出错 / 卸载时都必须调用，否则红点不会消失） */
function stopVoiceStream() {
  try { voiceStream?.getTracks().forEach(t => t.stop()); } catch (_) {}
  voiceStream = null;
}

/** 清掉 60 秒自动停止的定时器 */
function clearVoiceTimer() {
  if (voiceTimer) { clearTimeout(voiceTimer); voiceTimer = null; }
}

/** 按浏览器支持度挑一个 MediaRecorder 可用的音频 MIME，全不支持则返回空串走默认 */
function pickAudioMime() {
  if (typeof MediaRecorder === 'undefined' || !MediaRecorder.isTypeSupported) return '';
  const candidates = ['audio/webm;codecs=opus', 'audio/webm', 'audio/mp4', 'audio/ogg;codecs=opus'];
  return candidates.find(t => MediaRecorder.isTypeSupported(t)) || '';
}

/** 由 MIME 推导落盘扩展名，转写接口按扩展名识别格式 */
function extForMime(mime) {
  const m = (mime || '').toLowerCase();
  if (m.includes('mp4')) return 'm4a';
  if (m.includes('ogg')) return 'ogg';
  return 'webm';
}

/**
 * 语音录制总开关（录音 / 停止 二合一）。
 * 录音中：清定时器 → mediaRecorder.stop()，后续逻辑全在 onstop 里。
 * 未录音：申请麦克风 → 建 MediaRecorder → 挂 dataavailable/error/stop 回调 → 开始录音并起 60s 定时器。
 * onstop 时把分片合成 Blob 打包成 File，调 transcribeAiAudio 转写：
 *   成功 → 文本追加进输入框让用户确认后再发；
 *   失败但后端返回了 attachmentId → 音频留作待发附件，并提示重录/打字。
 */
async function toggleVoice() {
  if (recording.value) {
    clearVoiceTimer();
    try { mediaRecorder?.stop(); } catch (_) {}
    return;
  }
  if (transcribing.value) return;
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
    ElMessage.warning('当前浏览器不支持录音，直接用文字描述也可以');
    return;
  }
  try {
    const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
    voiceStream = stream;
    voiceChunks = [];
    const mime = pickAudioMime();
    mediaRecorder = mime ? new MediaRecorder(stream, { mimeType: mime }) : new MediaRecorder(stream);
    mediaRecorder.ondataavailable = (e) => { if (e.data && e.data.size > 0) voiceChunks.push(e.data); };
    mediaRecorder.onerror = () => {
      recording.value = false;
      clearVoiceTimer();
      stopVoiceStream();
      ElMessage.warning('录音出错了，可以再试一次或用文字描述');
    };
    mediaRecorder.onstop = async () => {
      recording.value = false;
      clearVoiceTimer();
      stopVoiceStream();
      const type = mediaRecorder?.mimeType || mime || 'audio/webm';
      const blob = new Blob(voiceChunks, { type });
      voiceChunks = [];
      if (!blob.size) return;
      const file = new File([blob], `voice-${Date.now()}.${extForMime(type)}`, { type });
      transcribing.value = true;
      try {
        const res = await transcribeAiAudio(file);
        const data = res?.data || {};
        if (data.text) {
          const text = String(data.text).trim();
          question.value = question.value ? (question.value.trim() + ' ' + text) : text;
          nextTick(() => questionInputRef.value?.focus?.());
          ElMessage.success('语音已转成文字，确认没问题再发送');
        } else {
          // 转写失败时才把音频留作附件，并提示用户重录或打字
          if (data.attachmentId) {
            pendingAttachmentIds.value.push(data.attachmentId);
            pendingAttachments.value.push({ id: data.attachmentId, originalFilename: data.filename || file.name, mediaType: 'AUDIO' });
          }
          ElMessage.info(data.message || '没太听清，麻烦再说一次，或者直接打字');
        }
      } catch (err) {
        ElMessage.warning(err?.response?.data?.msg || err?.message || '语音转写失败，可以再试一次或直接打字');
      } finally {
        transcribing.value = false;
      }
    };
    mediaRecorder.start();
    recording.value = true;
    ElMessage.info('正在录音，再次点击结束；最多录 60 秒');
    voiceTimer = setTimeout(() => {
      if (recording.value) {
        ElMessage.info('已录满 60 秒，正在转写，可以稍等或直接打字补充');
        try { mediaRecorder?.stop(); } catch (_) {}
      }
    }, VOICE_MAX_MS);
  } catch (e) {
    recording.value = false;
    clearVoiceTimer();
    stopVoiceStream();
    ElMessage.warning('没能打开麦克风，检查一下是否授权，或直接用文字描述');
  }
}

/** “其他，请直接描述”这类占位选项不发送，改为聚焦输入框让用户补充。 */
function isPlaceholderSuggestion(text) {
  const t = String(text || '').trim();
  if (!t) return false;
  if (t.includes('直接描述')) return true;
  if (t === '其他处理' || t === '其他问题' || t === '其他情况') return true;
  return /^其他/.test(t) && /(补充|描述)/.test(t);
}

/** 点选追问建议：占位类建议不发送（改为聚焦输入框），其余直接当作问题发送 */
function chooseSuggestion(text) {
  if (isPlaceholderSuggestion(text)) {
    nextTick(() => questionInputRef.value?.focus?.());
    ElMessage.info('直接说说具体现象就行，我来帮你判断');
    return;
  }
  ask(text);
}

/** 触发隐藏的 <input type="file">，实际选文件由 onImageSelected 处理 */
function pickImage() {
  imageInputRef.value?.click();
}

/**
 * 从待发列表里移除一个附件（模板上 tag 的关闭按钮）：
 * 本地同步移除 id 与展示信息 → 释放预览 URL → 调 deleteAiAttachment 通知后端清理，
 * 后端删除失败也不影响本地移除（静默忽略）。
 */
async function removePendingAttachment(att) {
  if (!att?.id) return;
  revokePreviewUrl(att.previewUrl);
  pendingAttachmentIds.value = pendingAttachmentIds.value.filter(id => id !== att.id);
  pendingAttachments.value = pendingAttachments.value.filter(x => x.id !== att.id);
  try { await deleteAiAttachment(att.id); } catch (_) {}
}

/** 懒加载附件缩略图：历史消息只有附件 id，向后台换取 MinIO 临时 URL 后缓存在 att._url。 */
async function previewAttachment(att) {
  if (!att?.id) return;
  if (att.previewUrl || att._url) return;
  try {
    const res = await getAiAttachmentUrl(att.id);
    const url = res?.data?.url;
    if (url) att._url = url;
  } catch (e) {
    ElMessage.warning('\u65e0\u6cd5\u83b7\u53d6\u9884\u89c8\u5730\u5740\uff0c\u8bf7\u68c0\u67e5 MinIO \u914d\u7f6e');
  }
}
/** 点击附件打开原图/原音频：本地预览优先，历史附件按需向后端换取 URL 后新窗口打开。 */
async function openAttachment(att) {
  if (!att?.id) return;
  if (att.previewUrl) { window.open(att.previewUrl, '_blank'); return; }
  try {
    const res = await getAiAttachmentUrl(att.id);
    const url = res?.data?.url;
    if (url) window.open(url, '_blank');
  } catch (e) {
    ElMessage.warning('\u65e0\u6cd5\u83b7\u53d6\u9644\u4ef6\u5730\u5740\uff0c\u8bf7\u68c0\u67e5 MinIO \u914d\u7f6e');
  }
}
/** 图片选择后上传附件：成功后记入待发列表并生成预览；输入框为空时自动补一句引导语。 */
async function onImageSelected(e) {
  const file = e?.target?.files?.[0];
  if (!file) return;
  uploadingImage.value = true;
  try {
    const res = await uploadAiAttachment(file);
    const data = res?.data || {};
    if (data.id) {
      pendingAttachmentIds.value.push(data.id);
      pendingAttachments.value.push({
        id: data.id,
        originalFilename: data.originalFilename || file.name,
        mediaType: data.mediaType || 'IMAGE',
        previewUrl: (data.mediaType || 'IMAGE') === 'IMAGE' ? makePreviewUrl(file) : ''
      });
    }
    ElMessage.success('图片已上传，发送后会结合图片分析');
    if (!question.value) {
      question.value = `[图片:${data.originalFilename || file.name}] 请结合图片内容帮我排查`;
    }
  } catch (err) {
    ElMessage.warning(err?.response?.data?.msg || err?.message || '图片上传失败，请检查 MinIO 配置');
  } finally {
    uploadingImage.value = false;
    if (e?.target) e.target.value = '';
  }
}



/** 加载当前用户的 AI 会话历史列表。 */
async function loadHistory() {
  historyLoading.value = true;
  try {
    const res = await listAiConversations();
    historyList.value = res?.data || [];
  } catch (e) {
    ElMessage.warning('加载历史会话失败');
  } finally {
    historyLoading.value = false;
  }
}
/** 打开历史会话面板并刷新列表。 */
async function openHistory() {
  historyOpen.value = true;
  await loadHistory();
}
/** 会话卡片更多操作分发：重命名/置顶/归档/删除。 */
async function handleHistoryCommand(command, conversation) {
  if (command === 'rename') return renameConversation(conversation);
  if (command === 'pin') return togglePin(conversation);
  if (command === 'archive') return toggleArchive(conversation);
  if (command === 'delete') return removeConversation(conversation);
}

/** 时间显示格式化，非法时间原样返回。 */
function formatTime(v) {
  if (!v) return '';
  const d = new Date(v);
  if (Number.isNaN(d.getTime())) return String(v);
  return d.toLocaleString();
}

/** 新建会话：换新 conversationId、清空消息为欢迎语并关闭历史面板。 */
function startNewConversation() {
  conversationId.value = makeConversationId();
  messages.value = [{ role: 'system', text: '新会话已创建，请描述你遇到的设备问题。' }];
  historyOpen.value = false;
}

/** 重命名历史会话（输入新标题后 PATCH 后端）。 */
async function renameConversation(c) {
  if (!c?.id) return;
  try {
    const r = await ElMessageBox.prompt('请输入新的会话名称', '重命名会话', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      inputValue: c.title || '',
      inputPlaceholder: '例如：宿舍热水忽冷忽热排查'
    });
    const title = (r?.value || '').trim();
    if (!title) return;
    await patchAiConversation(c.id, { title });
    c.title = title;
    ElMessage.success('已重命名');
  } catch (_) {}
}
/** 切换会话置顶状态。 */
async function togglePin(c) {
  if (!c?.id) return;
  try {
    const next = !c.pinned;
    await patchAiConversation(c.id, { pinned: next });
    c.pinned = next;
    ElMessage.success(next ? '已置顶' : '已取消置顶');
  } catch (e) {
    ElMessage.warning('操作失败');
  }
}
/** 切换会话归档状态。 */
async function toggleArchive(c) {
  if (!c?.id) return;
  try {
    const next = !c.archived;
    await patchAiConversation(c.id, { archived: next });
    c.archived = next;
    ElMessage.success(next ? '已归档' : '已取消归档');
  } catch (e) {
    ElMessage.warning('操作失败');
  }
}
/** 删除历史会话并从列表移除。 */
async function removeConversation(c) {
  if (!c?.id) return;
  try {
    await deleteAiConversation(c.id);
    historyList.value = historyList.value.filter(x => x.id !== c.id);
    ElMessage.success('会话已删除');
  } catch (e) {
    ElMessage.warning('删除失败');
  }
}
/** 打开一条历史会话：拉取消息并还原为页面消息结构（含引用/反馈/诊断模式/报修接力字段）。 */
async function loadConversation(c) {
  if (!c?.id) return;
  historyLoading.value = true;
  try {
    const res = await listAiConversationMessages(c.id);
    const rows = res?.data || [];
    // 恢复历史会话时使用原 conversation_key，保证后续追问落在同一会话
    conversationId.value = c.conversationKey || c.conversation_key || conversationId.value;
    messages.value = [{ role: 'system', text: '已加载历史会话，可以继续追问。' }];
    for (const m of rows) {
      if (m.role === 'USER') {
        messages.value.push({ role: 'user', text: m.content || '', attachments: m.attachments || [] });
      } else if (m.role === 'ASSISTANT') {
        let structured = null;
        try { structured = m.structuredData ? JSON.parse(m.structuredData) : null; } catch (_) {}
        let citations = [];
        try { citations = m.citations ? JSON.parse(m.citations) : []; } catch (_) {}
        messages.value.push({
          role: 'assistant',
          text: m.content || (m.status === 'ABORTED' ? '（已中止）' : ''),
          done: m.status === 'COMPLETED',
          aborted: m.status === 'ABORTED',
          searchMode: structured?.searchMode || '',
          matches: Array.isArray(citations) ? citations : [],
          showRefs: false,
          feedback: null,
          conversationId: conversationId.value,
          aiConversationId: c.id,
          aiMessageId: m.id,
          sessionId: m.diagnosisSessionId || m.diagnosis_session_id || null,
          diagnosisMode: structured?.diagnosisMode || null,
          confidenceLevel: structured?.confidenceLevel || null,
          confidenceScore: structured?.confidenceScore ?? null,
          nextAction: structured?.nextAction || null,
          pendingQuestion: structured?.pendingQuestion || null,
          emergencyLevel: structured?.emergencyLevel || null,
          matchedKbId: structured?.matchedKbId || null,
          categoryId: structured?.categoryId || null,
          attemptedSteps: structured?.attemptedSteps || [],
          lowConfidence: structured?.confidenceLevel === 'LOW',
          emergency: !!structured?.emergency,
          closed: !!structured?.closed,
          attachments: m.attachments || []
        });
      }
    }
    // 历史消息里没有图片地址，按需从后端换取 MinIO URL 显示缩略图
    for (const msg of messages.value) {
      for (const att of (msg.attachments || [])) {
        if (att.mediaType === 'IMAGE' && !att._url && !att.previewUrl) previewAttachment(att);
      }
    }
    historyOpen.value = false;
    scrollBottom();
  } catch (e) {
    ElMessage.warning('加载失败');
  } finally {
    historyLoading.value = false;
  }
}

const ws = ref(null);
const wsStatus = ref('connecting'); // connecting | connected | fallback
const wsRetries = ref(0);
const conversationId = ref('');
let reconnectTimer = null;
let heartbeatTimer = null; // 心跳发送定时器（每 20s 发一次 ping）
let pongTimer = null;      // 发出 ping 后等 pong 的超时定时器（8s 收不到就判定假死）
let activeMsg = null;
let doneResolve = null;
let doneReject = null;
let feedbackResolve = null;
let intentionalClose = false;
// 停止按钮只在 WS 通道显示：SSE 是 fetch 流，发上行 abort 没有对应通路
const activeIsWs = ref(false);
const abortRequested = ref(false);
let abortTimer = null;

const connText = computed(() => ({
  connecting: '正在连接实时通道…',
  connected: '实时通道已连接',
  fallback: '实时通道不可用 · 兼容模式'
}[wsStatus.value]));

const messages = ref([
  { role: 'system', text: '您好！我是维修小助手，只解答宿舍设施维修问题。请描述您遇到的情况，我会实时分析并给出建议。' }
]);

/** 滚动聊天区到底部（等 DOM 更新后执行）。 */
function scrollBottom() {
  nextTick(() => {
    if (chatAreaRef.value) {
      chatAreaRef.value.scrollTop = chatAreaRef.value.scrollHeight;
    }
  });
}

/** 把后端检索模式枚举转成中文展示标签。 */
function searchModeLabel(mode) {
  const m = String(mode || '').trim().toUpperCase();
  if (!m) {return '';}
  if (m === 'EMPTY') {return '未命中检索';}
  if (m === 'IMAGE') {return '图片识别';}
  if (m === 'LIKE' || m === 'KEYWORD') {return '关键词检索';}
  if (m.startsWith('HYBRID')) {return '混合检索';}
  if (m.startsWith('VECTOR') || m.startsWith('CHROMA')) {return '向量检索';}
  return '';
}

/** 局域网 HTTP 不是安全上下文时 crypto.randomUUID 可能不可用，必须有 fallback */
function makeConversationId() {
  return globalThis.crypto?.randomUUID?.()
    || `conv-${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

/** 把字符串转成 WebSocket 子协议允许的 base64url（不含逗号、点、空格） */
function b64url(value) {
  const bytes = new TextEncoder().encode(value || '');
  let binary = '';
  bytes.forEach((b) => { binary += String.fromCharCode(b); });
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** 组装握手子协议：campus-diag.<base64url(token)>.<base64url(客户端指纹)>，后端握手拦截器校验登录态。 */
function buildWsProtocol() {
  return `campus-diag.${b64url(getAccessToken())}.${b64url(getClientFingerprint())}`;
}

/** 清掉心跳/超时定时器：断线、重连、卸载时都要调用，避免残留定时器操作旧连接 */
function stopHeartbeat() {
  if (heartbeatTimer) { clearInterval(heartbeatTimer); heartbeatTimer = null; }
  if (pongTimer) { clearTimeout(pongTimer); pongTimer = null; }
}

/** 连接建立后启动心跳：每 20s 发 ping；8s 内没收到 pong 视为假死，主动断开交给 onclose 重连 */
function startHeartbeat(socket) {
  stopHeartbeat();
  heartbeatTimer = setInterval(() => {
    if (socket !== ws.value || socket.readyState !== WebSocket.OPEN) {return;}
    socket.send(JSON.stringify({ type: 'ping' }));
    // 上一次 ping 还在等 pong 就不重复起计时器
    if (!pongTimer) {
      pongTimer = setTimeout(() => {
        if (socket === ws.value) {socket.close();}
      }, 8000);
    }
  }, 20000);
}

/** 建立/重建 WebSocket：握手携带 JWT+指纹子协议；已连接/连接中直接复用，断开后由 onclose 触发指数退避重连。 */
function connectWebSocket() {
  const token = getAccessToken();
  if (!token) {
    wsStatus.value = 'fallback';
    return;
  }
  if (reconnectTimer) { clearTimeout(reconnectTimer); reconnectTimer = null; }
  // 重复连接保护：已有连接在连接中/已连接时直接复用，不再新建
  if (ws.value && (ws.value.readyState === WebSocket.CONNECTING || ws.value.readyState === WebSocket.OPEN)) {return;}
  stopHeartbeat();
  const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
  const socket = new WebSocket(`${scheme}://${location.host}/ws/diagnosis`, [buildWsProtocol()]);
  ws.value = socket;

  socket.onopen = () => {
    if (socket !== ws.value) { socket.close(); return; } // 已被更新的连接取代
    wsStatus.value = 'connected';
    wsRetries.value = 0;
    startHeartbeat(socket);
  };

  socket.onmessage = (event) => {
    let envelope;
    try {
      envelope = JSON.parse(event.data);
    } catch {
      return;
    }
    // pong 只确认心跳，不进业务事件分发
    if (envelope.type === 'pong') {
      if (pongTimer) { clearTimeout(pongTimer); pongTimer = null; }
      return;
    }
    handleWsEvent(envelope.type, envelope.data || {});
  };

  const dropped = () => {
    if (socket !== ws.value) {return;} // 旧连接迟到的 onclose 不处理，防止重复重连
    stopHeartbeat();
    ws.value = null;
    if (intentionalClose) {return;}
    if (doneResolve) {
      doneReject?.(new Error('实时连接中断'));
      clearPending();
    }
    wsStatus.value = 'fallback';
    // 指数退避重连：1s → 2s → 4s → 8s → 16s，最长 30s；期间问答自动走 SSE 兜底
    const delay = Math.min(30000, 1000 * 2 ** wsRetries.value);
    wsRetries.value = Math.min(wsRetries.value + 1, 10);
    if (reconnectTimer) { clearTimeout(reconnectTimer); }
    reconnectTimer = setTimeout(() => { reconnectTimer = null; connectWebSocket(); }, delay);
  };
  // onerror 后面一定还会触发 onclose，重连逻辑只放在 onclose，避免重复连接
  socket.onerror = () => {
    if (socket === ws.value) { wsStatus.value = 'fallback'; }
  };
  socket.onclose = dropped;
}

/** 清空当前问答的 done Promise 引用，避免后续事件误触发上一轮回调。 */
function clearPending() {
  doneResolve = null;
  doneReject = null;
}

/** 实时通道是否就绪：状态已连接且底层 socket 处于 OPEN。 */
function isWsReady() {
  return wsStatus.value === 'connected' && ws.value?.readyState === WebSocket.OPEN;
}

/** 统一处理下行事件：WS 与 SSE 共用同一套 UI 更新逻辑 */
function handleEvent(type, data, msg) {
  if (type === 'meta') {
    msg.sessionId = data.sessionId;
    msg.searchMode = data.searchMode;
    msg.matches = data.matches || [];
    msg.lowConfidence = !!data.lowConfidence;
    // triedBefore / contextFollowUp 都是真实多轮，不能再显示"没有上下文"的误导提示
    msg.needsContext = !!data.needsContext && !data.triedBefore && !data.contextFollowUp;
    msg.triedBefore = !!data.triedBefore;
    msg.contextFollowUp = !!data.contextFollowUp;
    msg.emergency = !!data.emergency;
    msg.closed = !!data.closed;
    msg.diagnosisMode = data.diagnosisMode || msg.diagnosisMode || '';
    msg.confidenceLevel = data.confidenceLevel || msg.confidenceLevel || '';
    msg.confidenceScore = data.confidenceScore ?? msg.confidenceScore ?? null;
    msg.nextAction = data.nextAction || msg.nextAction || '';
    msg.pendingQuestion = data.pendingQuestion || '';
    msg.aiConversationId = data.aiConversationId || msg.aiConversationId || null;
    if (!data.emergency && !data.closed && !data.offTopic && !data.needsContext && !data.triedBefore && !data.contextFollowUp) {stage.value = 'generate';}
    msg.streaming = true;
  } else if (type === 'delta') {
    msg.text += data.text || '';
    scrollBottom();
  } else if (type === 'done') {
    msg.text = data.answer || msg.text;
    msg.degraded = !!data.degraded;
    msg.closed = !!data.closed;
    msg.searchMode = data.searchMode || msg.searchMode || '';
    msg.suggestions = data.suggestions || [];
    // 报修接力字段
    msg.categoryId = data.categoryId || null;
    msg.emergencyLevel = data.emergencyLevel || 'NORMAL';
    msg.matchedKbId = data.matchedKbId || null;
    msg.attemptedSteps = data.attemptedSteps || [];
    msg.diagnosisSessionId = data.diagnosisSessionId || data.sessionId || null;
    msg.conversationId = data.conversationId || conversationId.value;
    msg.aiConversationId = data.aiConversationId || msg.aiConversationId || null;
    msg.aiMessageId = data.aiMessageId || null;
    if (!msg.aiConversationId || !msg.aiMessageId) {
      ElMessage.warning('本次问答未能保存到历史记录，请稍后重试');
    }
    // Phase 4 混合式诊断字段（兼容旧后端：缺失时保留 meta/默认值）
    msg.diagnosisMode = data.diagnosisMode || msg.diagnosisMode || '';
    msg.confidenceLevel = data.confidenceLevel || msg.confidenceLevel || '';
    msg.confidenceScore = data.confidenceScore ?? msg.confidenceScore ?? null;
    msg.nextAction = data.nextAction || msg.nextAction || '';
    msg.pendingQuestion = data.pendingQuestion || '';
    finishMessage(msg);
  } else if (type === 'aborted') {
    // 用户主动中止：半截答案不保留，不回填；done=true 只为阻止重发，
    // 反馈/追问/报修接力全部由 msg.aborted 在模板里屏蔽
    msg.aborted = true;
    msg.text = '';
    msg.streaming = false;
    msg.matches = [];
    msg.suggestions = [];
    msg.done = true;
    if (abortTimer) {
      clearTimeout(abortTimer);
      abortTimer = null;
    }
    scrollBottom();
  }
}

/** 分发 WS 下行事件：feedback_ack 单独走反馈 Promise；meta/delta/done/aborted 驱动 UI；error 让等待中的 ask 失败。 */
function handleWsEvent(type, data) {
  if (type === 'feedback_ack') {
    feedbackResolve?.(data);
    feedbackResolve = null;
    return;
  }
  const msg = activeMsg;
  if (!msg) {return;}
  if (type === 'meta' || type === 'delta' || type === 'done' || type === 'aborted') {
    handleEvent(type, data, msg);
  }
  if (type === 'done' || type === 'aborted') {
    doneResolve?.();
    clearPending();
    activeMsg = null;
  } else if (type === 'error') {
    doneReject?.(new Error(data.message || '实时生成失败'));
    clearPending();
  }
}

/** 页面挂载：初始化响应式侧栏、生成本次会话 ID、建立实时通道并加载历史会话/热点/统计。 */
onMounted(async () => {
  sidebarMedia = window.matchMedia('(max-width: 960px)');
  syncSidebarForViewport(sidebarMedia);
  sidebarMedia.addEventListener?.('change', syncSidebarForViewport);
  conversationId.value = makeConversationId();
  connectWebSocket();
  loadHistory();
  try {
    const [hot, st] = await Promise.all([
      http.get('/knowledge/hot-questions'),
      http.get('/knowledge/diagnosis/stats')
    ]);
    if (hot.data?.code === 200) {hotQuestions.value = hot.data.data || [];}
    if (st.data?.code === 200) {stats.value = st.data.data || stats.value;}
  } catch {
    // 统计与热问失败不影响主流程
  }
});

/** 页面卸载清理：标记主动关闭，清心跳/重连/中止定时器，关闭 WS，停止录音并释放麦克风与图片预览 URL。 */
onBeforeUnmount(() => {
  intentionalClose = true;
  sidebarMedia?.removeEventListener?.('change', syncSidebarForViewport);
  sidebarMedia = null;
  stopHeartbeat();
  if (reconnectTimer) {clearTimeout(reconnectTimer); reconnectTimer = null;}
  if (abortTimer) {clearTimeout(abortTimer);}
  if (ws.value) {ws.value.close();}
  ws.value = null;
  clearVoiceTimer();
  if (recording.value) {
    try { mediaRecorder?.stop(); } catch (_) {}
  }
  stopVoiceStream();
  objectUrls.forEach((url) => { try { URL.revokeObjectURL(url); } catch (_) {} });
  objectUrls.clear();
});

/** 提问入口：WS 优先；连不上直接 SSE；连上但 done 前断链用 SSE 重发一次 */
async function ask(text) {
  const q = (typeof text === 'string' ? text : question.value).trim();
  if (!q || loading.value) {return;}
  const attachmentIds = pendingAttachmentIds.value.length ? [...pendingAttachmentIds.value] : null;
  // 把待发送附件随用户消息一起存下来，气泡里才能显示图片缩略图
  const sentAttachments = pendingAttachments.value.map(att => ({ ...att }));
  // 气泡里不显示 [图片:xxx] 这种占位文字，图片本身已经能看到了
  const displayText = q.replace(/\[图片:[^\]]*\]/g, '').replace(/\[语音:[^\]]*\]/g, '').trim()
    || (sentAttachments.length ? '请结合图片内容帮我排查' : q);

  messages.value.push({ role: 'user', text: displayText, attachments: sentAttachments });
  question.value = '';
  pendingAttachmentIds.value = [];
  pendingAttachments.value = [];
  loading.value = true;
  stage.value = 'search';
  activeIsWs.value = false;
  abortRequested.value = false;
  if (abortTimer) {
    clearTimeout(abortTimer);
    abortTimer = null;
  }
  scrollBottom();

  const msg = {
    role: 'assistant',
    aborted: false,
    question: q,
    text: '',
    streaming: false,
    done: false,
    feedbackDone: false,
    searchMode: '',
    matches: [],
    suggestions: [],
    showRefs: false,
    lowConfidence: false,
    needsContext: false,
    triedBefore: false,
    contextFollowUp: false,
    emergency: false,
    closed: false,
    degraded: false,
    categoryId: null,
    emergencyLevel: 'NORMAL',
    matchedKbId: null,
    attemptedSteps: [],
    diagnosisSessionId: null,
    conversationId: conversationId.value,
    diagnosisMode: '',
    confidenceLevel: '',
    confidenceScore: null,
    nextAction: '',
    pendingQuestion: '',
    aiConversationId: null,
    aiMessageId: null
  };
  messages.value.push(msg);
  activeMsg = msg;

  let usedWs = false;
  try {
    if (isWsReady()) {
      usedWs = true;
      activeIsWs.value = true;
      const done = new Promise((resolve, reject) => {
        doneResolve = resolve;
        doneReject = reject;
      });
      const payload = {
        type: 'ask',
        question: q,
        conversationId: conversationId.value
      };
      if (attachmentIds) payload.attachmentIds = attachmentIds;
      ws.value.send(JSON.stringify(payload));
      await done;
    } else {
      activeIsWs.value = false;
      await streamAsk(q, msg, attachmentIds);
    }
  } catch (e) {
    if (usedWs && !msg.done && !msg.aborted) {
      // WS 已连上但 done 前断开：同一问题用 SSE 重发一次，清空已收到的半截文本
      msg.text = '';
      msg.streaming = false;
      msg.matches = [];
      try {
        await streamAsk(q, msg, attachmentIds);
      } catch {
        fallbackSync(q, msg, attachmentIds);
      }
    } else if (!usedWs) {
      fallbackSync(q, msg, attachmentIds);
    }
  } finally {
    loading.value = false;
    msg.streaming = false;
    if (abortTimer) {
      clearTimeout(abortTimer);
      abortTimer = null;
    }
    if (activeMsg === msg) {activeMsg = null;}
    activeIsWs.value = false;
    clearPending();
    scrollBottom();
  }
}

/** 用户点"停止生成"：WS 上行 abort，后端断上游 SSE 并发 aborted 事件 */
function stopGeneration() {
  if (!activeMsg || abortRequested.value || !isWsReady()) {return;}
  abortRequested.value = true;
  const target = activeMsg;
  ws.value.send(JSON.stringify({
    type: 'abort',
    conversationId: conversationId.value
  }));
  // 服务端 aborted 丢失时本地兜底收尾，避免 loading 卡死。
  // 这里 resolve 而不是 reject，防止被 ask 的 catch 当成断链去重发 SSE。
  abortTimer = setTimeout(() => {
    if (activeMsg !== target || target.aborted) {return;}
    handleEvent('aborted', {}, target);
    doneResolve?.();
    clearPending();
    activeMsg = null;
  }, 3000);
}

/** fetch + ReadableStream 读取 SSE（降级通道），解析 event: / data: 块 */
async function streamAsk(q, msg, attachmentIds = null) {
  const body = { question: q, conversationId: conversationId.value };
  if (attachmentIds && attachmentIds.length) body.attachmentIds = attachmentIds;
  const resp = await fetch('/api/knowledge/session/stream', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      Authorization: `Bearer ${getAccessToken()}`,
      'X-Client-Fingerprint': getClientFingerprint()
    },
    body: JSON.stringify(body)
  });
  if (!resp.ok || !resp.body) {throw new Error('流式接口不可用');}

  const reader = resp.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let finished = false;
  let aborted = false;

  const consume = (block) => {
    let event = 'message';
    const dataLines = [];
    for (const line of block.split('\n')) {
      if (line.startsWith('event:')) {event = line.slice(6).trim();}
      else if (line.startsWith('data:')) {dataLines.push(line.slice(5).trim());}
    }
    if (!dataLines.length) {return;}
    let payload;
    try {
      payload = JSON.parse(dataLines.join('\n'));
    } catch {
      return;
    }
    handleEvent(event, payload, msg);
    if (event === 'done' || event === 'aborted') {finished = true;}
    if (event === 'aborted') {aborted = true;}
    if (event === 'error') {throw new Error(payload.message || '流式生成失败');}
  };

  while (!aborted) {
    const { done, value } = await reader.read();
    if (done) {break;}
    buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n');
    let idx;
    while ((idx = buffer.indexOf('\n\n')) >= 0) {
      consume(buffer.slice(0, idx));
      buffer = buffer.slice(idx + 2);
    }
  }
  if (buffer.trim()) {consume(buffer);}
  if (!finished) {throw new Error('流式连接提前结束');}
}

/** SSE 也不通时的最后降级：同步问答 */
function fallbackSync(q, msg, attachmentIds = null) {
  msg.text = '';
  msg.degraded = true;
  const body = { question: q, conversationId: conversationId.value };
  if (attachmentIds && attachmentIds.length) body.attachmentIds = attachmentIds;
  http.post('/knowledge/session', body)
    .then((resp) => {
      if (resp.data?.code !== 200) {throw new Error(resp.data?.message || '提问失败');}
      const data = resp.data.data;
      msg.text = data.answer || '';
      msg.searchMode = data.searchMode || msg.searchMode || '';
      msg.matches = data.matches || [];
      msg.sessionId = data.sessionId;
      msg.categoryId = data.categoryId || null;
      msg.emergencyLevel = data.emergencyLevel || 'NORMAL';
      msg.diagnosisSessionId = data.sessionId;
      msg.conversationId = conversationId.value;
      msg.diagnosisMode = data.diagnosisMode || msg.diagnosisMode || '';
      msg.confidenceLevel = data.confidenceLevel || msg.confidenceLevel || '';
      msg.confidenceScore = data.confidenceScore ?? msg.confidenceScore ?? null;
      msg.nextAction = data.nextAction || msg.nextAction || '';
      msg.pendingQuestion = data.pendingQuestion || '';
    })
    .catch(() => {
      msg.text = '服务暂时不可用，请稍后再试，或直接提交报修工单。';
      msg.sessionId = null;
    })
    .finally(() => finishMessage(msg));
}

/** 收尾助手消息：停止流式动画、标记 done 并滚到底部。 */
function finishMessage(msg) {
  msg.streaming = false;
  msg.done = true;
  scrollBottom();
}

/** 反馈：WS 通道走上行 feedback 消息并等 ack；降级时走 HTTP */
async function feedback(msg, solved) {
  if (!msg.sessionId) {
    ElMessage.warning('请先输入问题');
    return;
  }
  let reason = '';
  if (!solved) {
    try {
      const r = await ElMessageBox.prompt('请补充说明不满意的原因（可选）', '反馈原因', {
        confirmButtonText: '确定',
        cancelButtonText: '取消',
        inputPlaceholder: '例如：回答不准确 / 步骤不清楚 / 不相关',
        distinguishCancelAndClose: true
      });
      reason = (r?.value || '').trim();
    } catch (e) {
      if (e === 'close') return;
      reason = '';
    }
  }
  let diagnosisFeedbackSaved = false;
  try {
    if (isWsReady()) {
      const ack = new Promise((resolve) => {
        feedbackResolve = resolve;
      });
      ws.value.send(JSON.stringify({
        type: 'feedback',
        sessionId: msg.sessionId,
        solved
      }));
      const timeout = new Promise((resolve) => setTimeout(() => resolve(null), 4000));
      const result = await Promise.race([ack, timeout]);
      feedbackResolve = null;
      if (!result || result.ok === false) {throw new Error('ack failed');}
    } else {
      await http.put(`/knowledge/session/${msg.sessionId}/solved`, null, { params: { solved } });
    }
    diagnosisFeedbackSaved = true;
    if (!msg.aiConversationId || !msg.aiMessageId) {
      throw new Error('当前问答尚未保存，无法提交会话反馈');
    }
    await feedbackAiConversation(msg.aiConversationId, {
      messageId: msg.aiMessageId,
      rating: solved ? 'UP' : 'DOWN',
      reason: solved ? 'SOLVED' : (reason || 'UNSOLVED'),
      comment: reason || null
    });
    msg.feedbackDone = true;
    messages.value.push({
      role: 'system',
      text: solved
        ? '感谢反馈，我们会继续优化'
        : '感谢反馈，已记录你的原因'
    });
    scrollBottom();
  } catch (e) {
    ElMessage.error(diagnosisFeedbackSaved
      ? '诊断反馈已记录，但会话反馈未保存，请重试'
      : (e?.message || '反馈提交失败'));
  }
}

/** 转报修：把诊断结论放进 sessionStorage，URL 只带一次性 nonce */
function goRepair(msg) {
  const nonce = `handoff-${Date.now()}-${Math.random().toString(36).slice(2)}`;
  sessionStorage.setItem('repairHandoff', JSON.stringify({
    question: msg.question,
    answer: msg.text,
    categoryId: msg.categoryId,
    emergencyLevel: msg.emergencyLevel,
    matchedKbId: msg.matchedKbId,
    attemptedSteps: msg.attemptedSteps || [],
    diagnosisSessionId: msg.diagnosisSessionId,
    conversationId: msg.conversationId || conversationId.value,
    nonce
  }));
  router.push({ path: '/repair', query: { handoff: nonce } });
}
</script>

<style scoped>
.diagnosis-layout {
  --accent: #2f7fc8;
  --accent-deep: #2470b8;
  --ink: #24445f;
  --muted: #7d93a6;
  --line: #e6f0f8;
  display: flex;
  width: 100%;
  min-width: 0;
  height: calc(100dvh - 104px);
  min-height: 0;
  background: #fff;
  color: var(--ink);
  border: 1px solid #e6f0f8;
  border-radius: 18px;
  overflow: hidden;
  box-shadow: 0 8px 28px rgba(74, 156, 233, .06);
}
.diagnosis-layout *,
.diagnosis-layout *::before,
.diagnosis-layout *::after { box-sizing: border-box; }

/* 固定在页面内部的会话导航栏：不再使用抽屉弹层 */
.conversation-sidebar {
  position: relative;
  display: flex;
  flex: 0 0 276px;
  flex-direction: column;
  width: 276px;
  height: 100%;
  min-width: 0;
  padding: 17px 13px 13px;
  background: linear-gradient(180deg, #f8fcff 0%, #eef7ff 100%);
  border-right: 1px solid #dfeefa;
  transition: width .22s ease, flex-basis .22s ease, padding .22s ease;
}
.sidebar-collapsed .conversation-sidebar {
  flex-basis: 68px;
  width: 68px;
  align-items: center;
  padding: 17px 9px 13px;
}
.sidebar-top { display: flex; align-items: center; justify-content: space-between; min-height: 34px; margin-bottom: 17px; }
.sidebar-brand { display: flex; align-items: center; gap: 9px; color: #2a4a64; font-size: 15px; font-weight: 700; white-space: nowrap; }
.sidebar-brand-icon { display: grid; place-items: center; width: 30px; height: 30px; color: #fff; background: linear-gradient(135deg, #4a9ce9, #5fc3bd); border-radius: 10px; font-size: 16px; box-shadow: 0 4px 10px rgba(74, 156, 233, .22); }
.collapse-btn { color: #6d88a0; }
.collapse-btn:hover { color: var(--accent); background: #eaf4fd; }
.new-chat-btn { display: flex; justify-content: flex-start; width: 100%; height: 42px; margin: 0 0 22px; padding: 0 13px; border: 0; border-radius: 11px; background: linear-gradient(135deg, #4a9ce9, #5fc3bd); box-shadow: 0 4px 12px rgba(74, 156, 233, .22); font-weight: 600; }
.new-chat-btn:hover { background: linear-gradient(135deg, #3f90dd, #54b7b0); }
.new-chat-btn .el-icon { margin-right: 8px; font-size: 16px; }
.sidebar-collapsed .new-chat-btn { justify-content: center; width: 42px; padding: 0; }
.sidebar-collapsed .new-chat-btn .el-icon { margin: 0; }
.sidebar-section { display: flex; flex: 1; flex-direction: column; min-height: 0; }
.sidebar-section-title { display: flex; align-items: center; justify-content: space-between; padding: 0 7px 9px; color: #8ca2b5; font-size: 11px; font-weight: 700; letter-spacing: .8px; }
.sidebar-section-title :deep(.el-button) { color: #8ca2b5; }
.sidebar-history { flex: 1; min-height: 0; overflow-y: auto; }
.sidebar-history::-webkit-scrollbar { width: 5px; }
.sidebar-history::-webkit-scrollbar-thumb { background: #d8e8f6; border-radius: 8px; }
.sidebar-history :deep(.el-empty) { padding: 24px 0; }
.sidebar-history :deep(.el-empty__description p) { color: #96a9bb; font-size: 12px; }
.sidebar-history-item { position: relative; display: flex; flex-direction: column; width: 100%; min-width: 0; margin-bottom: 4px; padding: 10px 34px 10px 11px; text-align: left; border: 1px solid transparent; border-radius: 10px; background: transparent; cursor: pointer; transition: background .16s, border-color .16s; }
.sidebar-history-item:hover { background: #eaf4fd; }
.sidebar-history-item.active { border-color: #d6e9fb; background: linear-gradient(90deg, #e8f4ff, #eefafb); }
.sidebar-history-title { overflow: hidden; color: #365873; font-size: 12px; font-weight: 650; line-height: 1.5; text-overflow: ellipsis; white-space: nowrap; }
.sidebar-history-preview { overflow: hidden; margin-top: 3px; color: #8fa4b6; font-size: 11px; line-height: 1.45; text-overflow: ellipsis; white-space: nowrap; }
.sidebar-history-time { margin-top: 5px; color: #a3b3c1; font-size: 10px; }
.sidebar-history-actions { position: absolute; top: 7px; right: 5px; opacity: 0; transition: opacity .15s; }
.sidebar-history-item:hover .sidebar-history-actions,
.sidebar-history-item:focus-within .sidebar-history-actions { opacity: 1; }
.sidebar-history-actions :deep(.el-button) { color: #6f869c; }
.sidebar-footer { display: flex; align-items: center; gap: 8px; margin-top: 12px; padding: 12px 7px 2px; border-top: 1px solid #e6f1fa; color: #96a9bb; font-size: 11px; }
.sidebar-status-dot { width: 7px; height: 7px; border-radius: 50%; background: #58a77b; box-shadow: 0 0 0 3px #e4f1e9; }
.collapsed-sidebar-actions { display: flex; flex-direction: column; align-items: center; }
.diagnosis-main {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  height: 100%;
  padding: 18px clamp(16px, 1.8vw, 24px) 16px;
  overflow: hidden;
  overscroll-behavior: contain;
  background: #fff;
}
.diagnosis-main::-webkit-scrollbar { width: 6px; }
.diagnosis-main::-webkit-scrollbar-thumb { border-radius: 8px; background: #d8e8f6; }
.page-head { display: flex; align-items: center; justify-content: space-between; flex: 0 0 auto; flex-wrap: nowrap; gap: 14px; padding: 0 0 12px; border-bottom: 1px solid #edf4fa; }
.head-left { display: flex; align-items: center; gap: 13px; min-width: 0; }
.hero-icon { display: grid; place-items: center; flex: 0 0 44px; width: 44px; height: 44px; border-radius: 13px; color: #fff; font-size: 21px; background: linear-gradient(135deg, #4a9ce9, #5fc3bd); box-shadow: 0 6px 16px rgba(74, 156, 233, .22); }
.head-text { min-width: 0; }
.head-text h2 { margin: 0 0 5px; color: #24445f; font-size: clamp(19px, 2vw, 23px); font-weight: 700; }
.subtitle { max-width: 720px; margin: 0; color: #8ca3b6; font-size: 12px; line-height: 1.7; }
.head-context { display: none; }
.status-row { display: flex; align-items: center; justify-content: flex-end; flex: 0 0 auto; flex-wrap: nowrap; gap: 8px; margin: 0; }
.conn-badge { display: inline-flex; align-items: center; gap: 7px; padding: 6px 10px; border: 1px solid transparent; border-radius: 999px; font-size: 11px; font-weight: 600; white-space: nowrap; }
.conn-badge .dot { width: 7px; height: 7px; border-radius: 50%; background: currentColor; }
.conn-badge.connected { color: #34845d; background: #edf7f0; border-color: #dcefe2; }
.conn-badge.connecting { color: #a8752d; background: #fbf5e9; border-color: #f2e8d2; }
.conn-badge.fallback { color: #6f869c; background: #f1f7fd; border-color: #e1edf8; }
.stats-chip { display: flex; align-items: center; flex-wrap: nowrap; gap: 3px; padding: 6px 9px; border: 1px solid var(--line); border-radius: 9px; background: #fff; color: #6d88a0; font-size: 10px; white-space: nowrap; }
.stats-chip b { color: var(--accent); }
.stats-chip :deep(.el-divider--vertical) { margin: 0 7px; }
.chat-card { display: flex; flex: 1 1 0; flex-direction: column; min-width: 0; min-height: 0; overflow: hidden; border: 1px solid #e6f0f8; border-radius: 15px; background: #fff; box-shadow: 0 4px 18px rgba(88, 133, 170, .05); }
.chat-card :deep(.el-card__body) { display: flex; flex: 1; flex-direction: column; min-height: 0; padding: 0; }
.chat-area { flex: 1 1 auto; height: auto; min-height: 0; overflow-x: hidden; overflow-y: auto; padding: clamp(16px, 2vw, 26px); background: #f7fbff; overscroll-behavior: contain; scrollbar-gutter: stable; }
.chat-area::-webkit-scrollbar { width: 6px; }
.chat-area::-webkit-scrollbar-thumb { border-radius: 8px; background: #d8e8f6; }
.msg-row { display: flex; align-items: flex-start; gap: 10px; margin-bottom: 18px; min-width: 0; }
.msg-row.user { justify-content: flex-end; }
.msg-row.system { justify-content: center; }
.msg-avatar { display: grid; place-items: center; flex: 0 0 32px; width: 32px; height: 32px; border-radius: 11px; font-size: 12px; font-weight: 700; }
.msg-avatar.ai { color: #fff; font-size: 16px; background: linear-gradient(135deg, #4a9ce9, #5fc3bd); }
.msg-avatar.me { color: #2f7fc8; background: #eaf4fd; border: 1px solid #d6e9fb; }
.bubble { min-width: 0; max-width: min(82%, 820px); padding: 12px 15px; border-radius: 14px; font-size: 13px; line-height: 1.8; overflow-wrap: anywhere; }
.bubble.assistant { color: #33526b; background: #fff; border: 1px solid #e6f0f8; border-top-left-radius: 5px; }
.bubble.user { color: #fff; background: linear-gradient(135deg, #4a9ce9, #5fc3bd); border-top-right-radius: 5px; }
.bubble.user .msg-text { color: #fff; }
.bubble.user .att-tag { color: #fff; background: rgba(255,255,255,.16); border-color: rgba(255,255,255,.4); }
.msg-system { max-width: 90%; margin: 0 auto; padding: 6px 12px; border-radius: 999px; text-align: center; font-size: 11px; line-height: 1.6; color: #8498ab; background: #eef5fb; }
.msg-text { white-space: pre-wrap; }
.msg-text.streaming::after { content: '▍'; animation: blink 1s infinite; color: var(--accent); }
@keyframes blink { 50% { opacity: .2; } }
.typing { animation: fade 1.4s infinite; }
@keyframes fade { 50% { opacity: .5; } }
.notice { margin-top: 9px; padding: 8px 10px; border-radius: 8px; font-size: 12px; line-height: 1.65; }
.notice.warn { color: #966c2e; background: #fbf5e9; }
.notice.danger { color: #b64f4f; background: #fcf0ef; font-weight: 600; }
.notice.info { color: #6d88a0; background: #eef5fb; }
.ref-block { margin-top: 10px; padding-top: 9px; border-top: 1px dashed #dfeaf4; }
.ref-toggle { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; color: #6f8aa2; font-size: 12px; cursor: pointer; }
.match-list { margin-top: 9px; }
.match-card { margin-bottom: 7px; padding: 10px 11px; border: 1px solid #e6f0f8; border-radius: 9px; background: #f9fcff; }
.match-title { margin-bottom: 4px; font-size: 13px; font-weight: 650; }
.sim-tag { margin-left: 6px; }
.match-a { color: #647f96; font-size: 12px; line-height: 1.65; white-space: pre-wrap; overflow-wrap: anywhere; }
.suggestions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
.suggest-label { color: #8698ab; font-size: 12px; }
.suggest-chip { max-width: 100%; padding: 6px 12px; border: 1px solid #d3e8fa; border-radius: 999px; background: #eef6ff; color: #2f7fc8; font-size: 12px; line-height: 1.5; cursor: pointer; }
.feedback-area { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; margin-top: 11px; color: #6d88a0; font-size: 12px; }
.feedback-done { margin-top: 8px; color: #438a65; font-size: 12px; }
.composer { flex: 0 0 auto; padding: 9px clamp(12px, 1.6vw, 18px) 11px; border-top: 1px solid #edf4fa; background: #fff; }
.hot-questions { display: flex; align-items: center; flex-wrap: nowrap; gap: 7px; margin-bottom: 8px; overflow-x: auto; overflow-y: hidden; padding: 1px 0 4px; scrollbar-width: thin; }
.hot-label { flex: 0 0 auto; margin-right: 2px; color: #8498ab; font-size: 11px; font-weight: 600; white-space: nowrap; }
.hot-chip { flex: 0 0 auto; max-width: 260px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; padding: 6px 10px; border: 1px solid #e6f0f8; border-radius: 999px; background: #f8fcff; color: #5d7890; font-size: 11px; line-height: 1.5; cursor: pointer; }
.hot-chip:hover:not(:disabled) { border-color: #b9d9f3; background: #eef6ff; color: #2f7fc8; }
.hot-chip:disabled { opacity: .55; cursor: not-allowed; }
.pending-attachments { display: flex; flex-wrap: wrap; gap: 9px; margin-bottom: 10px; }
.pending-item { display: flex; align-items: center; gap: 8px; max-width: 100%; padding: 6px; border: 1px solid #e4effa; border-radius: 9px; background: #f7fbff; }
.pending-item :deep(.el-tag) { max-width: min(240px, 55vw); overflow: hidden; }
.pending-thumb { width: 46px; height: 46px; flex: 0 0 46px; object-fit: cover; border-radius: 7px; border: 1px solid #dbe9f5; cursor: pointer; }
.input-area { display: flex; align-items: center; flex-wrap: nowrap; gap: 7px; min-width: 0; padding: 5px; border: 1px solid #dfeaf4; border-radius: 13px; background: #f9fcff; }
.input-area:focus-within { border-color: #a8ccef; box-shadow: 0 0 0 3px rgba(47, 127, 200, .08); }
.input-area :deep(.el-button + .el-button) { margin-left: 0; }
.tool-btn { height: 39px; padding: 0 11px; border-radius: 9px; font-size: 12px; flex: 0 0 auto; }
.composer-input { flex: 1 1 200px; min-width: 100px; }
.composer-input :deep(.el-input__wrapper) { min-height: 39px; border: 1px solid transparent; border-radius: 9px; background: #fff; box-shadow: none; }
.composer-input :deep(.el-input__wrapper.is-focus) { border-color: #bfd9f0; box-shadow: none; }
.composer-input :deep(.el-input__inner) { font-size: 13px; }
.send-btn { height: 39px; min-width: 76px; padding: 0 14px; border: 0; border-radius: 9px; background: linear-gradient(135deg, #4a9ce9, #5fc3bd); flex: 0 0 auto; }
.stop-btn { height: 39px; border-radius: 9px; flex: 0 0 auto; }
.msg-attachments { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 7px; }
.att-tag { max-width: 100%; cursor: pointer; }
.att-item { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; max-width: 100%; }
.att-img { max-width: min(220px, 100%); max-height: 160px; border: 1px solid #e2eefa; border-radius: 8px; cursor: pointer; object-fit: contain; }

/* 中等宽度时优先保留侧栏结构；非常窄时侧栏默认折叠 */
@media (max-width: 1050px) {
  .conversation-sidebar { flex-basis: 238px; width: 238px; }
  .sidebar-collapsed .conversation-sidebar { flex-basis: 62px; width: 62px; }
  .diagnosis-main { padding: 16px; }
}
/* 空间不够时把输入框单独放一行，图片/语音和发送放下一行，保证发送按钮始终可见 */
@media (max-width: 1080px) {
  .composer-input { order: 0; flex: 1 1 120px; width: auto; min-width: 0; }
  .send-btn, .stop-btn { margin-left: 0; }
}
@media (max-width: 1050px) {
  .page-head { align-items: flex-start; }
  .status-row { flex-wrap: wrap; justify-content: flex-end; }
  .hot-questions { flex-wrap: nowrap; overflow-x: auto; padding-bottom: 3px; }
  .hot-label, .hot-chip { flex: 0 0 auto; }
}
@media (max-width: 760px) {
  .diagnosis-layout { height: calc(100dvh - 104px); min-height: 0; border-radius: 12px; }
  .conversation-sidebar { flex-basis: 62px; width: 62px; align-items: center; padding: 14px 8px; }
  .diagnosis-layout:not(.sidebar-collapsed) .conversation-sidebar { flex-basis: 230px; width: 230px; align-items: stretch; }
  .diagnosis-main { padding: 13px; }
  .chat-area { padding: 14px 11px; }
  .bubble { max-width: 88%; }
}
@media (max-width: 560px) {
  .diagnosis-layout:not(.sidebar-collapsed) .conversation-sidebar { flex-basis: 205px; width: 205px; }
  .diagnosis-main { padding: 11px; }
  .page-head { padding-bottom: 13px; }
  .head-left { align-items: flex-start; gap: 10px; }
  .hero-icon { flex-basis: 38px; width: 38px; height: 38px; border-radius: 11px; font-size: 18px; }
  .head-text h2 { font-size: 18px; }
  .subtitle { font-size: 11px; }
  .status-row { margin: 10px 0; }
  .chat-area { padding: 12px 9px; }
  .msg-row { gap: 6px; margin-bottom: 13px; }
  .msg-avatar { flex-basis: 27px; width: 27px; height: 27px; }
  .bubble { max-width: calc(100% - 32px); padding: 9px 11px; font-size: 12px; }
  .composer { padding: 10px 8px; }
  .input-area { gap: 6px; padding: 5px; }
  .tool-btn { height: 36px; width: auto; min-width: 0; padding: 0 10px; }
  .send-btn, .stop-btn { height: 36px; width: auto; min-width: 78px; margin: 0 0 0 auto; }
}
@media (max-width: 420px) {
  .conversation-sidebar { flex-basis: 54px; width: 54px; }
  .sidebar-collapsed .conversation-sidebar { flex-basis: 54px; width: 54px; }
  .diagnosis-layout:not(.sidebar-collapsed) .conversation-sidebar { flex-basis: 190px; width: 190px; }
  .sidebar-collapsed .new-chat-btn { width: 38px; }
  .diagnosis-main { padding: 9px; }
}
</style>
