package com.example.campusrepair.service;

import com.example.campusrepair.entity.KbIngestionTask;

/**
 * 文档索引与发布（V1 文档解析链路第 6 步）。
 *
 * <p>负责把审核通过的分块写入向量库、计算 BM25 状态、清理旧版本向量，
 * 并在所有已启用通道 READY/SKIPPED 后把文档置为 PUBLISHED。</p>
 *
 * <p>幂等性：向量 ID 为 kbdoc:{chunkId}:{modelVersion}，重复执行只会覆盖同一 ID，
 * 不会产生重复向量；READY 且 content_hash/model_version 未变化的分块会跳过；
 * 清理失败仅记日志，检索侧以 MySQL 状态为准。</p>
 */
public interface DocumentIndexService {

    /** 异步索引（审核通过后触发）；返回新建或复用的任务，唯一键冲突返回已有任务 */
    KbIngestionTask submitIndex(Long documentId);

    /**
     * 异步重建索引（已发布文档的索引文本变更后使用）。
     *
     * <p>先完成嵌入与写入并回读校验，全部通过才保持 PUBLISHED；校验失败保留原状态与旧向量，
     * 不先删除旧向量。</p>
     */
    KbIngestionTask submitReindex(Long documentId);

    /** 显式重试失败索引，或重新启用文档时重建索引 */
    KbIngestionTask retryIndex(Long documentId);

    /** 后台恢复已抢占的任务（由恢复调度器调用，复用现有执行器） */
    void submitRecoveredTask(Long taskId, String workerId);

    /**
     * 同步索引。
     *
     * @return 文档是否已发布（PUBLISHED）
     */
    boolean indexDocument(Long documentId);

    /** 清理某文档所有版本的向量（停用/删除时调用）；失败不抛异常 */
    void removeDocumentVectors(Long documentId);
}
