package com.example.campusrepair.service;

import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;

/**
 * 分块审核（V1 文档解析链路第 5 步）。
 *
 * <p>管理员可编辑/删除单块、逐块通过或拒绝；文档级审核通过后进入 INDEXING，
 * 由索引阶段完成向量与 BM25 写入。被删除或拒绝的块不进入索引。
 *
 * <p>位于入库管道第 5 步（人工审核）：输入为 CHUNKED/REVIEWING 状态的文档与分块，
 * 输出为审核后的 kb_document_chunk（PENDING/APPROVED/REJECTED）与文档状态变更。
 * 每次编辑/审核都会把分块索引状态重置为 PENDING 并 bump 文档 lock_version，
 * 审核失败（状态不允许、分块不存在）抛 ResponseStatusException，不涉及重试。
 */
public interface KnowledgeDocumentReviewService {

    /**
     * 编辑分块（写入 edited_content，重置索引状态为 PENDING，需重新审核）
     *
     * @param documentId 文档 id，须为 CHUNKED/REVIEWING
     * @param chunkId 分块 id，须属于该文档且未被删除
     * @param content 新内容（去首尾空白后非空）
     * @return 更新后的分块
     * @throws ResponseStatusException 404 文档/分块不存在；409 状态不可审核或分块已删除；400 内容为空
     * 副作用：重算 content_hash、review_status 回 PENDING，文档状态推进为 REVIEWING
     */
    KbDocumentChunk updateChunk(Long documentId, Long chunkId, String content);

    /**
     * 删除分块（标记 DELETED + REJECTED，不进入索引）
     *
     * @param documentId 文档 id，须为 CHUNKED/REVIEWING
     * @param chunkId 分块 id
     * @throws ResponseStatusException 404 文档/分块不存在；409 状态不可审核
     * 副作用：软删分块（chunk_status=DELETED），文档状态推进为 REVIEWING
     */
    void deleteChunk(Long documentId, Long chunkId);

    /**
     * 单块审核：approved=true 通过，false 拒绝
     *
     * @param documentId 文档 id，须为 CHUNKED/REVIEWING
     * @param chunkId 分块 id，已删除的块不可审核
     * @param approved true 置 APPROVED+ACTIVE；false 置 REJECTED+INACTIVE
     * @throws ResponseStatusException 404 文档/分块不存在；409 状态不可审核或分块已删除
     * 副作用：只改该分块并把文档状态推进为 REVIEWING，不触发文档级发布
     */
    void reviewChunk(Long documentId, Long chunkId, boolean approved);

    /**
     * 文档级审核：通过后进入 INDEXING；拒绝则文档 REJECTED
     *
     * @param documentId 文档 id，须为 CHUNKED/REVIEWING
     * @param approved true 批量通过 PENDING 分块并发布；false 全部拒绝
     * @return 更新后的 kb_document（INDEXING 或 REJECTED）
     * @throws ResponseStatusException 404 文档不存在；409 状态不可审核或没有可发布分块
     * 副作用：通过时 APPROVED 分块向量/BM25 索引状态重置 PENDING，
     *         索引任务由 DocumentIndexService.submitIndex 统一创建（不在此处生成幂等键）
     */
    KbDocument submitReview(Long documentId, boolean approved);
}
