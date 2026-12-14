package com.example.campusrepair.service.diagnosis;

/**
 * 诊断模式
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
