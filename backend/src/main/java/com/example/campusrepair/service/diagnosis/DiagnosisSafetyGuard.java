package com.example.campusrepair.service.diagnosis;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.service.DiagnosisRules;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 诊断安全闸门：模型生成前执行
 *
 * 自助诊断链路的"能不能让学生自己动手"最后一道关：DiagnosisEngine 组装完 DiagnosisContext、
 * 即将进入回答分支之前调用 check，任一条件命中即 blocked，引擎会把模式强制改成 REPAIR_REDIRECT，
 * 并用这里给出的固定安全文案替换模型输出（烫伤/触电/燃气等高危故障一律拦截转人工）。
 * 三级判定依次为：高危关键词 → 知识库禁止自检 → 命中知识安全等级 HIGH；判定纯规则、不走模型。
 * 只拦截不改写检索结果，reason 供日志与排查定位拦截原因。
 */
@Component
public class DiagnosisSafetyGuard {

    /**
     * 安全判定结果。
     *
     * @param blocked        是否拦截：true 时引擎改走固定安全文案，不再让模型自由发挥
     * @param repairRedirect 是否同时分流报修（block() 恒为 true，allow() 为 false）
     * @param message        给学生看的拦截文案，allow 时为 null
     * @param reason         拦截原因码（EMERGENCY_KEYWORD / SELF_CHECK_DISABLED / HIGH_SAFETY_KNOWLEDGE）
     */
    public record SafetyDecision(boolean blocked, boolean repairRedirect, String message, String reason) {
        public static SafetyDecision allow() {
            return new SafetyDecision(false, false, null, null);
        }
        public static SafetyDecision block(String message, String reason) {
            return new SafetyDecision(true, true, message, reason);
        }
    }

    /**
     * 执行安全检查，必须在模型生成之前调用。
     *
     * @param question 学生本轮原话，用于高危词判定（含否定式识别，见 DiagnosisRules.isEmergency）
     * @param matches  本轮知识命中，用于读取 safetyLevel / selfCheckAllowed 等安全字段
     * @param context  本轮上下文，可为 null（首轮尚未回填时按放行处理）
     * @return 安全判定结果；放行返回 allow()，拦截返回带文案和原因码的 block()
     */
    public SafetyDecision check(String question, List<DiagnosisResult.Match> matches, DiagnosisContext context) {
        if (DiagnosisRules.isEmergency(question)) {
            return SafetyDecision.block(
                    "这个问题涉及用电或用水安全，请不要自行处理！建议立即提交报修工单，由专业维修师傅上门检查，同时联系宿管说明情况。",
                    "EMERGENCY_KEYWORD");
        }
        if (context != null && Boolean.FALSE.equals(context.getSelfCheckAllowed())) {
            return SafetyDecision.block(
                    repairMessage(context, "知识库标记该问题不适合自行检查。"),
                    "SELF_CHECK_DISABLED");
        }
        // 高风险知识命中：不向学生输出自行维修步骤，直接引导报修
        if (matches != null && !matches.isEmpty()) {
            if (context != null && "HIGH".equalsIgnoreCase(context.getSafetyLevel())) {
                return SafetyDecision.block(
                        repairMessage(context,
                                "这个问题可能存在安全风险，我不能给你自行维修步骤。请联系宿管并提交报修工单，由专业维修人员处理。"),
                        "HIGH_SAFETY_KNOWLEDGE");
            }
        }
        return SafetyDecision.allow();
    }

    /** 拼转报修文案：统一收口"联系宿管+报修工单"的落点，知识库写了报修条件就一并带上 */
    private String repairMessage(DiagnosisContext context, String prefix) {
        StringBuilder message = new StringBuilder(prefix)
                .append("请联系宿管并提交报修工单，由专业维修人员处理。");
        if (context.getReportCondition() != null && !context.getReportCondition().isBlank()) {
            message.append("知识库报修条件：").append(context.getReportCondition().trim());
        }
        return message.toString();
    }
}
