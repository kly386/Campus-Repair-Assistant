package com.example.campusrepair.service.impl;

import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/**
 * 文档入库任务幂等 key 与内容哈希工具。
 *
 * <p>幂等键是入库管道防重复的核心：parseKey 保证同一文档版本只有一个解析任务，
 * indexKey 以“文档+版本+标题+模型+已审核分块内容指纹”保证同一索引状态重复提交复用同一任务，
 * 内容/标题/模型任一变化即生成新 key 触发重建。工具方法（effectiveContent/sha256/truncate）
 * 供解析、审核、索引各阶段统一计算分块有效内容与摘要。
 */
public final class IngestionTaskKeys {

    private IngestionTaskKeys() {
    }

    /**
     * 解析任务幂等 key：文档 + 版本，构成 "parse:{documentId}:v{version}"。
     * 同一文档版本重复上传/重试都命中同一行，配合 kb_ingestion_task.idempotency_key 唯一索引防重。
     *
     * @param documentId 文档 id
     * @param version 文档版本，null 按 1 处理
     * @return 解析任务幂等键
     */
    public static String parseKey(Long documentId, Integer version) {
        int v = version == null ? 1 : version;
        return "parse:" + documentId + ":v" + v;
    }

    /**
     * 索引任务幂等 key：文档 + 版本 + 索引文本/模型/已审核分块指纹。
     * 同一索引状态重复提交生成同一 key；内容/标题/模型变化后生成新 key。
     */
    public static String indexKey(KbDocument document, List<KbDocumentChunk> approvedChunks) {
        StringBuilder sb = new StringBuilder();
        sb.append("doc=").append(document.getId())
                .append("|version=").append(document.getVersion() == null ? 1 : document.getVersion())
                .append("|name=").append(document.getDocumentName() == null ? "" : document.getDocumentName())
                .append("|model=").append(document.getModelVersion() == null ? "" : document.getModelVersion());
        if (approvedChunks != null) {
            for (KbDocumentChunk chunk : approvedChunks) {
                sb.append("|chunk=").append(chunk.getId())
                        .append(',').append(chunk.getChunkIndex())
                        .append(',').append(chunk.getContentHash() == null ? "" : chunk.getContentHash())
                        .append(',').append(chunk.getSectionTitle() == null ? "" : chunk.getSectionTitle())
                        .append(',').append(sha256(effectiveContent(chunk)));
            }
        }
        String fingerprint = sha256(sb.toString()).substring(0, 32);
        int v = document.getVersion() == null ? 1 : document.getVersion();
        return "index:" + document.getId() + ":v" + v + ":" + fingerprint;
    }

    /**
     * 取分块参与索引的有效内容：优先编辑后的 edited_content，否则原始 chunk_content。
     * 审核阶段改写内容后，索引幂等键随之变化，从而触发向量重建。
     */
    static String effectiveContent(KbDocumentChunk chunk) {
        String edited = chunk.getEditedContent();
        return edited != null && !edited.isBlank() ? edited : (chunk.getChunkContent() == null ? "" : chunk.getChunkContent());
    }

    /**
     * UTF-8 文本的 SHA-256 十六进制摘要（null 按空串处理），
     * 用于分块 content_hash 与索引幂等键指纹。
     */
    public static String sha256(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 截断到指定长度，避免超长错误信息写爆 kb_ingestion_task.error_message。
     *
     * @param text 原文，null 原样返回
     * @param max 最大字符数
     * @return 不超过 max 的文本
     */
    public static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
