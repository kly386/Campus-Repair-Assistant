package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 向量清理补偿任务（文档停用或旧版本切换后的 Chroma 删除补偿）。
 */
@Entity
@Table(name = "kb_vector_cleanup_task")
@Data
public class KbVectorCleanupTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "document_id", nullable = false)
    private Long documentId;

    /** OFFLINE / STALE */
    @Column(name = "cleanup_type", nullable = false, length = 20)
    private String cleanupType = "OFFLINE";

    @Column(name = "idempotency_key", nullable = false, length = 160)
    private String idempotencyKey;

    /** 待删除 vectorId 快照，按换行分隔 */
    @Column(name = "payload", columnDefinition = "TEXT")
    private String payload;

    /** WAITING / PROCESSING / SUCCESS / FAILED */
    @Column(name = "task_status", nullable = false, length = 20)
    private String taskStatus = "WAITING";

    @Column(name = "retry_count", nullable = false)
    private Integer retryCount = 0;

    @Column(name = "max_retry", nullable = false)
    private Integer maxRetry = 5;

    @Column(name = "worker_id", length = 128)
    private String workerId;

    @Column(name = "heartbeat")
    private LocalDateTime heartbeat;

    @Column(name = "next_retry_at")
    private LocalDateTime nextRetryAt;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "start_time")
    private LocalDateTime startTime;

    @Column(name = "finish_time")
    private LocalDateTime finishTime;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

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
