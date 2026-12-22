package com.example.campusrepair.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 知识详情 DTO（稳定前端契约）
 *
 * @Description 不直接暴露 JPA Entity。包含结构化维修知识、步骤、审核与索引状态。
 *              学生端详情如需隐藏专业步骤，应由服务层按权限过滤后再返回。
 *              对应接口：GET /api/knowledge/admin/{id}（管理端）。
 * @Author 闵娟
 * @Date 2026-12-01
 * @Version 1.0
 */
@Data
public class KnowledgeDetailDTO {
    private Long id;
    private String title;
    private String keyword;
    private String question;
    private String answer;
    private Long categoryId;
    private String source;
    private Long sourceOrderId;
    private Integer helpful;
    private String reviewStatus;
    private Boolean isDeleted;

    private String equipmentType;
    private String faultType;
    private String symptom;
    private List<String> synonyms;
    private List<String> possibleCauses;
    private String safetyLevel;
    private Boolean selfCheckAllowed;
    private String reportCondition;
    private Integer contentVersion;
    private String indexStatus;
    private LocalDateTime indexModifiedAt;

    private LocalDateTime gmtCreate;
    private LocalDateTime gmtModified;

    private List<KnowledgeStepDTO> steps;
}
