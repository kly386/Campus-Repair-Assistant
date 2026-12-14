package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * Knowledge base entity (RAG source).
 *
 * <p>Stores manual and order-derived knowledge entries. V2 adds structured diagnosis
 * fields (equipment/fault/symptom/synonyms/causes/safety/self-check/report condition).
 * Step content is stored in knowledge_step table. Embedding column is legacy/compat only.
 */
@Entity
@Table(name = "knowledge_base")
@Data
public class KnowledgeBase {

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

    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;

    @Column(name = "gmt_modified")
    private LocalDateTime gmtModified;
}
