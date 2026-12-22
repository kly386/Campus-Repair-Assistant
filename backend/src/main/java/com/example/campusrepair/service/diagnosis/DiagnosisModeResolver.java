package com.example.campusrepair.service.diagnosis;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.entity.DiagnosisSession;
import com.example.campusrepair.service.DiagnosisRules;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 诊断模式解析器（规则 + 历史状态 + 检索结果，第一版）
 *
 * 自助诊断链路的"分诊台"：位于知识检索之后、回答生成之前，DiagnosisEngine 组装好
 * DiagnosisContext 后调用 resolve，得到四档模式之一，再由引擎据此选提示词分支与固定文案。
 * 判定按固定优先级短路：安全/转报修类状态位 > 收尾等固定文案状态位 > 无知识命中 >
 * 低置信度 > 有历史或已收集信息 > 是否明确故障词。
 * 纯规则实现、不走模型，保证同一输入两次判定结果一致。
 */
@Component
public class DiagnosisModeResolver {

    /**
     * 判定本轮诊断模式。
     *
     * @param question 学生本轮原话（未追加图片上下文）
     * @param matches  本轮知识命中（已经是相关性门控之后的结果）
     * @param history  本会话历史轮次；换话题后引擎会传空表，从而走"首轮"分支
     * @param ctx      本轮上下文，其 emergency / closing / repairRecommended 等状态位优先于词表判定
     * @return 四档诊断模式之一；不抛异常，判不出来时兜底 KNOWLEDGE_QA
     */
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
        // 「试过但没改善」不代表必须报修：学生可能只是试了最简单的办法。
        // 继续走引导/操作指导，让大模型结合已收集的信息给出下一步，而不是一律劝退报修。
        if (ctx.isRepairRecommended()) {
            // 上一轮已明确建议报修或知识库禁止自检：直接分流报修，不再自己接话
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
            // 已有对话轮次且答过追问/收过槽位：结合已确认信息给操作指导，不再从头问起
            return DiagnosisMode.OPERATION_GUIDANCE;
        }

        // 有明确故障且有知识命中：进入引导诊断
        if (DiagnosisRules.isRepairRelated(question)) {
            return DiagnosisMode.GUIDED_DIAGNOSIS;
        }

        // 普通知识咨询（有匹配知识但不是明确故障报修场景）
        return DiagnosisMode.KNOWLEDGE_QA;
    }

    /** 是否已收集到至少一个信息槽：有槽位说明前面问过，模式上按"接着给指导"处理 */
    private boolean hasCollectedInfo(DiagnosisContext ctx) {
        return ctx.getCollectedSlots() != null && !ctx.getCollectedSlots().isEmpty();
    }
}
