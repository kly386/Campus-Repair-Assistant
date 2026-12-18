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

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "document_name", nullable = false, length = 255)
    private String documentName;

    @Column(name = "file_type", nullable = false, length = 20)
    private String fileType;

    /** MinIO objectKey */
    @Column(name = "file_path", nullable = false, length = 512)
    private String filePath;

    /** SHA-256 文件哈希，用于重复上传检测 */
    @Column(name = "file_hash", nullable = false, length = 64)
    private String fileHash;

    @Column(name = "category_id")
    private Long categoryId;

    @Column(name = "upload_user_id", nullable = false)
    private Long uploadUserId;

    /** UPLOADED/PARSING/CHUNKED/REVIEWING/INDEXING/PUBLISHED/REJECTED/FAILED/OFFLINE */
    @Column(name = "document_status", nullable = false, length = 20)
    private String documentStatus = "UPLOADED";

    @Column(name = "version", nullable = false)
    private Integer version = 1;

    /** Embedding 模型版本，与向量 ID 绑定 */
    @Column(name = "model_version", nullable = false, length = 50)
    private String modelVersion;

    @Column(name = "chunk_count", nullable = false)
    private Integer chunkCount = 0;

    @Column(name = "current_version_flag", nullable = false)
    private Boolean currentVersionFlag = false;

    /** 乐观锁版本，手动 CAS */
    @Column(name = "lock_version", nullable = false)
    private Integer lockVersion = 0;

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
