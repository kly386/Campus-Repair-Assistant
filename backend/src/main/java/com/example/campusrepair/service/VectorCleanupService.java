package com.example.campusrepair.service;

import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbVectorCleanupTask;

import java.util.Collection;

/**
 * 向量清理补偿任务服务。
 */
public interface VectorCleanupService {

    /** 文档停用后入队/复用清理任务（幂等 key：cleanup:doc:{documentId}:offline） */
    KbVectorCleanupTask enqueueOfflineCleanup(Long documentId);

    /** 旧版本/失效 chunk 向量清理入队（幂等 key 由调用方生成，通常与发布同事务） */
    KbVectorCleanupTask enqueueStaleCleanup(Long documentId, String idempotencyKey,
                                            Collection<String> vectorIds);

    /** 立即尝试执行指定清理任务（失败不抛异常，留给调度器重试） */
    boolean processTask(Long taskId);

    /** 尝试处理某文档当前 WAITING 的清理任务（发布/重建索引提交后调用，失败留给调度器重试） */
    int processPendingForDocument(Long documentId);

    /** 永久删除前同步清理文档向量；失败时抛出异常，调用方不得删除权威记录 */
    default void purgeDocumentVectors(KbDocument document) {
        throw new UnsupportedOperationException("永久删除需要支持同步向量清理");
    }

    /** 扫描并处理可重试/失活的清理任务，返回处理数量 */
    int processRetryableTasks(int limit);
}
