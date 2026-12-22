package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 向量清理补偿任务（文档停用或旧版本切换后的 Chroma 删除补偿）。
 *
 * <p>MySQL 侧状态变更成功但 Chroma 删除失败时，先落一行 WAITING 任务，
 * 由清理任务按 nextRetryAt 反复重试直至 SUCCESS，保证向量不残留。
 * idempotency_key 保证同一场景只生成一条任务；payload 快照待删向量 ID，
 * 避免重试期间文档再次变更导致删除对象漂移。
 */
@Entity
@Table(name = "kb_vector_cleanup_task")
@Data
public class KbVectorCleanupTask {

    /** 主键 ID（数据库自增） */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 目标文档 ID（逻辑关联 kb_document.id） */
    @Column(name = "document_id", nullable = false)
    private Long documentId;

    /** OFFLINE / STALE */
    @Column(name = "cleanup_type", nullable = false, length = 20)
    private String cleanupType = "OFFLINE";

    /** 幂等键：同一文档同一场景只生成一条任务，重复触发时复用已有任务 */
    @Column(name = "idempotency_key", nullable = false, length = 160)
    private String idempotencyKey;

    /** 待删除 vectorId 快照，按换行分隔 */
    @Column(name = "payload", columnDefinition = "TEXT")
    private String payload;

    /** WAITING / PROCESSING / SUCCESS / FAILED */
    @Column(name = "task_status", nullable = false, length = 20)
    private String taskStatus = "WAITING";

    /** 已重试次数（失活被接管或本次失败时 +1） */
    @Column(name = "retry_count", nullable = false)
    private Integer retryCount = 0;

    /** 最大重试次数，超过后进入 FAILED 终态（默认 5） */
    @Column(name = "max_retry", nullable = false)
    private Integer maxRetry = 5;

    /** 当前抢占执行者 ID（实例 + 执行令牌），带所有权校验的更新以它为条件 */
    @Column(name = "worker_id", length = 128)
    private String workerId;

    /** 最近一次心跳时间（带所有权校验），超时视为失活可被接管 */
    @Column(name = "heartbeat")
    private LocalDateTime heartbeat;

    /** 下次允许重试的时间，失败退避调度按它筛选待重试任务 */
    @Column(name = "next_retry_at")
    private LocalDateTime nextRetryAt;

    /** 最近一次失败原因（成功后清空） */
    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    /** 任务开始执行时间（首次抢占时写入） */
    @Column(name = "start_time")
    private LocalDateTime startTime;

    /** 任务结束时间（进入 SUCCESS/FAILED 终态时写入） */
    @Column(name = "finish_time")
    private LocalDateTime finishTime;

    /** 创建时间（@PrePersist 自动填充） */
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /** 更新时间（@PrePersist/@PreUpdate 自动维护） */
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @PrePersist
    void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
