package com.example.campusrepair.repository;

import com.example.campusrepair.entity.KbVectorCleanupTask;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 向量清理补偿任务数据访问
 *
 * <p>与入库任务类似，提供带状态/所有权条件的原子 UPDATE（抢占、重试、终态流转），
 * 由清理调度器扫描 findRetryable 拿候选再逐个抢占，失败按 nextRetryAt 退避重试，
 * 达到 max_retry 后进入 FAILED；WHERE 条件保证多实例并发下只有抢占者能改状态。
 */
public interface KbVectorCleanupTaskRepository extends JpaRepository<KbVectorCleanupTask, Long> {

    /** 按幂等键取任务：同一文档同一场景（下线/旧版本）只生成一条任务，重复触发时复用 */
    Optional<KbVectorCleanupTask> findByIdempotencyKey(String idempotencyKey);

    /** 某文档指定状态的清理任务（文档操作前检查是否还有 WAITING/PROCESSING/FAILED 残留） */
    List<KbVectorCleanupTask> findByDocumentIdAndTaskStatusOrderByIdAsc(Long documentId, String taskStatus);

    /** 删除某文档的全部清理任务（文档彻底删除时清理，物理删除） */
    long deleteByDocumentId(Long documentId);

    /** 扫描可执行任务：到点的 WAITING 任务，或心跳超时的失活 PROCESSING 任务（清理调度器的候选池） */
    @Query("""
            SELECT t FROM KbVectorCleanupTask t
            WHERE (t.taskStatus = 'WAITING'
                   AND (t.nextRetryAt IS NULL OR t.nextRetryAt <= :now))
               OR (t.taskStatus = 'PROCESSING'
                   AND (t.heartbeat IS NULL OR t.heartbeat < :staleBefore))
            ORDER BY t.id ASC
            """)
    List<KbVectorCleanupTask> findRetryable(@Param("now") LocalDateTime now,
                                            @Param("staleBefore") LocalDateTime staleBefore);

    /** 原子抢占到点的 WAITING 任务（返回 1 的执行者是唯一赢家），进入 PROCESSING */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbVectorCleanupTask t
            SET t.taskStatus = 'PROCESSING',
                t.workerId = :workerId,
                t.heartbeat = :now,
                t.startTime = COALESCE(t.startTime, :now),
                t.finishTime = NULL,
                t.errorMessage = NULL
            WHERE t.id = :taskId
              AND t.taskStatus = 'WAITING'
              AND (t.nextRetryAt IS NULL OR t.nextRetryAt <= :now)
            """)
    int claimWaiting(@Param("taskId") Long taskId,
                     @Param("workerId") String workerId,
                     @Param("now") LocalDateTime now);

    /** 原子抢占心跳超时的失活 PROCESSING 任务（仅 retry_count < max_retry），并把重试计数 +1 */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbVectorCleanupTask t
            SET t.taskStatus = 'PROCESSING',
                t.workerId = :workerId,
                t.heartbeat = :now,
                t.startTime = COALESCE(t.startTime, :now),
                t.finishTime = NULL,
                t.errorMessage = NULL,
                t.retryCount = t.retryCount + 1
            WHERE t.id = :taskId
              AND t.taskStatus = 'PROCESSING'
              AND (t.heartbeat IS NULL OR t.heartbeat < :staleBefore)
              AND t.retryCount < t.maxRetry
            """)
    int claimStaleForRetry(@Param("taskId") Long taskId,
                           @Param("workerId") String workerId,
                           @Param("now") LocalDateTime now,
                           @Param("staleBefore") LocalDateTime staleBefore);

    /** 心跳超时且已达最大重试的失活任务原子进入 FAILED 终态（不再重试） */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbVectorCleanupTask t
            SET t.taskStatus = 'FAILED',
                t.workerId = NULL,
                t.heartbeat = :now,
                t.finishTime = :now,
                t.retryCount = t.retryCount + 1,
                t.errorMessage = :reason
            WHERE t.id = :taskId
              AND t.taskStatus = 'PROCESSING'
              AND (t.heartbeat IS NULL OR t.heartbeat < :staleBefore)
              AND t.retryCount >= t.maxRetry
            """)
    int exhaustStale(@Param("taskId") Long taskId,
                     @Param("now") LocalDateTime now,
                     @Param("staleBefore") LocalDateTime staleBefore,
                     @Param("reason") String reason);

    /** 本次执行失败但还有重试机会：回到 WAITING 并按 nextRetryAt 退避，重试计数 +1（仅持有者可改） */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbVectorCleanupTask t
            SET t.taskStatus = 'WAITING',
                t.workerId = NULL,
                t.nextRetryAt = :nextRetryAt,
                t.errorMessage = :reason,
                t.retryCount = t.retryCount + 1
            WHERE t.id = :taskId
              AND t.taskStatus = 'PROCESSING'
              AND t.workerId = :workerId
              AND t.retryCount + 1 < t.maxRetry
            """)
    int markWaitingRetry(@Param("taskId") Long taskId,
                         @Param("workerId") String workerId,
                         @Param("nextRetryAt") LocalDateTime nextRetryAt,
                         @Param("reason") String reason);

    /** 本次执行失败且已无重试机会（或非重试类失败）：由持有者直接置为 FAILED 终态 */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbVectorCleanupTask t
            SET t.taskStatus = 'FAILED',
                t.workerId = NULL,
                t.finishTime = :now,
                t.errorMessage = :reason,
                t.retryCount = t.retryCount + 1
            WHERE t.id = :taskId
              AND t.taskStatus = 'PROCESSING'
              AND t.workerId = :workerId
            """)
    int markFailed(@Param("taskId") Long taskId,
                   @Param("workerId") String workerId,
                   @Param("now") LocalDateTime now,
                   @Param("reason") String reason);

    /** 清理成功收尾：PROCESSING → SUCCESS，清空错误信息并释放 worker（仅持有者可改） */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbVectorCleanupTask t
            SET t.taskStatus = 'SUCCESS',
                t.workerId = NULL,
                t.heartbeat = :now,
                t.finishTime = :now,
                t.errorMessage = NULL
            WHERE t.id = :taskId
              AND t.taskStatus = 'PROCESSING'
              AND t.workerId = :workerId
            """)
    int finishSuccess(@Param("taskId") Long taskId,
                      @Param("workerId") String workerId,
                      @Param("now") LocalDateTime now);

    /** 把 WAITING/FAILED 的任务重置回 WAITING 并清空重试计数（文档侧重新触发清理时复用同一条任务） */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbVectorCleanupTask t
            SET t.taskStatus = 'WAITING',
                t.workerId = NULL,
                t.retryCount = 0,
                t.nextRetryAt = :now,
                t.errorMessage = NULL,
                t.finishTime = NULL
            WHERE t.id = :taskId
              AND t.taskStatus IN ('WAITING', 'FAILED')
            """)
    int resetToWaiting(@Param("taskId") Long taskId,
                       @Param("now") LocalDateTime now);
}
