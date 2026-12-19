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

public interface KbVectorCleanupTaskRepository extends JpaRepository<KbVectorCleanupTask, Long> {

    Optional<KbVectorCleanupTask> findByIdempotencyKey(String idempotencyKey);

    List<KbVectorCleanupTask> findByDocumentIdAndTaskStatusOrderByIdAsc(Long documentId, String taskStatus);

    long deleteByDocumentId(Long documentId);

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
