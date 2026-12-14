import http from './http';

/**
 * 知识库接口（对接闵娟 KnowledgeController 实际路径）
 * 学生口：按类别浏览(仅 APPROVED)/搜索/有帮助+1
 * 管理员口：admin/list、CRUD、review、rollback、history、软删
 */

export function listKnowledge(params) {
  return http.get('/knowledge/admin/list', { params }).then((r) => r.data);
}

export function searchKnowledge(q) {
  return http.get('/knowledge/search', { params: { q } }).then((r) => r.data);
}

export function browseCategory(categoryId) {
  return http.get(`/knowledge/category/${categoryId}`).then((r) => r.data);
}

export function markHelpful(id) {
  return http.post(`/knowledge/helpful/${id}`).then((r) => r.data);
}

export function createKnowledge(data) {
  return http.post('/knowledge', data).then((r) => r.data);
}

export function updateKnowledge(id, data) {
  return http.put(`/knowledge/${id}`, data).then((r) => r.data);
}

export function reviewKnowledge(id, status) {
  return http.put(`/knowledge/review/${id}`, null, { params: { status } }).then((r) => r.data);
}

export function rollbackKnowledge(historyId) {
  return http.post(`/knowledge/rollback/${historyId}`).then((r) => r.data);
}

export function deleteKnowledge(id) {
  return http.delete(`/knowledge/${id}`).then((r) => r.data);
}

export function listKnowledgeHistory(knowledgeId) {
  return http.get(`/knowledge/${knowledgeId}/history`).then((r) => r.data);
}

export function getKnowledgeAdminDetail(id) {
  return http.get(`/knowledge/admin/${id}`).then((r) => r.data);
}

export function getKnowledgeCacheStatus() {
  return http.get('/knowledge/cache/status').then((r) => r.data);
}

export function refreshKnowledgeCache() {
  return http.post('/knowledge/cache/refresh').then((r) => r.data);
}

export function testKnowledgeRetrieval(data) {
  return http.post('/knowledge/admin/retrieval/test', data).then((r) => r.data);
}

export function getDiagnosisStats() {
  return http.get('/knowledge/diagnosis/stats').then((r) => r.data);
}

export function listAiConversations() {
  return http.get('/ai/conversations').then((r) => r.data);
}

export function listAiConversationMessages(id) {
  return http.get(`/ai/conversations/${id}/messages`).then((r) => r.data);
}

export function deleteAiConversation(id) {
  return http.delete(`/ai/conversations/${id}`).then((r) => r.data);
}

export function renameAiConversation(id, title) {
  return http.patch(`/ai/conversations/${id}`, { title }).then((r) => r.data);
}

export function uploadAiAttachment(file) {
  const form = new FormData();
  form.append('file', file);
  return http.post('/ai/attachments/upload', form, { headers: { 'Content-Type': 'multipart/form-data' } }).then((r) => r.data);
}

export function getAiAttachmentUrl(id) {
  return http.get(`/ai/attachments/${id}/url`).then((r) => r.data);
}

export function feedbackAiConversation(id, data) {
  return http.post(`/ai/conversations/${id}/feedback`, data).then((r) => r.data);
}

export function patchAiConversation(id, data) {
  return http.patch(`/ai/conversations/${id}`, data).then((r) => r.data);
}

export function getRagStatus() {
  return http.get('/knowledge/admin/rag/status').then((r) => r.data);
}

export function syncRagChroma() {
  return http.post('/knowledge/admin/rag/sync-chroma').then((r) => r.data);
}

export function getRetrievalLogs(limit = 50) {
  return http.get('/knowledge/admin/retrieval/logs', { params: { limit } }).then((r) => r.data);
}

export function getAiOverview() {
  return http.get('/knowledge/admin/ai/overview').then((r) => r.data);
}

export function deleteAiAttachment(id) {
  return http.delete(`/ai/attachments/${id}`).then((r) => r.data);
}

export function analyzeAiAttachment(id, question = '') {
  return http.post(`/ai/attachments/${id}/analyze`, { question }).then((r) => r.data);
}

export function transcribeAiAudio(file) {
  const form = new FormData();
  form.append('file', file);
  return http.post('/ai/asr/transcribe', form, { headers: { 'Content-Type': 'multipart/form-data' } }).then((r) => r.data);
}

export function aiTtsStatus() {
  return http.get('/ai/tts/status').then((r) => r.data);
}

export function extractVideoKeyframes(file) {
  const form = new FormData();
  form.append('file', file);
  return http.post('/ai/video/keyframes', form, { headers: { 'Content-Type': 'multipart/form-data' } }).then((r) => r.data);
}
