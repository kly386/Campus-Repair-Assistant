package com.example.campusrepair.service.diagnosis;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.entity.DiagnosisSession;
import com.example.campusrepair.service.DiagnosisRules;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 诊断模式解析器（规则 + 历史状态 + 检索结果，第一版）
 */
@Component
public class DiagnosisModeResolver {

    public DiagnosisMode resolve(String question,
                                 List<DiagnosisResult.Match> matches,
                                 List<DiagnosisSession> history,
                                 DiagnosisContext ctx) {
        if (ctx.isEmergency()) {
            return DiagnosisMode.REPAIR_REDIRECT;
        }
        if (ctx.isClosing() || ctx.isOffTopic() || ctx.isNeedsContext()) {
            return DiagnosisMode.KNOWLEDGE_QA; // 引擎走固定文案分支
        }
        if (ctx.isTriedBefore()) {
            return DiagnosisMode.REPAIR_REDIRECT;
        }
        if (ctx.isRepairRecommended()) {
            return DiagnosisMode.REPAIR_REDIRECT;
        }
        boolean hasMatches = matches != null && !matches.isEmpty();
        boolean hasHistory = history != null && !history.isEmpty();
        boolean followUp = DiagnosisRules.isFollowUp(question);

        if (!hasMatches) {
            // 无知识命中：维修相关但无法可靠判断 -> 报修分流；否则按原有兜底
            return DiagnosisRules.isRepairRelated(question) ? DiagnosisMode.REPAIR_REDIRECT : DiagnosisMode.KNOWLEDGE_QA;
        }

        if (ctx.isLowConfidence()) {
            // 低置信度仍可给参考，但模式标记为引导诊断/报修倾向；由引擎决定是否强制转报修
            return hasHistory ? DiagnosisMode.OPERATION_GUIDANCE : DiagnosisMode.GUIDED_DIAGNOSIS;
        }

        if (hasHistory && (followUp || hasCollectedInfo(ctx))) {
            return DiagnosisMode.OPERATION_GUIDANCE;
        }

        // 有明确故障且有知识命中：进入引导诊断
        if (DiagnosisRules.isRepairRelated(question)) {
            return DiagnosisMode.GUIDED_DIAGNOSIS;
        }

        // 普通知识咨询（有匹配知识但不是明确故障报修场景）
        return DiagnosisMode.KNOWLEDGE_QA;
    }

    private boolean hasCollectedInfo(DiagnosisContext ctx) {
        return ctx.getCollectedSlots() != null && !ctx.getCollectedSlots().isEmpty();
    }
}
