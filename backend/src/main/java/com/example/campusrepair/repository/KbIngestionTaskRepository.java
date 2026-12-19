package com.example.campusrepair.repository;

import com.example.campusrepair.entity.KbIngestionTask;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.transaction.annotation.Transactional;

public interface KbIngestionTaskRepository extends JpaRepository<KbIngestionTask, Long> {

    Optional<KbIngestionTask> findFirstByDocumentIdOrderByIdDesc(Long documentId);

    Optional<KbIngestionTask> findFirstByDocumentIdAndTaskStatusOrderByIdDesc(Long documentId, String taskStatus);

    List<KbIngestionTask> findByDocumentIdAndTaskStatusOrderByIdDesc(Long documentId, String taskStatus);

    long deleteByDocumentId(Long documentId);

    Optional<KbIngestionTask> findByIdempotencyKey(String idempotencyKey);

    List<KbIngestionTask> findByTaskStatusOrderByIdAsc(String taskStatus);

    @Query("""
            SELECT t FROM KbIngestionTask t
            WHERE t.taskStatus = 'PROCESSING'
              AND (t.heartbeat IS NULL OR t.heartbeat < :cutoff)
            ORDER BY t.id ASC
            """)
    List<KbIngestionTask> findStaleProcessing(@Param("cutoff") LocalDateTime cutoff);

    /**
     * 原子抢占 WAITING 任务；返回 1 的执行者是唯一赢家。
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbIngestionTask t
            SET t.taskStatus = 'PROCESSING',
                t.workerId = :workerId,
                t.heartbeat = :now,
                t.startTime = COALESCE(t.startTime, :now),
                t.finishTime = NULL,
                t.stage = :stage,
                t.errorMessage = NULL
            WHERE t.id = :taskId
              AND t.taskStatus = 'WAITING'
            """)
    int claimWaiting(@Param("taskId") Long taskId,
                     @Param("workerId") String workerId,
                     @Param("now") LocalDateTime now,
                     @Param("stage") String stage);

    /**
     * 原子抢占 heartbeat 超时的 PROCESSING 任务（仅 retry_count < max_retry），并重试计数 +1。
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbIngestionTask t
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
    int claimStaleForRecovery(@Param("taskId") Long taskId,
                              @Param("workerId") String workerId,
                              @Param("now") LocalDateTime now,
                              @Param("staleBefore") LocalDateTime staleBefore);

    /**
     * 超过最大重试的失活任务原子进入 FAILED 终态。
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbIngestionTask t
            SET t.taskStatus = 'FAILED',
                t.workerId = NULL,
                t.heartbeat = :now,
                t.finishTime = :now,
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

    /**
     * 心跳续期（带所有权校验）；返回 0 表示任务已被恢复/接管。
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbIngestionTask t
            SET t.heartbeat = :now,
                t.stage = :stage,
                t.progress = :progress,
                t.processedChunks = :processed
            WHERE t.id = :taskId
              AND t.taskStatus = 'PROCESSING'
              AND t.workerId = :workerId
            """)
    int touchHeartbeat(@Param("taskId") Long taskId,
                       @Param("workerId") String workerId,
                       @Param("now") LocalDateTime now,
                       @Param("stage") String stage,
                       @Param("progress") int progress,
                       @Param("processed") int processed);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbIngestionTask t
            SET t.taskStatus = 'SUCCESS',
                t.heartbeat = :now,
                t.finishTime = :now,
                t.progress = 100,
                t.processedChunks = :processed,
                t.totalChunks = :total,
                t.errorMessage = NULL,
                t.workerId = NULL
            WHERE t.id = :taskId
              AND t.taskStatus = 'PROCESSING'
              AND t.workerId = :workerId
            """)
    int finishSuccess(@Param("taskId") Long taskId,
                      @Param("workerId") String workerId,
                      @Param("now") LocalDateTime now,
                      @Param("processed") int processed,
                      @Param("total") int total);

    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbIngestionTask t
            SET t.taskStatus = 'FAILED',
                t.stage = :stage,
                t.progress = :progress,
                t.heartbeat = :now,
                t.finishTime = :now,
                t.errorMessage = :reason,
                t.retryCount = t.retryCount + 1,
                t.workerId = NULL
            WHERE t.id = :taskId
              AND t.taskStatus = 'PROCESSING'
              AND t.workerId = :workerId
            """)
    int finishFailure(@Param("taskId") Long taskId,
                      @Param("workerId") String workerId,
                      @Param("now") LocalDateTime now,
                      @Param("stage") String stage,
                      @Param("progress") int progress,
                      @Param("reason") String reason);

    /**
     * 显式重复提交/重建时，仅允许一个调用者把终态任务原子重置为 WAITING。
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE KbIngestionTask t
            SET t.taskStatus = 'WAITING',
                t.workerId = NULL,
                t.heartbeat = :now,
                t.finishTime = NULL,
                t.errorMessage = NULL,
                t.retryCount = 0
            WHERE t.id = :taskId
              AND t.taskStatus IN ('SUCCESS', 'FAILED')
              AND (t.taskStatus = 'SUCCESS' OR t.retryCount < t.maxRetry)
            """)
    int resetToWaiting(@Param("taskId") Long taskId,
                       @Param("now") LocalDateTime now);
}
