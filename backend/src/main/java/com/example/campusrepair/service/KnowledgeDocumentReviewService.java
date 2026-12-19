package com.example.campusrepair.service;

import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;

/**
 * 分块审核（V1 文档解析链路第 5 步）。
 *
 * <p>管理员可编辑/删除单块、逐块通过或拒绝；文档级审核通过后进入 INDEXING，
 * 由索引阶段完成向量与 BM25 写入。被删除或拒绝的块不进入索引。
 */
public interface KnowledgeDocumentReviewService {

    /** 编辑分块（写入 edited_content，重置索引状态为 PENDING，需重新审核） */
    KbDocumentChunk updateChunk(Long documentId, Long chunkId, String content);

    /** 删除分块（标记 DELETED + REJECTED，不进入索引） */
    void deleteChunk(Long documentId, Long chunkId);

    /** 单块审核：approved=true 通过，false 拒绝 */
    void reviewChunk(Long documentId, Long chunkId, boolean approved);

    /** 文档级审核：通过后进入 INDEXING；拒绝则文档 REJECTED */
    KbDocument submitReview(Long documentId, boolean approved);
}
