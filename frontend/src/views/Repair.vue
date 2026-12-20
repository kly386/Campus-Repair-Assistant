<template>
  <div class="repair-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">智能报修</h2>
        <p class="page-subtitle">填写故障信息，AI 可辅助识别，提交后师傅/管理员可快速联系处理</p>
      </div>
    </div>

    <el-card v-if="!submitted" shadow="never" class="form-card">
      <el-alert v-if="handoff" title="已从自助诊断带入信息" type="info" :closable="false"
                style="margin-bottom: 16px" show-icon>
        <template #default>
          <div>原问题：{{ handoff.question }}</div>
          <div v-if="handoff.attemptedSteps && handoff.attemptedSteps.length">
            已尝试步骤：{{ handoff.attemptedSteps.join('；') }}
          </div>
          <el-button link type="primary" @click="clearHandoff">清除诊断信息</el-button>
        </template>
      </el-alert>
      <el-form ref="formRef" :model="form" :rules="rules" label-width="96px" class="repair-form">
        <el-divider content-position="left">故障信息</el-divider>

        <el-form-item label="问题描述" prop="description">
          <el-input v-model="form.description" type="textarea" :rows="4" maxlength="500" show-word-limit
                    placeholder="请描述故障现象、发生时间、影响范围，例如：3号宿舍楼302空调不制冷，昨晚开始" />
        </el-form-item>

        <el-form-item label="故障分类" prop="categoryId">
          <el-select v-model="form.categoryId" placeholder="请选择故障分类" clearable style="width: 320px" @change="form.subIssue = ''">
              <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
            </el-select>
          <span class="field-tip">AI 识别后可手动修改</span>
        </el-form-item>

          <el-form-item label="具体问题" prop="subIssue">
            <el-select v-model="form.subIssue" placeholder="请选择具体问题（可选）" clearable style="width: 360px" :disabled="!form.categoryId">
              <el-option-group v-for="c in categories.filter(x => x.id === form.categoryId)" :key="c.id" :label="c.name">
                <el-option v-for="item in c.items" :key="item" :label="item" :value="item" />
              </el-option-group>
            </el-select>
          </el-form-item>

        <el-form-item label="现场照片">
          <div class="upload-block">
            <input ref="fileInput" type="file" multiple accept="image/jpeg,image/png,image/webp" @change="onFileChange" />
            <div class="field-tip">最多 3 张，自动压缩并纠正方向；可标注类型帮助 AI 判断</div>
            <div v-if="files.length" class="file-list">
              <div v-for="(f, idx) in files" :key="idx + f.name" class="file-item">
                <span class="file-name">{{ f.name }} ({{ formatSize(f.size) }})</span>
                <el-select v-model="imageTypes[idx]" size="small" class="file-type-select" placeholder="图片类型">
                  <el-option v-for="t in imageTypeOptions" :key="t" :label="t" :value="t" />
                </el-select>
                <el-button link type="danger" @click="removeFile(idx)">移除</el-button>
              </div>
              <el-button link type="info" @click="clearFiles">清空已选</el-button>
            </div>
          </div>
        </el-form-item>

        <el-form-item label="AI 辅助">
          <el-button type="success" plain :loading="parsing" @click="handleAiParse">AI 智能解析</el-button>
          <span class="field-tip">自动识别类型、紧急度、地点，请确认后提交</span>
        </el-form-item>

        <el-alert v-if="parseResult" :title="aiAlertTitle" :type="aiAlertType"
                  :closable="false" show-icon class="parse-alert">
          <template #default>
            <div>{{ aiAlertDetail }}</div>
          </template>
        </el-alert>

        <div v-if="parseResult" class="parse-evidence">
          <div v-if="parseResult.needConfirm" class="parse-confirm-tip">请核对下列识别依据，确认后再提交</div>
          <div v-if="imageFactText" class="parse-clue">图片线索：{{ imageFactText }}</div>
          <div v-if="parseResult.missingFields && parseResult.missingFields.length" class="parse-missing">
            待补充：{{ parseResult.missingFields.join('、') }}
          </div>
        </div>

        <el-form-item v-if="parseResult && parseResult.needConfirm" label="结果确认">
          <el-checkbox v-model="parseConfirmed">我已核对并修正 AI 回填字段</el-checkbox>
        </el-form-item>

        <el-divider content-position="left">地点与时间</el-divider>

        <el-form-item label="楼栋" prop="building">
          <el-input v-model="form.building" placeholder="例如：3号宿舍楼 / 教学楼A座" maxlength="50" />
        </el-form-item>

        <el-form-item label="房间号" prop="room">
          <el-input v-model="form.room" placeholder="例如：302 / 机房201" maxlength="50" />
        </el-form-item>

        <el-form-item label="期望上门时间">
          <el-date-picker v-model="form.appointmentTime" type="datetime" placeholder="选择期望上门时间"
                          value-format="YYYY-MM-DDTHH:mm:ss" :disabled-date="disabledPastDate" style="width: 260px" />
        </el-form-item>

        <el-form-item label="紧急程度">
          <el-radio-group v-model="form.emergencyLevel">
            <el-radio value="low">一般</el-radio>
            <el-radio value="medium">较急</el-radio>
            <el-radio value="high">紧急</el-radio>
          </el-radio-group>
        </el-form-item>

        <el-divider content-position="left">联系方式</el-divider>

        <el-form-item label="联系电话" prop="contactPhone">
          <el-input v-model="form.contactPhone" placeholder="用于师傅/管理员联系" maxlength="20" style="width: 260px" />
          <span class="field-tip">已登录账号自动带入，可修改</span>
        </el-form-item>

        <el-form-item label="备用电话">
          <el-input v-model="form.backupPhone" placeholder="可选，第二联系人电话" maxlength="20" style="width: 260px" />
        </el-form-item>

        <el-form-item>
          <el-button v-permission="'order:create'" type="primary" :loading="submitting" @click="handleSubmit">提交报修</el-button>
          <el-button @click="resetForm">重置</el-button>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card v-if="submitted" shadow="never" class="success-card">
      <el-result icon="success" title="报修提交成功" sub-title="工单已生成，维修人员将按预约时间处理">
        <template #extra>
          <div class="success-info">
            <p>工单号：{{ orderId }}</p>
            <p>故障类型：{{ categoryName(form.categoryId) }}</p>
            <p>联系电话：{{ form.contactPhone }}<span v-if="form.backupPhone"> / 备用 {{ form.backupPhone }}</span></p>
          </div>
          <div v-if="attachments.length" class="attachment-box">
            <h4>附件</h4>
            <ul>
              <li v-for="att in attachments" :key="att.id">
                <el-link :href="att.url" target="_blank" type="primary">{{ att.fileName }}</el-link>
              </li>
            </ul>
          </div>
          <div class="success-actions">
            <el-button type="primary" @click="goToOrders">查看工单</el-button>
            <el-button @click="reset">再报修一单</el-button>
          </div>
        </template>
      </el-result>
    </el-card>
  </div>
</template>
<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { createOrder, parseRepair } from '../api/orders'
import { batchUpload, listByOrder, getSignedUrl } from '../api/files'
import { authState } from '../auth/session'
import { me } from '../api/auth'
import { track } from '../utils/track'
import { REPAIR_CATEGORIES, getRepairCategoryName } from '../constants/repairCategories'

const route = useRoute()
const router = useRouter()
const formRef = ref(null)
const fileInput = ref(null)

const categories = REPAIR_CATEGORIES
const imageTypeOptions = ['未标注', '门锁/门把手', '水龙头/水管', '插座/电闸', '空调/电器', '网络/路由器', '墙面/地面', '窗户/家具', '故障现场', '其他'];

const defaultForm = () => ({
  description: '',
  categoryId: null,
  subIssue: '',
  building: '',
  room: '',
  appointmentTime: '',
  emergencyLevel: 'low',
  contactPhone: authState.user?.phone || '',
  backupPhone: ''
})

const form = ref(defaultForm())
const files = ref([])
const imageTypes = ref([]);
const submitting = ref(false)
const submitted = ref(false)
const orderId = ref(null)
const attachments = ref([])
const parsing = ref(false)
const parseResult = ref(null)
const parseConfirmed = ref(false);
const handoff = ref(null)

function clearHandoff() {
  handoff.value = null
  sessionStorage.removeItem('repairHandoff')
  router.replace({ path: '/repair' })
}

/** 把诊断上下文塞进 aiParsedInfo，后端原样落库，师傅接单时可见 */
function diagnosisInfo() {
  const h = handoff.value
  if (!h) return null
  return JSON.stringify({
    source: 'DIAGNOSIS',
    question: h.question,
    answer: h.answer,
    categoryId: h.categoryId,
    emergencyLevel: h.emergencyLevel,
    matchedKbId: h.matchedKbId,
    attemptedSteps: h.attemptedSteps || [],
    diagnosisSessionId: h.diagnosisSessionId,
    conversationId: h.conversationId
  })
}

const phonePattern = /^1[3-9]\d{9}$|^0\d{2,3}-?\d{7,8}$/
const rules = {
  description: [{ required: true, message: '请填写故障描述', trigger: 'blur' }],
  categoryId: [{ required: true, message: '请选择故障类型', trigger: 'change' }],
  building: [{ required: true, message: '请填写楼栋', trigger: 'blur' }],
  room: [{ required: true, message: '请填写房间号', trigger: 'blur' }],
  emergencyLevel: [{ required: true, message: '请选择紧急程度', trigger: 'change' }],
  contactPhone: [
    { required: true, message: '请填写联系电话', trigger: 'blur' },
    { pattern: phonePattern, message: '请输入正确的手机号或座机号', trigger: 'blur' }
  ]
}

const aiAlertType = computed(() => {
  const r = parseResult.value;
  if (!r) {
    return 'success';
  }
  return r.needConfirm || r.mock ? 'warning' : 'success';
});

const aiAlertTitle = computed(() => {
  const r = parseResult.value
  if (!r) return ''
  const summary = r.summary || r.title || ''
  if (!summary) return r.needConfirm ? '请核对识别结果' : '识别完成'
  return r.needConfirm ? `请确认：${summary}` : summary
})

const aiAlertDetail = computed(() => {
  const r = parseResult.value
  if (!r) return ''
  const parts = []
  if (r.categoryName) parts.push(`分类：${r.categoryName}`)
  if (r.building) parts.push(`楼栋：${r.building}`)
  if (r.room) parts.push(`房间：${r.room}`)
  if (r.emergencyLevel) parts.push(`紧急度：${emergencyText(r.emergencyLevel)}`)
  if (r.appointmentTime) parts.push(`预约：${formatAppointment(r.appointmentTime)}`)
  return parts.join('　')
})
const imageFactText = computed(() => {
  const facts = parseResult.value?.imageFacts
  if (!facts) return ''
  const parts = []
  if (facts.deviceType) parts.push(`设备：${facts.deviceType}`)
  if (facts.visibleText) parts.push(`可见文字：${facts.visibleText}`)
  if (facts.faultEvidence) parts.push(`可见现象：${facts.faultEvidence}`)
  return parts.join('；')
})
function emergencyText(level) {
  const map = { LOW: '一般', MEDIUM: '较急', HIGH: '紧急', low: '一般', medium: '较急', high: '紧急' }
  return map[level] || level || '-'
}

function formatAppointment(t) {
  if (!t) return ''
  const m = String(t).match(/^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})/)
  return m ? `${m[2]}-${m[3]} ${m[4]}:${m[5]}` : t
}

function buildConfirmedAiInfo(pr, submittedTitle) {
  let base = {};
  try {
    base = JSON.parse(pr.aiParsedInfo || '{}');
  } catch {
    base = {};
  }
  const evidence = pr.fieldEvidence || {};
  const submitted = {
    title: submittedTitle,
    categoryId: form.value.categoryId,
    building: form.value.building,
    room: form.value.room,
    emergencyLevel: String(form.value.emergencyLevel || '').toUpperCase(),
    appointmentTime: form.value.appointmentTime || null,
    imageTypes: imageTypes.value.filter(Boolean)
  };
  const edits = {};
  const compare = (field, key, value) => {
    const before = evidence[field]?.value ?? null;
    if (String(before ?? '') !== String(value ?? '')) {
      edits[key] = { before, after: value };
    }
  };
  compare('title', 'title', submittedTitle);
  compare('category', 'categoryId', form.value.categoryId);
  compare('building', 'building', form.value.building);
  compare('room', 'room', form.value.room);
  compare('emergency', 'emergencyLevel', submitted.emergencyLevel);
  compare('appointmentTime', 'appointmentTime', submitted.appointmentTime);
  return JSON.stringify({
    ...base,
    userConfirmed: true,
    confirmed: true,
    confirmedAt: new Date().toISOString(),
    submitted,
    edits,
    needConfirm: Boolean(pr.needConfirm)
  });
}

function categoryName(id) {
  return getRepairCategoryName(id)
}

function disabledPastDate(time) {
  const today = new Date()
  today.setHours(0, 0, 0, 0)
  return time.getTime() < today.getTime()
}

async function onFileChange(e) {
  const selected = Array.from(e.target.files || []);
  e.target.value = '';
  if (!selected.length) {
    return;
  }
  const remaining = Math.max(0, 3 - files.value.length);
  if (!remaining) {
    ElMessage.warning('最多上传 3 张图片');
    return;
  }
  let candidates = selected.filter((f) => f.type && f.type.startsWith('image/'));
  if (candidates.length !== selected.length) {
    ElMessage.warning('已忽略非图片文件');
  }
  if (candidates.length > remaining) {
    ElMessage.warning(`最多保留 ${remaining} 张图片`);
    candidates = candidates.slice(0, remaining);
  }
  for (const raw of candidates) {
    if (raw.size > 20 * 1024 * 1024) {
      ElMessage.warning(`${raw.name} 超过 20MB，已跳过`);
      continue;
    }
    try {
      const file = await prepareImageFile(raw);
      files.value.push(file);
      imageTypes.value.push('未标注');
    } catch {
      ElMessage.warning(`${raw.name} 无法处理，已跳过`);
    }
  }
}

async function prepareImageFile(raw) {
  const loaded = await loadImageForCanvas(raw);
  try {
    const maxSide = 1600;
    const scale = Math.min(1, maxSide / Math.max(loaded.width, loaded.height));
    const width = Math.max(1, Math.round(loaded.width * scale));
    const height = Math.max(1, Math.round(loaded.height * scale));
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = '#ffffff';
    ctx.fillRect(0, 0, width, height);
    ctx.drawImage(loaded.source, 0, 0, width, height);
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, 'image/jpeg', 0.82));
    if (!blob) {
      return raw;
    }
    const name = raw.name.replace(/\.[^.]+$/, '') + '.jpg';
    return new File([blob], name, { type: 'image/jpeg', lastModified: Date.now() });
  } finally {
    loaded.release();
  }
}

async function loadImageForCanvas(file) {
  if (typeof createImageBitmap === 'function') {
    try {
      const bitmap = await createImageBitmap(file, { imageOrientation: 'from-image' });
      return {
        source: bitmap,
        width: bitmap.width,
        height: bitmap.height,
        release: () => {
          if (typeof bitmap.close === 'function') {
            bitmap.close();
          }
        }
      };
    } catch {
      void 0;
    }
  }
  const url = URL.createObjectURL(file);
  try {
    const img = await new Promise((resolve, reject) => {
      const image = new Image();
      image.onload = () => resolve(image);
      image.onerror = reject;
      image.src = url;
    });
    return {
      source: img,
      width: img.naturalWidth || img.width,
      height: img.naturalHeight || img.height,
      release: () => URL.revokeObjectURL(url)
    };
  } catch (e) {
    URL.revokeObjectURL(url);
    throw e;
  }
}

function removeFile(idx) {
  files.value = files.value.filter((_, i) => i !== idx)
  imageTypes.value = imageTypes.value.filter((_, i) => i !== idx);
  if (files.value.length === 0 && fileInput.value) fileInput.value.value = ''
}

function clearFiles() {
  files.value = []
  imageTypes.value = [];
  if (fileInput.value) fileInput.value.value = ''
}

function formatSize(bytes) {
  if (bytes == null) return '-'
  if (bytes > 1024 * 1024) return (bytes / 1024 / 1024).toFixed(1) + ' MB'
  if (bytes > 1024) return (bytes / 1024).toFixed(1) + ' KB'
  return bytes + ' B'
}

function errText(e) {
  const data = e?.response?.data
  if (typeof data === 'string') return data.slice(0, 200)
  if (data?.message) return data.message
  return e?.message || '未知错误'
}

function normalizeEmergencyLevel(level) {
  const v = String(level || '').toUpperCase()
  if (v === 'HIGH') return 'high'
  if (v === 'MEDIUM' || v === 'NORMAL') return 'medium'
  if (v === 'LOW') return 'low'
  return ''
}

/**
 * 自助诊断转报修：Diagnosis.vue 把结论放 sessionStorage，URL 只带一次性 nonce。
 * 统一在这里校验 nonce 并回填表单；handoff.value 保留原始数据，提交时写入 aiParsedInfo。
 * 不在这里删 sessionStorage —— 刷新页面后 nonce 仍在 URL 上，需要能再次回填。
 */
function applyPrefill() {
  const nonce = route.query.handoff
  if (typeof nonce === 'string' && nonce.trim()) {
    try {
      const raw = sessionStorage.getItem('repairHandoff')
      if (raw) {
        const data = JSON.parse(raw)
        if (data && data.nonce === nonce) {
          handoff.value = data
          const steps = data.attemptedSteps || []
          if (!form.value.description && data.question) {
            form.value.description = String(data.question).trim() +
              (steps.length ? `\n\n已尝试步骤：\n${steps.map((s, i) => `${i + 1}. ${s}`).join('\n')}` : '')
          }
          if (!form.value.categoryId && data.categoryId) form.value.categoryId = Number(data.categoryId)
          const em = normalizeEmergencyLevel(data.emergencyLevel)
          if (em) form.value.emergencyLevel = em
          return
        }
      }
    } catch {
      // ignore invalid handoff
    }
  }

  const q = route.query.question
  if (typeof q === 'string' && q.trim() && !form.value.description) {
    form.value.description = q.trim()
  }
}

async function loadProfilePhone() {
  if (form.value.contactPhone) return
  try {
    const profile = await me()
    const phone = profile?.phone || authState.user?.phone
    if (phone && !form.value.contactPhone) form.value.contactPhone = phone
  } catch {
    // ignore
  }
}

async function handleAiParse() {
  if (!form.value.description && files.value.length === 0) {
    ElMessage.warning('请先填写故障描述或上传照片')
    return
  }
  parsing.value = true
  try {
    const fd = new FormData()
    fd.append('text', form.value.description || '')
    for (const f of files.value) fd.append('images', f)
    for (const type of imageTypes.value) {
      fd.append('imageTypes', type || '未标注');
    }
    const r = await parseRepair(fd)
    parseResult.value = r
    parseConfirmed.value = false;
    const notes = (r.notes || []).map((n) => String(n || ''));
    const rateLimitNote = notes.find((n) => /429|限流|额度|频繁|繁忙|欠费|rate.?limit/i.test(n));
    const matchedCategory = categories.find((c) => r.categoryId && c.id === Number(r.categoryId))
      || categories.find((c) => r.categoryName && c.name === r.categoryName)
      || categories.find((c) => r.categoryCode && c.code === r.categoryCode)
    if (matchedCategory) form.value.categoryId = matchedCategory.id
    if (r.building) form.value.building = r.building
    if (r.room) form.value.room = r.room
    if (r.emergencyLevel) form.value.emergencyLevel = String(r.emergencyLevel).toLowerCase()
    if (r.appointmentTime && !form.value.appointmentTime) {
      form.value.appointmentTime = r.appointmentTime;
    }
    if (rateLimitNote) {
      ElMessage.warning('智谱 API 限流/额度不足，已用规则结果降级；请稍后再试或换模型');
    } else {
      ElMessage.success(r.needConfirm ? 'AI 解析完成，请核对并确认后再提交' : 'AI 解析完成，请核对信息后提交');
    }
  } catch (e) {
    if (e?.code === 'ECONNABORTED' || /timeout/i.test(e?.message || '')) {
      ElMessage.error('AI 解析超时，请稍后重试或减少图片数量');
    } else if (e?.response?.status === 429 || /429|限流|额度|频繁|繁忙|欠费|rate.?limit/i.test(errText(e))) {
      ElMessage.warning('智谱 API 限流/额度不足，请稍后再试或换模型');
    } else {
      ElMessage.error('AI 解析失败：' + errText(e))
    }
  } finally {
    parsing.value = false
  }
}

async function handleSubmit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return
  if (form.value.backupPhone && !phonePattern.test(form.value.backupPhone)) {
    ElMessage.warning('备用电话格式不正确')
    return
  }
  if (parseResult.value?.needConfirm && !parseConfirmed.value) {
    ElMessage.warning('请先核对 AI 解析结果并勾选确认');
    return;
  }
  submitting.value = true
  try {
    const pr = parseResult.value
    const h = handoff.value
    const detail = form.value.subIssue ? `【具体问题】${form.value.subIssue}\n` : ''
    const submittedTitle = (pr && pr.title) || form.value.subIssue?.slice(0, 50) || h?.question?.slice(0, 50) || form.value.description?.slice(0, 50) || '报修';
    const order = await createOrder({
      title: submittedTitle,
      description: detail + (form.value.description || ''),
      categoryId: form.value.categoryId,
      building: form.value.building,
      room: form.value.room,
      appointmentTime: form.value.appointmentTime || null,
      emergencyLevel: (form.value.emergencyLevel || 'low').toUpperCase(),
      contactPhone: form.value.contactPhone,
      backupPhone: form.value.backupPhone || null,
      aiParsedInfo: pr ? buildConfirmedAiInfo(pr, submittedTitle) : (h ? JSON.stringify(diagnosisInfo(h)) : null),
      aiConfidence: pr ? pr.confidence : (h ? 0.75 : null)
    })
    const newOrderId = order.id
    orderId.value = newOrderId

    if (files.value.length > 0) {
      await batchUpload(files.value, newOrderId)
    }

    try {
      const list = await listByOrder(newOrderId)
      attachments.value = await Promise.all(list.map(async (f) => {
        try {
          const { signedUrl } = await getSignedUrl(f.id)
          return { ...f, url: signedUrl }
        } catch {
          return { ...f, url: '#' }
        }
      }))
    } catch {
      // ignore
    }

    submitted.value = true
    clearHandoff()
    // 埋点：报修提交成功，用于画像里的「报修高频」标签与点击/转化统计
    track('click', { targetType: 'order', targetId: newOrderId, page: '/repair' })
    ElMessage.success('提交成功')
  } catch (e) {
    ElMessage.error('提交失败：' + errText(e))
  } finally {
    submitting.value = false
  }
}

function goToOrders() {
  router.push('/orders')
}

function resetForm() {
  form.value = defaultForm()
  files.value = []
  imageTypes.value = [];
  parseResult.value = null
  parseConfirmed.value = false;
  if (fileInput.value) fileInput.value.value = ''
  formRef.value?.clearValidate()
}

function reset() {
  submitted.value = false
  orderId.value = null
  attachments.value = []
  resetForm()
  loadProfilePhone()
  clearHandoff()
}

onMounted(() => {
  applyPrefill()
  loadProfilePhone()
})
</script>
<style scoped>
.repair-page { max-width: 920px; }
.page-header { margin-bottom: 16px; }
.page-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2d3d; }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: #8a97a6; }
.form-card, .success-card { border: 1px solid #e9edf3; border-radius: 8px; }
.repair-form :deep(.el-divider__text) { font-size: 13px; color: #606266; }
.field-tip { margin-left: 12px; font-size: 12px; color: #909399; line-height: 1.5; }
.upload-block { width: 100%; }
.file-list { margin-top: 10px; padding: 8px 12px; background: #fafbfc; border: 1px solid #ebeef5; border-radius: 6px; }
.file-item { display: flex; align-items: center; gap: 8px; margin-bottom: 4px; }
.file-name { flex: 1; font-size: 13px; color: #606266; word-break: break-all; }
.file-type-select { width: 132px; flex: 0 0 auto; }
.parse-alert { margin: 0 0 12px 96px; }
.parse-evidence { margin: 0 0 12px 96px; padding: 10px 12px; background: #fafbfc; border: 1px solid #ebeef5; border-radius: 6px; }
.parse-confirm-tip { margin-bottom: 6px; font-size: 12px; color: #e6a23c; }
.parse-clue { margin-bottom: 8px; font-size: 12px; color: #606266; line-height: 1.6; }
.evidence-list { display: flex; flex-wrap: wrap; gap: 6px; }
.evidence-tag { max-width: 100%; white-space: normal; height: auto; }
.parse-missing { margin-top: 8px; font-size: 12px; color: #f56c6c; }
.success-info { margin-bottom: 12px; color: #606266; line-height: 1.8; }
.success-info p { margin: 0; }
.attachment-box { margin: 16px 0; text-align: left; padding: 12px 16px; background: #fafbfc; border-radius: 6px; }
.attachment-box h4 { margin: 0 0 8px; font-size: 14px; color: #303133; }
.attachment-box ul { margin: 0; padding-left: 18px; }
.success-actions { display: flex; justify-content: center; gap: 12px; margin-top: 8px; }
@media (max-width: 768px) {
  .parse-alert, .parse-evidence { margin-left: 0; }
  .field-tip { display: block; margin-left: 0; margin-top: 4px; }
}
</style>
