package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * 知识库条目实体（RAG 检索源）。
 *
 * <p>同时存放人工录入（MANUAL）与工单回流（ORDER）两类知识条目；V2 起补充
 * 结构化诊断字段（设备 / 故障 / 症状 / 同义词 / 原因 / 安全等级 / 自检 / 报修条件）。
 * 排序步骤内容存于 knowledge_step 表，历史版本快照存于 knowledge_history 表；
 * embedding 列仅为旧数据兼容保留，实际向量存放在 Chroma，检索时按 index_status 判断索引状态。
 */
@Entity
@Table(name = "knowledge_base")
@Data
public class KnowledgeBase {

    /** 主键 ID（数据库自增） */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Optional title for display. */
    @Column(name = "title", length = 100)
    private String title;

    /** Keyword (required), used for dedupe/matching. */
    @Column(name = "keyword", nullable = false, length = 100)
    private String keyword;

    /** Question (required). */
    @Column(name = "question", nullable = false, length = 255)
    private String question;

    /** Answer (required). */
    @Column(name = "answer", nullable = false, columnDefinition = "TEXT")
    private String answer;

    /** Category ID (logical FK to repair_category.id). */
    @Column(name = "category_id")
    private Long categoryId;

    /** Source: MANUAL / ORDER. */
    @Column(name = "source", nullable = false, length = 20)
    private String source;

    /** Source order ID when source=ORDER. */
    @Column(name = "source_order_id")
    private Long sourceOrderId;

    /** Helpful count (incremented atomically by repository). */
    @Column(name = "helpful", nullable = false)
    private Integer helpful;

    /** Review status: PENDING/APPROVED/REJECTED/OFFLINE. */
    @Column(name = "review_status", nullable = false, length = 20)
    private String reviewStatus;

    /** Legacy embedding blob (not exposed to API). */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "embedding", columnDefinition = "BLOB")
    private byte[] embedding;

    /** Soft delete flag: false=active, true=deleted. */
    @Column(name = "is_deleted", nullable = false)
    private Boolean isDeleted;

    /* ---------- V2 structured diagnosis fields ---------- */

    /** Equipment type (e.g. air conditioner / water heater / circuit). */
    @Column(name = "equipment_type", length = 50)
    private String equipmentType;

    /** Fault type (e.g. not cooling / no hot water). */
    @Column(name = "fault_type", length = 80)
    private String faultType;

    /** Normalized symptom description. */
    @Column(name = "symptom", columnDefinition = "TEXT")
    private String symptom;

    /** Synonyms JSON string, e.g. ["空调不凉","吹的是热风"]. */
    @Column(name = "synonyms", columnDefinition = "JSON")
    private String synonyms;

    /** Possible causes JSON string. */
    @Column(name = "possible_causes", columnDefinition = "JSON")
    private String possibleCauses;

    /** Safety level: LOW / MEDIUM / HIGH. */
    @Column(name = "safety_level", length = 20)
    private String safetyLevel;

    /** Whether user can do simple self-check (null = unknown). */
    @Column(name = "self_check_allowed")
    private Boolean selfCheckAllowed;

    /** Condition when user must report for repair. */
    @Column(name = "report_condition", columnDefinition = "TEXT")
    private String reportCondition;

    /** Knowledge content version (increment on edit/rollback). */
    @Column(name = "content_version", nullable = false)
    private Integer contentVersion;

    /** Index status: PENDING / READY / FAILED. */
    @Column(name = "index_status", length = 20)
    private String indexStatus;

    /** Last index success/failure time. */
    @Column(name = "index_modified_at")
    private LocalDateTime indexModifiedAt;

    /** 记录创建时间 */
    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;

    /** 最后修改时间（编辑、审核、索引状态变化时更新） */
    @Column(name = "gmt_modified")
    private LocalDateTime gmtModified;
}
