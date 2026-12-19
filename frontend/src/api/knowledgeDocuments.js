import http from './http';

/**
 * 知识库文档管理接口（管理员，权限码 knowledge:manage）。
 *
 * 覆盖上传、异步解析、分块预览/编辑/审核、文档级审核与停用。
 * 返回值统一为后端 ApiResponse：{ code, message, data }。
 */

export function listDocuments(params) {
  return http.get('/knowledge/documents', { params }).then((r) => r.data);
}

export function getDocument(id) {
  return http.get(`/knowledge/documents/${id}`).then((r) => r.data);
}

export function uploadDocument(file, categoryId, onProgress) {
  const form = new FormData();
  form.append('file', file);
  return http.post('/knowledge/documents', form, {
    params: categoryId ? { categoryId } : {},
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 120000,
    onUploadProgress: (event) => {
      if (onProgress && event.total) {
        onProgress(Math.round((event.loaded * 100) / event.total));
      }
    }
  }).then((r) => r.data);
}

export function parseDocument(id) {
  return http.post(`/knowledge/documents/${id}/parse`).then((r) => r.data);
}

export function listDocumentChunks(id) {
  return http.get(`/knowledge/documents/${id}/chunks`).then((r) => r.data);
}

export function updateDocumentChunk(documentId, chunkId, content) {
  return http.put(`/knowledge/documents/${documentId}/chunks/${chunkId}`, { content }).then((r) => r.data);
}

export function deleteDocumentChunk(documentId, chunkId) {
  return http.delete(`/knowledge/documents/${documentId}/chunks/${chunkId}`).then((r) => r.data);
}

export function reviewDocumentChunk(documentId, chunkId, approved) {
  return http.post(`/knowledge/documents/${documentId}/chunks/${chunkId}/review`, { approved })
    .then((r) => r.data);
}

export function reviewDocument(id, approved) {
  return http.post(`/knowledge/documents/${id}/review`, { approved }).then((r) => r.data);
}

export function offlineDocument(id) {
  return http.post(`/knowledge/documents/${id}/offline`).then((r) => r.data);
}

export function enableDocument(id) {
  return http.post(`/knowledge/documents/${id}/enable`).then((r) => r.data);
}

export function retryDocumentIndex(id) {
  return http.post(`/knowledge/documents/${id}/index/retry`).then((r) => r.data);
}

export function deleteDocument(id) {
  return http.delete(`/knowledge/documents/${id}`).then((r) => r.data);
}
