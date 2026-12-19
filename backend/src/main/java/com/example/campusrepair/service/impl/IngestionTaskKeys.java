package com.example.campusrepair.service.impl;

import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/**
 * 文档入库任务幂等 key 与内容哈希工具。
 */
public final class IngestionTaskKeys {

    private IngestionTaskKeys() {
    }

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

    static String effectiveContent(KbDocumentChunk chunk) {
        String edited = chunk.getEditedContent();
        return edited != null && !edited.isBlank() ? edited : (chunk.getChunkContent() == null ? "" : chunk.getChunkContent());
    }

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

    public static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
