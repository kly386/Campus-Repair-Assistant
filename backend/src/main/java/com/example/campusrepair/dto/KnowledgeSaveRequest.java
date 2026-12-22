package com.example.campusrepair.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 知识条目新增/编辑请求体
 *
 * @Description 管理员端创建与编辑共用。审核状态、来源、帮助数、来源工单等由服务端
 *              控制，不接受前端传入（防止越权直改审核状态）。
 *              V2 增加结构化字段；第一阶段新字段允许为空，旧接口原有字段继续兼容。
 *              对应接口：POST /api/knowledge 与 PUT /api/knowledge/{id}（均需 knowledge:manage）。
 *              校验：keyword / question / answer @NotBlank，长字段按 @Size 限长，
 *              steps 经 @Valid 级联校验 KnowledgeStepDTO。
 * @Author 闵娟
 * @Date 2026-11-17
 * @Version 2.0
 */
@Data
public class KnowledgeSaveRequest {

    /** 标题（可空） */
    @Size(max = 100, message = "标题不能超过 100 字")
    private String title;

    /** 关键词（检索与去重用） */
    @NotBlank(message = "关键词不能为空")
    @Size(max = 100, message = "关键词不能超过 100 字")
    private String keyword;

    /** 问题（故障现象） */
    @NotBlank(message = "问题不能为空")
    @Size(max = 255, message = "问题不能超过 255 字")
    private String question;

    /** 答案（自助解决方案） */
    @NotBlank(message = "答案不能为空")
    private String answer;

    /** 故障类别 ID（可空 = 未归类） */
    private Long categoryId;

    /* ---------- V2 结构化字段（可选，兼容旧数据） ---------- */

    @Size(max = 50, message = "设备类型不能超过 50 字")
    private String equipmentType;

    @Size(max = 80, message = "故障类型不能超过 80 字")
    private String faultType;

    private String symptom;

    /** 口语同义表达，前端传字符串数组，服务端序列化为 JSON 存储 */
    private List<@Size(max = 100, message = "单条同义表达不能超过 100 字") String> synonyms;

    /** 可能原因 */
    private List<@Size(max = 500, message = "单条原因不能超过 500 字") String> possibleCauses;

    /** 安全等级：LOW / MEDIUM / HIGH */
    private String safetyLevel;

    /** 是否允许学生做简单观察或检查 */
    private Boolean selfCheckAllowed;

    /** 必须报修的条件 */
    private String reportCondition;

    /** 结构化操作步骤 */
    @Valid
    private List<KnowledgeStepDTO> steps;
}
