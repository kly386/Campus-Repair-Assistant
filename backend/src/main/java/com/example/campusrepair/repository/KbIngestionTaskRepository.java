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

/**
 * 文档入库任务数据访问
 *
 * <p>除常规查询外，提供一组带状态/所有权条件的原子 UPDATE（抢占、心跳、
 * 终态流转、重置），全部用 WHERE 条件做乐观并发控制：返回 1 才算抢占/流转成功，
 * 避免多实例 worker 同时执行同一任务或重复计数。
 */
public interface KbIngestionTaskRepository extends JpaRepository<KbIngestionTask, Long> {

    /** 某文档最近一次入库任务（按 ID 倒序取第一条） */
    Optional<KbIngestionTask> findFirstByDocumentIdOrderByIdDesc(Long documentId);

    /** 某文档最近一次处于指定状态的任务（如取最近一次 FAILED 展示失败原因） */
    Optional<KbIngestionTask> findFirstByDocumentIdAndTaskStatusOrderByIdDesc(Long documentId, String taskStatus);

    /** 某文档指定状态的全部任务（WAITING/PROCESSING 判断是否有任务在跑，防重复提交） */
    List<KbIngestionTask> findByDocumentIdAndTaskStatusOrderByIdDesc(Long documentId, String taskStatus);

    /** 删除某文档的全部入库任务（文档删除时级联清理，物理删除） */
    long deleteByDocumentId(Long documentId);

    /** 按幂等键取任务：同一文档同一版本的解析/索引阶段只创建一条任务，重试时复用 */
    Optional<KbIngestionTask> findByIdempotencyKey(String idempotencyKey);

    /** 按状态升序取任务（先入队的先执行，供队列扫描取候选） */
    List<KbIngestionTask> findByTaskStatusOrderByIdAsc(String taskStatus);

    /** 找出心跳超时的失活 PROCESSING 任务，交由恢复任务接管（重启/宕机场景） */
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

    /**
     * 任务成功收尾：PROCESSING → SUCCESS，写入进度 100 与结束时间并释放 worker。
     * WHERE 带 workerId 所有权校验，返回 0 表示任务已被他人接管，本次收尾应放弃。
     */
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

    /**
     * 任务失败收尾：PROCESSING → FAILED，记录失败阶段/进度/原因并累加重试计数、释放 worker。
     * 带 workerId 所有权校验，返回 0 表示任务已被他人接管。
     */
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
