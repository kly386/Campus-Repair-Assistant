package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 文档解析与索引任务（失败恢复 / 断点续跑）。
 *
 * <p>文档上传后生成入库任务，PARSE → CHUNK → EMBED → VECTOR_INDEX → BM25_INDEX
 * 各阶段通过更新本表的 stage/progress/processedChunks 实现幂等与进度追踪。
 * 任务由 worker 抢占执行（claimWaiting/claimStaleForRecovery），心跳超时的任务
 * 可被恢复任务接管重试，超过 max_retry 则进入 FAILED 终态。
 */
@Entity
@Table(name = "kb_ingestion_task")
@Data
public class KbIngestionTask {

    /** 主键 ID（数据库自增） */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 所属文档 ID（逻辑关联 kb_document.id） */
    @Column(name = "document_id", nullable = false)
    private Long documentId;

    /** WAITING / PROCESSING / SUCCESS / FAILED */
    @Column(name = "task_status", nullable = false, length = 20)
    private String taskStatus = "WAITING";

    /** PARSE / CHUNK / EMBED / VECTOR_INDEX / BM25_INDEX */
    @Column(name = "stage", nullable = false, length = 20)
    private String stage = "PARSE";

    /** 当前阶段进度百分比（0~100） */
    @Column(name = "progress", nullable = false)
    private Integer progress = 0;

    /** 本次任务需要处理的分块总数（分块阶段结束后回填） */
    @Column(name = "total_chunks", nullable = false)
    private Integer totalChunks = 0;

    /** 已处理完的分块数（随心跳推进，与 totalChunks 一起反映整体进度） */
    @Column(name = "processed_chunks", nullable = false)
    private Integer processedChunks = 0;

    /** 最近一次失败原因（成功后清空） */
    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    /** 幂等键，重试不重复计数 */
    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    /** 已重试次数（每次失活被接管时 +1） */
    @Column(name = "retry_count", nullable = false)
    private Integer retryCount = 0;

    /** 最大重试次数，超过后任务被置为 FAILED 终态（默认 3） */
    @Column(name = "max_retry", nullable = false)
    private Integer maxRetry = 3;

    /** 重启恢复时判活 */
    @Column(name = "heartbeat")
    private LocalDateTime heartbeat;

    /** 当前抢占执行者 ID（实例 + 执行令牌） */
    @Column(name = "worker_id", length = 128)
    private String workerId;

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
