package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * 知识库历史快照实体
 *
 * @Description 每次编辑/回滚知识条目前，把当时的内容拷贝进本表，形成版本链；
 *              回滚 = 取历史快照写回主表（含 V2 结构化字段与步骤快照）。
 *              只存内容快照，不建与 KnowledgeBase 的 JPA 关联映射，
 *              避免 cascade 误删历史（历史必须只增不改）。
 *              对应 knowledge_history 表。
 * @Author 闵娟
 * @Date 2026-11-17
 * @Version 2.0
 */
@Entity
@Table(name = "knowledge_history")
@Data
public class KnowledgeHistory {

    /** 主键 ID（数据库自增） */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 关联知识 ID（逻辑关联 knowledge_base.id，不用外键/级联） */
    @Column(name = "knowledge_id", nullable = false)
    private Long knowledgeId;

    /** 编辑前的标题 */
    @Column(name = "title", length = 100)
    private String title;

    /** 编辑前的问题（故障现象） */
    @Column(name = "question", nullable = false, length = 255)
    private String question;

    /** 编辑前的答案（自助解决方案） */
    @Column(name = "answer", nullable = false, columnDefinition = "TEXT")
    private String answer;

    /** 编辑前的审核状态 */
    @Column(name = "review_status", nullable = false, length = 20)
    private String reviewStatus;

    /** 操作人 ID（逻辑关联 user.id，取自 AuthContext 当前登录人） */
    @Column(name = "operator_id", nullable = false)
    private Long operatorId;

    /** V2 快照：关键词 */
    @Column(name = "keyword", length = 100)
    private String keyword;

    /** V2 快照：故障类别 ID */
    @Column(name = "category_id")
    private Long categoryId;

    /* ---------- V2 结构化快照（旧快照这些列为 NULL，回滚时保持兼容） ---------- */

    /** V2 快照：设备类型（如空调 / 热水器 / 电路），旧快照为 NULL */
    @Column(name = "equipment_type", length = 50)
    private String equipmentType;

    /** V2 快照：故障类型（如不制冷 / 不出热水），旧快照为 NULL */
    @Column(name = "fault_type", length = 80)
    private String faultType;

    /** V2 快照：归一化症状描述，旧快照为 NULL */
    @Column(name = "symptom", columnDefinition = "TEXT")
    private String symptom;

    /** V2 快照：同义词 JSON 数组（如 ["空调不凉","吹的是热风"]），旧快照为 NULL */
    @Column(name = "synonyms", columnDefinition = "JSON")
    private String synonyms;

    /** V2 快照：可能原因 JSON 数组，旧快照为 NULL */
    @Column(name = "possible_causes", columnDefinition = "JSON")
    private String possibleCauses;

    /** V2 快照：安全等级 LOW / MEDIUM / HIGH，旧快照为 NULL */
    @Column(name = "safety_level", length = 20)
    private String safetyLevel;

    /** V2 快照：是否允许学生自行简单自检（NULL = 未知），旧快照为 NULL */
    @Column(name = "self_check_allowed")
    private Boolean selfCheckAllowed;

    /** V2 快照：达到什么条件必须报修，旧快照为 NULL */
    @Column(name = "report_condition", columnDefinition = "TEXT")
    private String reportCondition;

    /** V2 快照：知识内容版本号（与主表 content_version 对应），旧快照为 NULL */
    @Column(name = "content_version")
    private Integer contentVersion;

    /** 步骤快照（JSON 数组），回滚时恢复 knowledge_step */
    @Column(name = "steps_json", columnDefinition = "JSON")
    private String stepsJson;

    /** 快照生成时间（即编辑/回滚发生时刻） */
    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;

    /** 快照记录最后修改时间（历史只增不改，通常与 gmt_create 相同） */
    @Column(name = "gmt_modified")
    private LocalDateTime gmtModified;
}
