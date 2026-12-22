package com.example.campusrepair.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 知识步骤 DTO（录入/详情共用）
 *
 * @Description id 仅用于编辑回显，不作为客户端指定主键的依据；
 *              服务端按 knowledgeId + stepOrder 重建步骤。
 *              作为 KnowledgeSaveRequest.steps 的元素参与 @Valid 级联校验，
 *              instruction / successCriteria 受 @Size 限长。
 * @Author 闵娟
 * @Date 2026-12-01
 * @Version 1.0
 */
@Data
public class KnowledgeStepDTO {

    /** 编辑回显用；新增可空 */
    private Long id;

    /** 步骤顺序（可空则按数组顺序自动编号） */
    private Integer stepOrder;

    /** 操作或观察说明 */
    @Size(max = 2000, message = "步骤说明不能超过 2000 字")
    private String instruction;

    /** 如何判断该步骤是否改善问题 */
    @Size(max = 1000, message = "成功判据不能超过 1000 字")
    private String successCriteria;

    /** 风险等级：LOW / MEDIUM / HIGH */
    private String riskLevel;

    /** 是否必须由专业人员处理 */
    private Boolean requiresProfessional;
}
