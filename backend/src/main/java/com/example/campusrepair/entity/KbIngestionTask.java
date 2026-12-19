package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 文档解析与索引任务（失败恢复 / 断点续跑）。
 */
@Entity
@Table(name = "kb_ingestion_task")
@Data
public class KbIngestionTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "document_id", nullable = false)
    private Long documentId;

    /** WAITING / PROCESSING / SUCCESS / FAILED */
    @Column(name = "task_status", nullable = false, length = 20)
    private String taskStatus = "WAITING";

    /** PARSE / CHUNK / EMBED / VECTOR_INDEX / BM25_INDEX */
    @Column(name = "stage", nullable = false, length = 20)
    private String stage = "PARSE";

    @Column(name = "progress", nullable = false)
    private Integer progress = 0;

    @Column(name = "total_chunks", nullable = false)
    private Integer totalChunks = 0;

    @Column(name = "processed_chunks", nullable = false)
    private Integer processedChunks = 0;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    /** 幂等键，重试不重复计数 */
    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Column(name = "retry_count", nullable = false)
    private Integer retryCount = 0;

    @Column(name = "max_retry", nullable = false)
    private Integer maxRetry = 3;

    /** 重启恢复时判活 */
    @Column(name = "heartbeat")
    private LocalDateTime heartbeat;

    /** 当前抢占执行者 ID（实例 + 执行令牌） */
    @Column(name = "worker_id", length = 128)
    private String workerId;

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
