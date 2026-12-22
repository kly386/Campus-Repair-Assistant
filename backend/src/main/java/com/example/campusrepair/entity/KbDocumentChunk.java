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

    /** 主键 ID（数据库自增） */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 所属文档 ID（逻辑关联 kb_document.id，不建 JPA 关联映射） */
    @Column(name = "document_id", nullable = false)
    private Long documentId;

    /** 所属文档的版本号（与 kb_document.version 对应，便于按版本回查分块） */
    @Column(name = "document_version", nullable = false)
    private Integer documentVersion;

    /** 分块在文档内的序号，从 0 开始，决定展示顺序 */
    @Column(name = "chunk_index", nullable = false)
    private Integer chunkIndex;

    /** 解析得到的原始分块文本 */
    @Column(name = "chunk_content", nullable = false, columnDefinition = "TEXT")
    private String chunkContent;

    /** 管理员编辑后的文本，检索时优先使用 */
    @Column(name = "edited_content", columnDefinition = "TEXT")
    private String editedContent;

    /** 分块内容哈希，用于幂等 upsert */
    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    /** 分块起始页码（解析无法定位页码时为空），配合章节标题做来源追踪 */
    @Column(name = "page_number")
    private Integer pageNumber;

    /** 所属章节标题（解析无法识别时为空），用于来源追踪展示 */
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

    /** 分块 token 数（解析时统计，用于长度控制与用量估算） */
    @Column(name = "token_count")
    private Integer tokenCount;

    /** 该分块向量所用的 Embedding 模型版本（与 vectorId 绑定） */
    @Column(name = "model_version", length = 50)
    private String modelVersion;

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
