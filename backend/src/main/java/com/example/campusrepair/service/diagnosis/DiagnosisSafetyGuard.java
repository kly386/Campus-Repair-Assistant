package com.example.campusrepair.service.diagnosis;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.service.DiagnosisRules;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 诊断安全闸门：模型生成前执行
 */
@Component
public class DiagnosisSafetyGuard {

    public record SafetyDecision(boolean blocked, boolean repairRedirect, String message, String reason) {
        public static SafetyDecision allow() {
            return new SafetyDecision(false, false, null, null);
        }
        public static SafetyDecision block(String message, String reason) {
            return new SafetyDecision(true, true, message, reason);
        }
    }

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

    private String repairMessage(DiagnosisContext context, String prefix) {
        StringBuilder message = new StringBuilder(prefix)
                .append("请联系宿管并提交报修工单，由专业维修人员处理。");
        if (context.getReportCondition() != null && !context.getReportCondition().isBlank()) {
            message.append("知识库报修条件：").append(context.getReportCondition().trim());
        }
        return message.toString();
    }
}
