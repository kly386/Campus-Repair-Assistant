package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 知识库原始文档（RAG 文档解析链路，MySQL 为权威记录）。
 *
 * <p>原始文件存 MinIO，本表保存元数据与状态；解析分块见 {@link KbDocumentChunk}，
 * 解析/索引任务见 {@link KbIngestionTask}。
 */
@Entity
@Table(name = "kb_document")
@Data
public class KbDocument {

    /** 主键 ID（数据库自增） */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 原始上传文件名（含扩展名），仅作展示 */
    @Column(name = "document_name", nullable = false, length = 255)
    private String documentName;

    /** 文件扩展名（取自上传文件名后缀），如 pdf / docx / txt */
    @Column(name = "file_type", nullable = false, length = 20)
    private String fileType;

    /** MinIO objectKey */
    @Column(name = "file_path", nullable = false, length = 512)
    private String filePath;

    /** SHA-256 文件哈希，用于重复上传检测 */
    @Column(name = "file_hash", nullable = false, length = 64)
    private String fileHash;

    /** 故障类别 ID（逻辑关联 repair_category.id，可空，用于按类别筛选文档） */
    @Column(name = "category_id")
    private Long categoryId;

    /** 上传人用户 ID（逻辑关联 user.id） */
    @Column(name = "upload_user_id", nullable = false)
    private Long uploadUserId;

    /** UPLOADED/PARSING/CHUNKED/REVIEWING/INDEXING/PUBLISHED/REJECTED/FAILED/OFFLINE */
    @Column(name = "document_status", nullable = false, length = 20)
    private String documentStatus = "UPLOADED";

    /** 文档版本号：同一 file_hash 血缘内从 1 开始递增，重复上传新版本时 +1 */
    @Column(name = "version", nullable = false)
    private Integer version = 1;

    /** Embedding 模型版本，与向量 ID 绑定 */
    @Column(name = "model_version", nullable = false, length = 50)
    private String modelVersion;

    /** 已生成的分块数量（解析分块完成后回填） */
    @Column(name = "chunk_count", nullable = false)
    private Integer chunkCount = 0;

    /** 是否为该文件血缘的当前版本；仅发布事务置 true，上传/审核阶段保持 false */
    @Column(name = "current_version_flag", nullable = false)
    private Boolean currentVersionFlag = false;

    /** 乐观锁版本，手动 CAS */
    @Column(name = "lock_version", nullable = false)
    private Integer lockVersion = 0;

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
