package com.example.campusrepair.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * 知识库结构化操作步骤
 *
 * @Description 一条知识可包含多步；步骤有固定顺序、风险标记和专业人员边界。
 *              不映射 JPA 关联到 KnowledgeBase，避免 cascade 误删/误加载，
 *              通过 knowledge_id 逻辑关联。
 * @Author 闵娟
 * @Date 2026-12-01
 * @Version 1.0
 */
@Entity
@Table(name = "knowledge_step")
@Data
public class KnowledgeStep {

    /** 主键 ID（数据库自增） */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 所属知识条目 ID（逻辑关联 knowledge_base.id） */
    @Column(name = "knowledge_id", nullable = false)
    private Long knowledgeId;

    /** 步骤顺序，从 1 开始 */
    @Column(name = "step_order", nullable = false)
    private Integer stepOrder;

    /** 操作或观察说明 */
    @Column(name = "instruction", nullable = false, columnDefinition = "TEXT")
    private String instruction;

    /** 如何判断该步骤是否改善问题 */
    @Column(name = "success_criteria", columnDefinition = "TEXT")
    private String successCriteria;

    /** 步骤风险等级：LOW / MEDIUM / HIGH */
    @Column(name = "risk_level", length = 20)
    private String riskLevel;

    /** 是否必须由专业人员处理（true 时学生端不得作为自行操作展示） */
    @Column(name = "requires_professional", nullable = false)
    private Boolean requiresProfessional;

    /** 记录创建时间 */
    @Column(name = "gmt_create")
    private LocalDateTime gmtCreate;

    /** 最后修改时间 */
    @Column(name = "gmt_modified")
    private LocalDateTime gmtModified;
}
