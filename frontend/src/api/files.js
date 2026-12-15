import http from './http';

/**
 * 小文件批量上传：一次请求提交多个文件
 * @param {File[]} files 文件数组
 * @param {number|null} orderId 关联工单
 */
export function batchUpload(files, orderId) {
  const form = new FormData();
  files.forEach((f) => form.append('files', f));
  return http.post('/files/batch-upload', form, {
    params: orderId === null ? {} : { orderId }
  }).then((r) => r.data);
}

/** 大文件分片第一步：初始化，拿 uploadId */
export function initMultipart(fileName, orderId) {
  return http
    .post('/files/multipart/init', null, {
      params: { fileName, ...(orderId === null ? {} : { orderId }) }
    })
    .then((r) => r.data);
}

/** 大文件分片第二步：传一支分片（index 从 1 起） */
export function uploadChunk(uploadId, index, chunk, onProgress) {
  const form = new FormData();
  form.append('chunk', chunk);
  return http.post(`/files/multipart/${uploadId}/${index}`, form, {
    onUploadProgress: onProgress
  }).then((r) => r.data);
}

/** 大文件分片第三步：合并（md5 可选，回传后供下次秒传命中） */
export function completeMultipart(uploadId, orderId, md5) {
  const params = {};
  if (orderId !== null) params.orderId = orderId;
  if (md5) params.md5 = md5;
  return http
    .post(`/files/multipart/${uploadId}/complete`, null, { params })
    .then((r) => r.data);
}

/**
 * 秒传检测：上传前用内容指纹询问服务端是否已有同一份文件
 * @param {string} md5 32 位十六进制 MD5
 * @param {string} fileName 文件名
 * @param {number|null} orderId 关联工单
 * @returns {Promise<{hit: boolean, file?: object, savedBytes?: number}>}
 */
export function checkInstant(md5, fileName, orderId) {
  return http
    .post('/files/instant/check', null, {
      params: { md5, fileName, ...(orderId === null ? {} : { orderId }) }
    })
    .then((r) => r.data);
}

/** 工单附件列表 */
export function listByOrder(orderId) {
  return http.get(`/files/order/${orderId}`).then((r) => r.data);
}

/** 单文件签名 URL */
export function getSignedUrl(fileId) {
  return http.get(`/files/${fileId}/url`).then((r) => r.data);
}

/**
 * 删除附件。
 * 方案二：复用 file:upload 权限（能上传即可删），后端仍校验只能删自己工单的文件；
 * 秒传共享 objectKey 的物理文件要等"无人引用"时才真正删除。
 * @param {number} fileId 文件记录 ID
 */
export function deleteFile(fileId) {
  return http.delete(`/files/${fileId}`).then((r) => r.data);
}

/** 批量下载 ZIP（浏览器直接流式下载） */
export function downloadZip(ids) {
  return http.get('/files/zip', { params: { ids: ids.join(',') }, responseType: 'blob' })
    .then((r) => {
      const url = URL.createObjectURL(r.data);
      const a = document.createElement('a');
      a.href = url;
      a.download = `campus-repair-files-${Date.now()}.zip`;
      a.click();
      URL.revokeObjectURL(url);
    });
}
