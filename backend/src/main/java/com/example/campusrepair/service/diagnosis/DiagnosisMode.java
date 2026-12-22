package com.example.campusrepair.service.diagnosis;

/**
 * 诊断模式
 *
 * 自助诊断链路的输出档位：由 DiagnosisModeResolver 结合规则词表、会话历史与检索命中判定，
 * DiagnosisEngine 再按模式选择系统提示词分支与固定兜底文案，最后写进 diagnosis_session
 * 和 SSE 的 meta/done 事件回给前端渲染。
 * 四档对应四种处理策略：知识咨询直接作答、引导诊断一次只追一个关键问题、
 * 操作指导基于已收集槽位给学生可做的自检步骤、报修分流停止自助处理转人工。
 */
public enum DiagnosisMode {
    /** 普通知识咨询：直接回答 */
    KNOWLEDGE_QA,
    /** 明确故障：引导式诊断，一次一个关键问题 */
    GUIDED_DIAGNOSIS,
    /** 用户补充信息后：结合已确认信息给操作指导 */
    OPERATION_GUIDANCE,
    /** 高风险/低置信度/无法判断：转报修 */
    REPAIR_REDIRECT
}
