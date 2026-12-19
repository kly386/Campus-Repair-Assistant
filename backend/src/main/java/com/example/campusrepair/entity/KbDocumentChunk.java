package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 文档解析分块（RAG 一等检索单元）。
 *
 * <p>与 {@code knowledge_base} 的人工结构化知识区分：本表只存从原始文档解析出的片段，
 * 通过 documentId + pageNumber + sectionTitle 支持来源追踪。
 */
@Entity
@Table(name = "kb_document_chunk")
@Data
public class KbDocumentChunk {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "document_id", nullable = false)
    private Long documentId;

    @Column(name = "document_version", nullable = false)
    private Integer documentVersion;

    @Column(name = "chunk_index", nullable = false)
    private Integer chunkIndex;

    @Column(name = "chunk_content", nullable = false, columnDefinition = "TEXT")
    private String chunkContent;

    /** 管理员编辑后的文本，检索时优先使用 */
    @Column(name = "edited_content", columnDefinition = "TEXT")
    private String editedContent;

    /** 分块内容哈希，用于幂等 upsert */
    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    @Column(name = "page_number")
    private Integer pageNumber;

    @Column(name = "section_title", length = 255)
    private String sectionTitle;

    /** Chroma 向量 ID：kbdoc:{chunkId}:{modelVersion} */
    @Column(name = "vector_id", length = 128)
    private String vectorId;

    /** ACTIVE / INACTIVE / DELETED */
    @Column(name = "chunk_status", nullable = false, length = 20)
    private String chunkStatus = "ACTIVE";

    /** PENDING / APPROVED / REJECTED */
    @Column(name = "review_status", nullable = false, length = 20)
    private String reviewStatus = "PENDING";

    /** PENDING / READY / FAILED / SKIPPED */
    @Column(name = "vector_index_status", nullable = false, length = 20)
    private String vectorIndexStatus = "PENDING";

    /** PENDING / READY / FAILED / SKIPPED */
    @Column(name = "bm25_index_status", nullable = false, length = 20)
    private String bm25IndexStatus = "PENDING";

    /** 向量索引失败原因（chunk 级独立记录） */
    @Column(name = "vector_index_error", length = 500)
    private String vectorIndexError;

    @Column(name = "token_count")
    private Integer tokenCount;

    @Column(name = "model_version", length = 50)
    private String modelVersion;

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
