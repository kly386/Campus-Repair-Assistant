package com.example.campusrepair.service.impl;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.entity.DiagnosisSession;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.KnowledgeStep;
import com.example.campusrepair.repository.DiagnosisSessionRepository;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.KnowledgeStepRepository;
import com.example.campusrepair.service.AbortException;
import com.example.campusrepair.service.AbortHandle;
import com.example.campusrepair.service.AbortRegistry;
import com.example.campusrepair.service.DiagnosisEventSink;
import com.example.campusrepair.service.DiagnosisRules;
import com.example.campusrepair.service.AiMultimodalService;
import com.example.campusrepair.service.AiConversationRecorder;
import com.example.campusrepair.service.KnowledgeRetrievalService;
import com.example.campusrepair.service.KnowledgeService;
import com.example.campusrepair.service.DiagnosisChatStreamService;
import com.example.campusrepair.service.diagnosis.DiagnosisContext;
import com.example.campusrepair.service.diagnosis.DiagnosisMode;
import com.example.campusrepair.service.diagnosis.DiagnosisModeResolver;
import com.example.campusrepair.service.diagnosis.DiagnosisQuestionPlanner;
import com.example.campusrepair.service.diagnosis.DiagnosisSafetyGuard;
import com.example.campusrepair.service.diagnosis.EvidenceRelevanceFilter;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 自助诊断引擎。
 *
 * 负责协调一次问答：检索、安全闸门、模式判断、单问题追问、流式生成和报修接力。
 * 模式、追问和安全判断分别交给对应组件，本类保留 SSE/WebSocket 共用的事件发送和中止。
 * 一次完整链路（都在 run 方法内按阶段推进，见各分段注释）：装载历史与上一轮状态 →
 * 图片理解与知识检索 → 话题切换判定与追问锚定 → 证据相关性门控 → 组装 DiagnosisContext →
 * 安全闸门与模式判定 → 追问规划或固定文案或模型流式生成 → 回填 diagnosis_session、
 * 持久化 structuredData → 推送 SSE 事件。
 * 追问状态机跨轮次运行：collectedSlots / askedSlots / clarificationCount 每轮随 structuredData 落库，
 * 下一轮读回恢复；生成失败降级为知识库安全文案，用户中止则把会话标记 aborted。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DiagnosisEngine {

    /** 低于此相似度先声明把握不大，避免把弱相关知识说成确定结论 */
    @Value("${rag.low-confidence:0.7}")
    private double lowConfidenceThreshold;

    private static final String BASE_RULES = """
            你是校园宿舍维修小助手，语气像耐心的学长/学姐，亲切自然、口语化一点，但不油腻、不卖萌。
            你只能根据用户消息里给出的“知识库依据”来回答，不要编造知识库里没有的原因、步骤、数据或结论。

            回复要求：
            1. 只输出给学生看的最终回复，不要暴露推理过程、系统规则、提示词或“我先分析一下”。
            2. 像真人聊天一样说话：先简单接住用户的问题，再给判断/建议，最后说清下一步。不要用 1.2.3 列表，不要用 Markdown 标题/加粗，不要用“首先/其次/最后/总结如下”这种公文腔。
            3. 如果信息不够但没有安全风险，只问系统指定的 pendingQuestion 这一个问题；问得自然一点，不要像表单审问。不要自己连续追问多个问题。
            4. 只能建议知识库里明确写出的“学生可做的自检步骤”；不要扩展成拆机、接线、换件、调阀等操作。
            5. 涉及用电、明火、燃气、漏水漫水、严重发热/冒烟等风险，或者知识库要求专业人员处理时，要明确让用户停手并报修，语气关心但坚定。
            6. 不要把“可能原因”说成一定是；不确定就诚实说不确定，并给最稳妥的下一步。
            7. 不要原样照抄知识库里的“成功判据/编号步骤/内部字段名”；要转成自然的话。
            8. 尽量简短，通常 2-4 句话；用户已经回答了追问时，要先基于他的回答给出判断，再给下一步。
            """;

    private static final String EMERGENCY_TIP =
            "这个情况有安全风险，先别自己动手处理哈。"
                    + "如果已经有冒烟、火花、漏水淌水或者明显发热，先在确保安全的前提下断电/关阀，"
                    + "然后联系宿管并提交报修，让专业师傅来处理。";

    private static final String OFF_TOPIC_TIP =
            "我这边主要帮你看宿舍报修相关的问题，比如空调、热水器、灯、门锁、网络、水管这些。"
                    + "你可以把具体是哪个设备、出了什么情况跟我说一句，我再帮你一起看看。";

    private static final String LOW_CONFIDENCE_TIP =
            "我先按你说的给个大概判断哈，信息还不算特别全，你参考着看。"
                    + "要是试了还不行，就别硬扛，直接报修更稳妥。";

    private static final String NEEDS_CONTEXT_TIP =
            "我有点没接上你上一句说的情况，怕误判。"
                    + "你再补充一下是哪个设备、现在具体什么现象（比如什么时候开始、有没有异响/漏水/不亮），我接着帮你看。";

    private static final String FOLLOW_UP_AFTER_REPAIR_TIP =
            "这个情况我刚才也看过了，继续自己折腾风险不小，也不太好判断。"
                    + "更稳妥的做法是直接提交报修，把你刚刚试过的情况和现象一起写上，方便师傅快点定位。";

    private static final String CLOSING_TIP = "好嘞，那你先这样试试。有变化的话随时跟我说；要是还没好，直接报修也行。";

    /** 检索结果全部被相关性门控过滤时的无命中兜底，明确区分“知识库结论”和“一般建议” */
    private static final String NO_RELEVANT_EVIDENCE_TIP =
            "我这边在知识库里暂时没找到和这个情况特别匹配的处理办法，下面的说法只能当一般性建议："
                    + "先别自己拆装或勉强处理；如果影响正常使用，或者出现松动、漏水、漏电等情况，"
                    + "直接联系宿管或提交报修会更稳妥。";
    /** 来源类型：文档分块（来自 kb_document_chunk） */
    private static final String SOURCE_DOCUMENT = "DOCUMENT_CHUNK";

    /** 漏水靠近插座/电器场景必须保留的安全提醒原句 */
    private static final String ELECTRICAL_WATER_SAFETY_PHRASE = "不要触碰积水中的电器或插头";

    private final KnowledgeService knowledgeService;
    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final DiagnosisChatStreamService chatStreamService;
    private final com.example.campusrepair.service.AiMultimodalService aiMultimodalService;
    private final DiagnosisSessionRepository diagnosisSessionRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KnowledgeStepRepository knowledgeStepRepository;
    private final AbortRegistry abortRegistry;
    private final DiagnosisModeResolver modeResolver;
    private final DiagnosisQuestionPlanner questionPlanner;
    private final DiagnosisSafetyGuard safetyGuard;
    private final AiConversationRecorder aiConversationService;
    private final ObjectMapper objectMapper;

    /** 流式生成在独立线程池执行，避免长连接占住 Tomcat / WS 线程 */
    private final ExecutorService executor = Executors.newFixedThreadPool(8, r -> {
        Thread t = new Thread(r, "diagnosis-stream");
        t.setDaemon(true);
        return t;
    });
    private final ConcurrentHashMap<Long, Semaphore> userSlots = new ConcurrentHashMap<>();
    private static final int MAX_CONCURRENT_PER_USER = 2;

    /** 应用关闭时回收诊断线程池：先温和等待 3 秒，仍未结束则强制中断，避免残留线程阻塞停机。 */
    @PreDestroy
    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(3, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    /** 提交一次诊断到后台线程执行；SSE 服务和 WS Handler 都只调这一个入口 */
    public void submit(Long userId, String question, String conversationId, DiagnosisEventSink sink) {
        submit(userId, question, conversationId, null, sink);
    }

    /**
     * 提交一次诊断到后台线程执行（可带图片附件）。
     *
     * 副作用：注册 AbortHandle 供前端中止本轮生成；按用户维度限流（每人最多 2 个并发，
     * 等 3 秒），拿不到配额直接推 error 事件并结束，不让请求悬挂。
     * 任务内的任何异常都转成 error 事件并 complete，保证 SSE/WS 连接一定收尾。
     */
    public void submit(Long userId, String question, String conversationId,
                       List<Long> attachmentIds, DiagnosisEventSink sink) {
        AbortHandle handle = abortRegistry.register(userId, conversationId);
        Semaphore sem = userSlots.computeIfAbsent(userId == null ? -1L : userId,
                k -> new Semaphore(MAX_CONCURRENT_PER_USER));
        boolean acquired = false;
        try {
            acquired = sem.tryAcquire(3, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        if (!acquired) {
            abortRegistry.remove(userId, conversationId, handle);
            sink.emit("error", Map.of("message", "当前提问太频繁，请稍后再试"));
            sink.complete();
            return;
        }
        final boolean acquiredFinal = acquired;
        executor.submit(() -> {
            try {
                run(userId, question, conversationId, attachmentIds, sink, handle);
            } catch (Throwable t) {
                log.error("diagnosis task crashed", t);
                try {
                    sink.emit("error", Map.of("message", "服务暂时不可用，请稍后再试"));
                } catch (Exception ignored) {}
                try { sink.complete(); } catch (Exception ignored) {}
            } finally {
                try {
                    abortRegistry.remove(userId, conversationId, handle);
                } finally {
                    if (acquiredFinal) {
                        sem.release();
                    }
                }
            }
        });
    }

    /** 不带附件的同步执行入口（测试/内部调用），委托给下方完整 run。 */
    public void run(Long userId, String question, String conversationId,
                    DiagnosisEventSink sink, AbortHandle abortHandle) {
        run(userId, question, conversationId, null, sink, abortHandle);
    }

    /**
     * 执行一次完整诊断（同步阻塞，由 submit 提交到线程池后调用）。
     *
     * 副作用：推 meta / delta / done（或 aborted / error）事件；回填 diagnosis_session 的
     * answer、matchedKbId、similarity；把助手消息与 structuredData 落库到 AI 会话表。
     * 用户中止时抛 AbortException 由本方法兜底：会话标记 aborted 并清空 answer。
     */
    public void run(Long userId, String question, String conversationId,
                    List<Long> attachmentIds,
                    DiagnosisEventSink sink, AbortHandle abortHandle) {
        String q = question == null ? "" : question.trim();
        if (q.isEmpty()) {
            sink.emit("error", Map.of("message", "问题不能为空"));
            sink.complete();
            return;
        }
        Long sessionId = null;
        Long aiConversationId = null;
        boolean userMessagePersisted = false;

        try {
            /* ---------- 阶段一：装载历史与上一轮状态，识别"这句是不是在回答我们的追问" ---------- */
            List<DiagnosisSession> history = loadHistory(userId, conversationId);
            Map<String, Object> previousAssistantState =
                    loadLatestAssistantState(userId, conversationId);
            Long previousKbId = previousMatchedKbId(previousAssistantState, history);
            KnowledgeBase previousKnowledge = previousKbId == null ? null
                    : knowledgeBaseRepository.findById(previousKbId)
                    .or(() -> knowledgeBaseRepository.findByIdAndIsDeletedFalse(previousKbId))
                    .orElse(null);
            String answeredPendingQuestion = answeredPendingQuestion(q, previousAssistantState);
            boolean answeredPendingEquipmentMention = answeredPendingQuestion != null
                    && pendingQuestionMentionsEquipment(q, previousAssistantState);
            boolean explicitDifferentEquipment = isTopicSwitched(q, previousAssistantState, previousKnowledge)
                    && !answeredPendingEquipmentMention;
            if (explicitDifferentEquipment) {
                answeredPendingQuestion = null;
            }
            /* ---------- 阶段二：图片理解 + 首轮知识检索（ask 内部会为本轮建 diagnosis_session 落库） ---------- */
            String imageContext = "";
            boolean imageNonRepair = false;
            try {
                AiMultimodalService.ImageInsight imageInsight = aiMultimodalService == null ? null
                        : aiMultimodalService.inspectImagesForDiagnosis(userId, attachmentIds, q);
                if (imageInsight != null) {
                    imageContext = imageInsight.context();
                    imageNonRepair = imageInsight.nonRepair();
                }
            } catch (Exception e) {
                log.warn("image context build failed, continue text-only: {}", e.getMessage());
            }
            String diagnosisQuestion = (imageContext == null || imageContext.isBlank()) ? q : (q + "\n\n" + imageContext);
            DiagnosisResult result = knowledgeService.ask(userId, diagnosisQuestion, conversationId, attachmentIds);
            sessionId = result.getSessionId();
            try {
                var userMessage = aiConversationService.appendUserMessage(
                        userId, conversationId, q, sessionId, attachmentIds);
                if (userMessage != null) {
                    aiConversationId = userMessage.getConversationId();
                    userMessagePersisted = true;
                }
            } catch (Exception e) {
                log.warn("保存诊断用户消息失败 conversationId={}: {}", conversationId, e.getMessage());
            }
            List<DiagnosisResult.Match> resolvedMatches = answeredPendingQuestion == null
                    ? result.getMatches() == null ? List.of() : result.getMatches()
                    : List.of();
            String fallback = result.getAnswer() == null ? "" : result.getAnswer();

            /* ---------- 阶段三：话题切换判定与追问锚定（用上一轮话题词补检索，避免"还是不行"这类短句偏航） ---------- */
            // Anchor follow-up answers (especially answers to our pending question) to previous KB context.
            // 上一轮走的是文档分块时没有 matchedKbId，但仍需保留话题（设备+故障）用于追问
            String latestPreviousQuestion = history.isEmpty() ? null : latestTurn(history).getQuestion();
            // 直接检索已经很有把握命中另一条知识时，也按新话题处理，避免被上一轮带偏。
            boolean directOnNewTopic = !resolvedMatches.isEmpty()
                    && resolvedMatches.get(0) != null
                    && resolvedMatches.get(0).getSimilarity() != null
                    && resolvedMatches.get(0).getSimilarity() >= 0.72
                    && previousKbId != null
                    && !previousKbId.equals(resolvedMatches.get(0).getId())
                    && (questionPlanner.detectEquipmentType(q) != null || q.length() > 18);
            boolean topicSwitched = explicitDifferentEquipment
                    || (answeredPendingQuestion == null && directOnNewTopic);
            if (topicSwitched) {
                answeredPendingQuestion = null;
            }
            List<DiagnosisSession> activeHistory = topicSwitched ? List.of() : history;
            Map<String, Object> activeAssistantState = topicSwitched ? Map.of() : previousAssistantState;
            KnowledgeBase prevKb = topicSwitched ? null : previousKnowledge;
            String previousQuestion = topicSwitched ? null : latestPreviousQuestion;

            // 换话题后，别再把上一轮的旧知识混进本轮参考里。
            if (topicSwitched && !resolvedMatches.isEmpty() && previousKbId != null) {
                List<DiagnosisResult.Match> fresh = resolvedMatches.stream()
                        .filter(m -> m != null && !previousKbId.equals(m.getId()))
                        .toList();
                if (fresh.size() != resolvedMatches.size()) {
                    resolvedMatches = fresh;
                    result.setMatches(resolvedMatches);
                    result.setEvidence(buildEvidence(resolvedMatches));
                }
            }
            boolean hasHistory = !activeHistory.isEmpty();
            boolean followUpPhrase = DiagnosisRules.isFollowUp(q);
            boolean closing = hasHistory && DiagnosisRules.isClosing(q) && !DiagnosisRules.isEmergency(q);
            boolean triedBefore = !closing && (DiagnosisRules.isTriedAndFailed(q)
                    || (!activeHistory.isEmpty() && Boolean.FALSE.equals(latestTurn(activeHistory).getIsSolved())
                    && answeredPendingQuestion == null
                    && !questionPlanner.isNotTriedAnswer(q)));
            boolean contextFollowUp = !closing && !triedBefore && hasHistory
                    && (followUpPhrase || answeredPendingQuestion != null);
            boolean needAnchor = !topicSwitched && !closing
                    && (previousKbId != null || (previousQuestion != null && !previousQuestion.isBlank()))
                    && (answeredPendingQuestion != null || contextFollowUp || looksLikeContextContinuation(q));
            if (needAnchor) {
                String augmentedQuestion = buildFollowUpAugmentedQuestion(q, prevKb, previousAssistantState);
                // 上一轮命中文档分块时没有知识条目可锚定，用上一轮原问题补回“漏水/插座”等话题词
                if (prevKb == null && previousQuestion != null && !previousQuestion.isBlank()) {
                    augmentedQuestion = previousQuestion + " " + augmentedQuestion;
                }
                if (answeredPendingQuestion != null && !answeredPendingQuestion.isBlank()) {
                    augmentedQuestion = augmentedQuestion + " " + answeredPendingQuestion;
                }
                List<DiagnosisResult.Match> augmented = knowledgeRetrievalService.search(augmentedQuestion, userId, conversationId, null);
                DiagnosisResult.Match currentTop = resolvedMatches.isEmpty() ? null : resolvedMatches.get(0);
                DiagnosisResult.Match augmentedTop = augmented.isEmpty() ? null : augmented.get(0);
                boolean currentIsPrevKb = currentTop != null && previousKbId != null
                        && previousKbId.equals(currentTop.getId());
                boolean augmentedHasPrevKb = previousKbId != null && augmented.stream()
                        .anyMatch(m -> m != null && previousKbId.equals(m.getId()));
                boolean currentConfident = currentTop != null && currentTop.getSimilarity() != null && currentTop.getSimilarity() >= 0.78;
                boolean shouldUseAugmented = false;
                if (answeredPendingQuestion != null) {
                    // User answered our question: keep context stable unless current is already confidently same KB.
                    shouldUseAugmented = !(currentIsPrevKb && currentConfident);
                } else {
                    shouldUseAugmented = !currentIsPrevKb && (augmentedHasPrevKb || currentTop == null || (currentTop.getSimilarity() != null && currentTop.getSimilarity() < 0.72));
                }
                if (shouldUseAugmented && !augmented.isEmpty()) {
                    // Prefer the previous KB entry if present in augmented results for follow-up answers.
                    DiagnosisResult.Match chosenTop = augmentedTop;
                    if (answeredPendingQuestion != null && augmentedHasPrevKb) {
                        for (DiagnosisResult.Match m : augmented) {
                            if (m != null && previousKbId.equals(m.getId())) { chosenTop = m; break; }
                        }
                    }
                    // If we still chose a different KB for an answered pending question but prev KB exists in augmented, keep prev.
                    resolvedMatches = augmented;
                    result.setMatches(resolvedMatches);
                    if (chosenTop != null) {
                        result.setCategoryId(chosenTop.getCategoryId());
                        result.setConfidenceScore(chosenTop.getSimilarity());
                        if (chosenTop.getAnswer() != null && !chosenTop.getAnswer().isBlank()) {
                            result.setAnswer(chosenTop.getAnswer());
                        }
                        // If answered pending question, ensure top is the chosenTop by moving it to front when needed.
                        if (answeredPendingQuestion != null && !resolvedMatches.isEmpty() && resolvedMatches.get(0) != null
                                && chosenTop.getId() != null && !chosenTop.getId().equals(resolvedMatches.get(0).getId())) {
                            List<DiagnosisResult.Match> reordered = new java.util.ArrayList<>();
                            reordered.add(chosenTop);
                            for (DiagnosisResult.Match m : resolvedMatches) {
                                if (m == null || (chosenTop.getId() != null && chosenTop.getId().equals(m.getId()))) continue;
                                reordered.add(m);
                            }
                            resolvedMatches = reordered;
                            result.setMatches(resolvedMatches);
                        }
                        result.setEvidence(buildEvidence(resolvedMatches));
                    }
                } else if (resolvedMatches.isEmpty() && !augmented.isEmpty()) {
                    resolvedMatches = augmented;
                    result.setMatches(resolvedMatches);
                    DiagnosisResult.Match top = resolvedMatches.get(0);
                    result.setCategoryId(top.getCategoryId());
                    result.setConfidenceScore(top.getSimilarity());
                    result.setAnswer(top.getAnswer());
                    result.setEvidence(buildEvidence(resolvedMatches));
                }
            }
            if (resolvedMatches.isEmpty() && answeredPendingQuestion != null && prevKb != null) {
                List<DiagnosisResult.Match> inherited = inheritPreviousKnowledge(result, activeHistory);
                if (!inherited.isEmpty()) {
                    resolvedMatches = inherited;
                }
            }

            /* ---------- 阶段四：证据相关性门控，低相关/跨领域证据不得进入 prompt、安全提醒与引用 ---------- */
            // 生成/证据层相关性门控：低相关跨领域分块和无关知识条目不得进入 prompt、安全提醒与 citations。
            // 只影响本轮诊断的生成与引用，不改变 KnowledgeRetrievalService / Reranker 的召回与排序。
            String relevanceQuery = buildRelevanceQuery(
                    diagnosisQuestion, previousQuestion, prevKb, activeAssistantState,
                    topicSwitched, answeredPendingQuestion, contextFollowUp || needAnchor);
            List<DiagnosisResult.Match> relevantMatches =
                    EvidenceRelevanceFilter.filter(relevanceQuery, resolvedMatches);
            if (relevantMatches.size() != resolvedMatches.size()) {
                DiagnosisResult.Match oldTop = resolvedMatches.isEmpty() ? null : resolvedMatches.get(0);
                resolvedMatches = relevantMatches;
                result.setMatches(resolvedMatches);
                result.setEvidence(buildEvidence(resolvedMatches));
                if (resolvedMatches.isEmpty()) {
                    result.setCategoryId(null);
                    result.setConfidenceScore(null);
                    result.setConfidenceLevel("NONE");
                    result.setAnswer(NO_RELEVANT_EVIDENCE_TIP);
                    result.setDiagnosisMode("REPAIR_REDIRECT");
                    result.setNextAction("REDIRECT_REPAIR");
                    fallback = NO_RELEVANT_EVIDENCE_TIP;
                } else {
                    DiagnosisResult.Match newTop = resolvedMatches.get(0);
                    result.setCategoryId(newTop.getCategoryId());
                    result.setConfidenceScore(newTop.getSimilarity());
                    if (newTop.getAnswer() != null && !newTop.getAnswer().isBlank()) {
                        result.setAnswer(newTop.getAnswer());
                    }
                    if (oldTop == null
                            || !Objects.equals(oldTop.getId(), newTop.getId())
                            || !Objects.equals(oldTop.getSourceType(), newTop.getSourceType())) {
                        result.setConfidenceLevel(null);
                    }
                    fallback = result.getAnswer() == null ? "" : result.getAnswer();
                }
            }

            /* ---------- 阶段五：本轮状态位判定（水电安全提醒 / 无上下文 / 已建议报修 / 离题 / 低置信度） ---------- */
            final List<DiagnosisResult.Match> matches = resolvedMatches;
            boolean electricalWaterAlert = !closing && matches != null && !matches.isEmpty()
                    && hasElectricalWaterSafety(matches)
                    && hasElectricalWaterContext(relevanceQuery);

            boolean needsContext = !closing && !triedBefore && !hasHistory
                    && matches.isEmpty() && followUpPhrase;
            // 上一轮已明确建议报修、且本轮不是在回答追问：不再自己接话，直接走报修分流文案
            boolean repairFollowUp = contextFollowUp && answeredPendingQuestion == null
                    && previousSuggestedRepair(activeHistory, activeAssistantState);
            // 闲聊判定：图片已判"与维修无关"时不算；出现维修词或有知识命中也不算
            boolean offTopic = !imageNonRepair && !closing && !needsContext && !contextFollowUp && !triedBefore
                    && !DiagnosisRules.isRepairRelated(q) && matches.isEmpty()
                    && !DiagnosisRules.isEmergency(q);
            Double topSimilarity = matches.isEmpty() ? null : matches.get(0).getSimilarity();
            // 置信度优先用相似度分档；LIKE 降级检索拿不到相似度时，只信检索侧明确给出的 LOW
            boolean lowConfidence = !closing && !offTopic && !needsContext
                    && !contextFollowUp && !triedBefore && !repairFollowUp
                    && !DiagnosisRules.isEmergency(q)
                    && (topSimilarity == null
                    ? "LOW".equalsIgnoreCase(result.getConfidenceLevel())
                    : topSimilarity < lowConfidenceThreshold);

            /* ---------- 阶段六：组装 DiagnosisContext，并从上一轮 structuredData 恢复槽位状态 ---------- */
            DiagnosisContext ctx = new DiagnosisContext();
            ctx.setTurnCount(activeHistory.size() + 1);
            ctx.setEmergency(DiagnosisRules.isEmergency(q));
            ctx.setClosing(closing);
            ctx.setTriedBefore(triedBefore);
            ctx.setNeedsContext(needsContext);
            ctx.setOffTopic(offTopic);
            ctx.setLowConfidence(lowConfidence);
            ctx.setTopSimilarity(topSimilarity);
            ctx.setRepairRecommended(repairFollowUp);
            Long previousKbIdForSlots = previousMatchedKbId(activeAssistantState, activeHistory);
            Long currentKbIdForSlots = matches.isEmpty() ? null : matches.get(0).getId();
            boolean sameTopicForSlots = previousKbIdForSlots != null
                    && (currentKbIdForSlots == null || previousKbIdForSlots.equals(currentKbIdForSlots));
            if (!topicSwitched
                    && (contextFollowUp || answeredPendingQuestion != null || sameTopicForSlots)) {
                restoreCollectedSlots(ctx, activeAssistantState);
                ctx.setClarificationCount(clarificationCount(activeAssistantState));
                if (ctx.getEquipmentType() == null) {
                    ctx.setEquipmentType(stateText(activeAssistantState, "equipmentType"));
                }
                if (ctx.getFaultType() == null) {
                    ctx.setFaultType(stateText(activeAssistantState, "faultType"));
                }
            }
            // 已经问过的槽位始终恢复：同一对话里同一问题不再原样重复，哪怕本轮换了说法或没正面回答。
            // 但换了新话题就清空，否则新设备会被上一轮的追问顺序带偏。
            if (!topicSwitched) {
                restoreAskedSlots(ctx, activeAssistantState);
            }
            if (!matches.isEmpty()) {
                ctx.setSelectedKnowledgeId(knowledgeIdOf(matches.get(0)));
            }
            questionPlanner.updateContext(ctx, q, activeHistory);
            questionPlanner.applyPendingAnswer(ctx, q, answeredPendingQuestion);
            KnowledgeBase topKnowledge = fillFromKnowledge(ctx, matches);
            List<KnowledgeStep> studentSteps = studentSteps(topKnowledge);
            if (isElectricHotWaterKnowledgeForOtherSource(ctx, matches, topKnowledge)) {
                studentSteps = List.of();
            }

            /* ---------- 阶段七：安全闸门 → 模式判定（闸门命中会强制切成报修分流） ---------- */
            DiagnosisSafetyGuard.SafetyDecision safety = safetyGuard.check(q, matches, ctx);
            if (safety.blocked()) {
                ctx.setEmergency(true);
                ctx.setRepairRecommended(true);
            }
            DiagnosisMode mode = modeResolver.resolve(q, matches, activeHistory, ctx);
            if (repairFollowUp || safety.blocked()) {
                // 闸门拦截或上一轮已建议报修：结果状态覆盖掉规则判定的模式
                mode = DiagnosisMode.REPAIR_REDIRECT;
            }
            ctx.setMode(mode);

            /* ---------- 阶段八：追问规划与本轮可见引用（被隐藏的分支不暴露任何引用） ---------- */
            String pendingQuestion = null;
            // 「还没尝试 / 试过但没改善」都不再固定走模板分支：
            // 已尝试状态已通过槽位收集，交给大模型结合知识与上下文生成回答，
            // 避免在不知道学生具体试过什么时就武断劝退报修。
            boolean fixedBranch = safety.blocked() || closing
                    || needsContext || offTopic || repairFollowUp || matches.isEmpty();
            if (!fixedBranch && mode != DiagnosisMode.REPAIR_REDIRECT) {
                pendingQuestion = questionPlanner.planNextQuestion(ctx, matches);
            }

            boolean hideMatches = safety.blocked() || closing || offTopic || needsContext
                    || repairFollowUp || ctx.isEmergency();
            // 引用与回答保持同源：只展示实际进入本轮依据的前 3 条，隐藏分支不再残留引用。
            List<DiagnosisResult.Match> visibleMatches = hideMatches ? List.of()
                    : (matches.size() > 3 ? matches.subList(0, 3) : matches);
            List<Map<String, Object>> visibleEvidence = hideMatches ? List.of()
                    : evidencePayload(result, visibleMatches);
            String nextAction = decideNextAction(mode, closing, needsContext, pendingQuestion != null);

            /* ---------- 阶段九：推送 meta 事件（前端据此渲染模式、置信度、追问与引用） ---------- */
            Map<String, Object> meta = new HashMap<>();
            meta.put("sessionId", result.getSessionId());
            meta.put("aiConversationId", aiConversationId);
            meta.put("searchMode", result.getSearchMode());
            meta.put("emergency", ctx.isEmergency() || safety.blocked());
            meta.put("closed", closing);
            meta.put("offTopic", offTopic);
            meta.put("needsContext", needsContext);
            meta.put("triedBefore", triedBefore);
            meta.put("contextFollowUp", contextFollowUp);
            meta.put("lowConfidence", lowConfidence);
            meta.put("diagnosisMode", mode.name());
            meta.put("confidenceLevel", confidenceLevel(result, topSimilarity, matches.isEmpty(), closing));
            meta.put("confidenceScore", topSimilarity);
            meta.put("nextAction", nextAction);
            meta.put("pendingQuestion", pendingQuestion);
            meta.put("matches", visibleMatches.stream().map(this::briefMatch).toList());
            sink.emit("meta", meta);

            /* ---------- 阶段十：回答分支——固定文案优先级高于模型，最后一个 else 才走流式生成 ----------
             * 顺序：安全拦截 > 紧急 > 收尾 > 补上下文 > 离题 > 上轮已建议报修 > 无命中 >
             *       报修分流 > 追问 > 无审核步骤；以上都不命中才让模型生成。 */
            StringBuilder fullAnswer = new StringBuilder();
            boolean degraded = false;

            if (safety.blocked()) {
                appendDelta(sink, fullAnswer, safety.message() == null ? EMERGENCY_TIP : safety.message());
            } else if (ctx.isEmergency()) {
                appendDelta(sink, fullAnswer, EMERGENCY_TIP);
            } else if (closing) {
                appendDelta(sink, fullAnswer, CLOSING_TIP);
            } else if (needsContext) {
                appendDelta(sink, fullAnswer, NEEDS_CONTEXT_TIP);
            } else if (offTopic) {
                appendDelta(sink, fullAnswer, OFF_TOPIC_TIP);
            } else if (repairFollowUp) {
                appendDelta(sink, fullAnswer, FOLLOW_UP_AFTER_REPAIR_TIP);
            } else if (matches.isEmpty()) {
                appendDelta(sink, fullAnswer, fallback.isBlank()
                        ? "我这边暂时没找到特别匹配的情况。你方便的话再说具体点（哪个设备、什么现象、从什么时候开始），我再帮你看；要是已经影响正常用了，也可以直接报修。"
                        : fallback);
            } else if (mode == DiagnosisMode.REPAIR_REDIRECT) {
                String redirectTip = studentSteps.isEmpty()
                        ? noApprovedStepsReply(ctx, matches, topKnowledge)
                        : repairRedirectTip(topKnowledge);
                appendDelta(sink, fullAnswer, redirectTip);
            } else if (pendingQuestion != null) {
                appendDelta(sink, fullAnswer, clarificationReply(ctx, matches, topKnowledge, pendingQuestion));
            } else if (studentSteps.isEmpty()
                    && (mode == DiagnosisMode.GUIDED_DIAGNOSIS || mode == DiagnosisMode.OPERATION_GUIDANCE)) {
                appendDelta(sink, fullAnswer, noApprovedStepsReply(ctx, matches, topKnowledge));
            } else {
                try {
                    if (lowConfidence && pendingQuestion == null) {
                        // 低置信度且本轮不追问：先声明"把握不大"，再接模型正文
                        appendDelta(sink, fullAnswer, LOW_CONFIDENCE_TIP + "\n\n");
                    }
                    StringBuilder generated = new StringBuilder();
                    boolean askOne = pendingQuestion != null;
                    chatStreamService.streamChat(
                            systemPrompt(mode, askOne, answeredPendingQuestion != null),
                            buildUserPrompt(diagnosisQuestion, matches, activeHistory, triedBefore, answeredPendingQuestion, pendingQuestion, ctx,
                                    topKnowledge, studentSteps, electricalWaterAlert),
                            token -> {
                                if (abortHandle.isAborted()) {
                                    throw new AbortException();
                                }
                                generated.append(token);
                            },
                            abortHandle::isAborted);
                    String sanitizedGenerated = softenChatText(sanitizeAssistantText(generated.toString()));
                    if (sanitizedGenerated.isBlank()) {
                        throw new IllegalStateException("模型返回空回答");
                    }
                    if (abortHandle.isAborted()) {
                        throw new AbortException();
                    }
                    appendDelta(sink, fullAnswer, sanitizedGenerated);
                } catch (AbortException e) {
                    throw e;
                } catch (Exception e) {
                    log.warn("诊断模型流式生成失败，降级为知识库安全回复: {}", e.getMessage());
                    degraded = true;
                    appendDelta(sink, fullAnswer, safeFallback(topKnowledge, studentSteps, pendingQuestion));
                }
            }

            /* ---------- 阶段十一：清洗模型输出、兜底安全提醒，并把最终答案回填落库 ---------- */
            String baseAnswer = softenChatText(sanitizeAssistantText(fullAnswer.toString()));
            // 涉及“漏水靠近插座/电器”的用电安全时，关键安全提醒不能因模型改写而丢失；
            // 只有当前话题确实与水电安全相关且证据通过相关性门控时才补标准提醒，避免跨领域串台。
            String finalAnswer = electricalWaterAlert
                    && !baseAnswer.contains(ELECTRICAL_WATER_SAFETY_PHRASE)
                    ? "先提醒一句：" + ELECTRICAL_WATER_SAFETY_PHRASE + "。\n" + baseAnswer
                    : baseAnswer;
            try {
                diagnosisSessionRepository.findById(result.getSessionId()).ifPresent(session -> {
                    session.setAnswer(finalAnswer);
                    if (!matches.isEmpty()) {
                        DiagnosisResult.Match top = matches.get(0);
                        session.setMatchedKbId(knowledgeIdOf(top));
                        session.setCategoryId(top.getCategoryId());
                        if (top.getSimilarity() != null) {
                            session.setSimilarity(java.math.BigDecimal.valueOf(top.getSimilarity())
                                    .setScale(3, java.math.RoundingMode.HALF_UP));
                        } else {
                            session.setSimilarity(null);
                        }
                    } else {
                        // 原检索 top 被相关性门控过滤掉后，必须清掉 KnowledgeServiceImpl 预写的错配锚点。
                        session.setMatchedKbId(null);
                        session.setCategoryId(null);
                        session.setSimilarity(null);
                    }
                    diagnosisSessionRepository.save(session);
                });
            } catch (Exception e) {
                log.warn("回填诊断会话答案失败: {}", e.getMessage());
            }

            /* ---------- 阶段十二：组装 structuredData（下一轮状态机的输入）并落库 AI 会话消息 ---------- */
            String confidence = confidenceLevel(result, topSimilarity, matches.isEmpty(), closing);
            List<String> suggestions = questionPlanner.suggestedAnswers(pendingQuestion, ctx, matches);
            Map<String, Object> structuredData = new HashMap<>();
            structuredData.put("diagnosisMode", mode.name());
            structuredData.put("confidenceLevel", confidence);
            structuredData.put("confidenceScore", topSimilarity);
            structuredData.put("nextAction", nextAction);
            structuredData.put("pendingQuestion", pendingQuestion);
            structuredData.put("suggestions", suggestions);
            structuredData.put("collectedSlots", ctx.getCollectedSlots());
            structuredData.put("askedSlots", ctx.getAskedSlots());
            structuredData.put("clarificationCount", ctx.getClarificationCount());
            structuredData.put("equipmentType", ctx.getEquipmentType());
            structuredData.put("faultType", ctx.getFaultType());
            structuredData.put("emergencyLevel",
                    ctx.isEmergency() || safety.blocked() ? "HIGH" : result.getEmergencyLevel());
            structuredData.put("searchMode", result.getSearchMode());
            structuredData.put("matchedKbId",
                    visibleMatches.isEmpty() ? null : knowledgeIdOf(visibleMatches.get(0)));
            structuredData.put("categoryId", result.getCategoryId());
            structuredData.put("attemptedSteps", attemptedSteps(activeHistory, triedBefore || repairFollowUp));
            structuredData.put("emergency", ctx.isEmergency() || safety.blocked());
            structuredData.put("closed", closing);

            Long aiMessageId = null;
            try {
                String structuredJson = objectMapper.writeValueAsString(structuredData);
                String citationsJson = objectMapper.writeValueAsString(visibleEvidence);
                if (userMessagePersisted) {
                    var assistantMessage = aiConversationService.appendAssistantMessage(
                            userId, conversationId, finalAnswer, structuredJson, citationsJson,
                            sessionId, "COMPLETED", null);
                    if (assistantMessage != null) {
                        aiConversationId = assistantMessage.getConversationId();
                        aiMessageId = assistantMessage.getId();
                    }
                }
            } catch (Exception e) {
                log.warn("保存诊断助手消息失败 conversationId={}: {}", conversationId, e.getMessage());
            }

            /* ---------- 阶段十三：推送 done 事件，携带结构化状态供前端与下一轮恢复 ---------- */
            Map<String, Object> done = new HashMap<>();
            done.put("sessionId", result.getSessionId());
            done.put("diagnosisSessionId", result.getSessionId());
            done.put("conversationId", conversationId);
            done.put("aiConversationId", aiConversationId);
            done.put("aiMessageId", aiMessageId);
            done.put("answer", finalAnswer);
            done.put("degraded", degraded);
            done.put("closed", closing);
            done.put("diagnosisMode", mode.name());
            done.put("confidenceLevel", confidence);
            done.put("confidenceScore", topSimilarity);
            done.put("nextAction", nextAction);
            done.put("pendingQuestion", pendingQuestion);
            done.put("collectedSlots", ctx.getCollectedSlots() == null ? Map.of() : ctx.getCollectedSlots());
            done.put("askedSlots", ctx.getAskedSlots());
            done.put("searchMode", result.getSearchMode());
            done.put("evidence", visibleEvidence);
            done.put("suggestions", suggestions);
            done.put("categoryId", result.getCategoryId());
            done.put("emergencyLevel", ctx.isEmergency() || safety.blocked() ? "HIGH" : result.getEmergencyLevel());
            done.put("matchedKbId", visibleMatches.isEmpty() ? null : knowledgeIdOf(visibleMatches.get(0)));
            done.put("attemptedSteps", attemptedSteps(activeHistory, triedBefore || repairFollowUp));
            sink.emit("done", done);
            sink.complete();
        } catch (AbortException e) { // 用户中止：会话标记 aborted、清空答案，推 aborted 事件收尾，不算故障
            if (sessionId != null) {
                try {
                    diagnosisSessionRepository.findById(sessionId).ifPresent(session -> {
                        session.setAborted(true);
                        session.setAnswer(null);
                        diagnosisSessionRepository.save(session);
                    });
                } catch (Exception ex) {
                    log.warn("标记中止会话失败 sessionId={}: {}", sessionId, ex.getMessage());
                }
            }
            Map<String, Object> data = new HashMap<>();
            data.put("sessionId", sessionId);
            data.put("conversationId", conversationId);
            sink.emit("aborted", data);
            sink.complete();
        } catch (Exception e) {
            log.error("流式诊断失败", e);
            sink.emit("error", Map.of("message", "服务暂时不可用，请稍后再试或直接报修"));
            sink.complete();
        }
    }

    /**
     * 按模式拼装系统提示词。askOne（本轮有 pendingQuestion）优先级最高：
     * 强制模型只把这一个问题问出来、不给方案；answeredFollowUp 让模型先接住学生的回答再下判断，
     * 避免答非所问地重复追问。
     */
    private String systemPrompt(DiagnosisMode mode, boolean askOne, boolean answeredFollowUp) {
        if (askOne) {
            return BASE_RULES + """
                    当前是引导诊断（还需要再确认一个点）。
                    先用一句很自然的话接住用户（比如“明白了/我大概懂你的意思了”），简单带一句你目前掌握的情况，
                    然后把系统指定的 pendingQuestion 用口语化方式问出来（意思不变，但不要像复制题目）。
                    不要给步骤清单，不要给多个问题，不要给“可选项”文字（选项系统会显示）。
                    该问题得到回答前不要给最终方案或建议报修。
                    """;
        }
        return switch (mode) {
            case KNOWLEDGE_QA -> BASE_RULES + """
                    当前是知识咨询。直接用聊天的口吻回答，2-3 句话就够。
                    先给判断，再说一句最有用的提醒；不要列1234，不要报置信度。
                    """;
            case OPERATION_GUIDANCE -> BASE_RULES + """
                    当前是操作指导。
                    """ + (answeredFollowUp ? """
                    用户刚刚回答了你上一轮的追问。你要先根据这个回答给出明确一点的判断（可以说“大概率是…”但别太绝对），
                    再给 1-2 个用户现在就能做的安全小检查（只限知识库给的学生可做步骤，转成口语），
                    最后告诉他“如果这样做之后什么情况就说明什么/还不行就报修”。
                    """ : """
                    结合用户已经确认的信息，给 1-2 个现在就能做的安全小检查（只限知识库给的学生可做步骤，转成口语）。
                    """) + """
                    不要重复用户已经试过/已经确认过的内容。不要输出“成功判据”四个字，改成自然说法。不要分点列步骤。
                    如果系统没有指定 pendingQuestion，不要自行新建追问。
                    """;
            case REPAIR_REDIRECT -> BASE_RULES + """
                    当前应该停手报修。两三句话就行：说明为什么不建议自己继续弄，然后让他报修，语气关心点。
                    """;
            case GUIDED_DIAGNOSIS -> BASE_RULES + """
                    当前是引导诊断。
                    """ + (answeredFollowUp ? """
                    用户刚刚回答了你上一轮追问。先根据他的回答把情况收窄一点，给出自然的判断和下一步建议。
                    如果信息已经够了，就不要再问了，直接给结论+下一步。
                    """ : """
                    先用自然的话总结你已经知道的，再给一个最稳妥的下一步。
                    """) + """
                    如果没有 pendingQuestion，就不要追问。没有可做的安全自检步骤时，别硬编，建议报修。
                    """;
        };
    }

    /** 模式 → nextAction 映射。优先级：收尾 > 报修分流 > 追问 > 操作/引导 > 普通作答 */
    private String decideNextAction(DiagnosisMode mode, boolean closing, boolean needsContext, boolean pending) {
        if (closing) {
            return "CLOSE";
        }
        if (mode == DiagnosisMode.REPAIR_REDIRECT) {
            return "REDIRECT_REPAIR";
        }
        if (needsContext || pending) {
            return "ASK_QUESTION";
        }
        if (mode == DiagnosisMode.OPERATION_GUIDANCE || mode == DiagnosisMode.GUIDED_DIAGNOSIS) {
            return "GUIDE_OPERATION";
        }
        return "ANSWER";
    }

    /**
     * 置信度分档：优先沿用检索侧给出的结论（LIKE 降级时可能为空），
     * 缺失时按 Top-1 相似度分档——0.82 以上 HIGH、不低于配置阈值 MEDIUM、再低 LOW；完全无命中 NONE。
     * 收尾轮固定 MEDIUM，避免"好的我试试"这种对话被打上低置信度标签。
     */
    private String confidenceLevel(DiagnosisResult result, Double topSimilarity, boolean noMatch, boolean closing) {
        if (result.getConfidenceLevel() != null && !result.getConfidenceLevel().isBlank() && !noMatch) {
            return result.getConfidenceLevel();
        }
        if (closing) {
            return "MEDIUM";
        }
        if (noMatch || topSimilarity == null) {
            return noMatch ? "NONE" : "LOW";
        }
        if (topSimilarity >= 0.82) {
            return "HIGH";
        }
        if (topSimilarity >= lowConfidenceThreshold) {
            return "MEDIUM";
        }
        return "LOW";
    }

    /**
     * 从主命中知识条目回填安全与分类字段到 ctx。
     * 关键分支：知识库标注"不允许学生自检"时，直接置 repairRecommended 并把安全等级补成 HIGH，
     * 让后面的模式判定与安全闸门都会把它推向报修分流；文档分块命中没有主键，回填不到就返回 null。
     */
    private KnowledgeBase fillFromKnowledge(DiagnosisContext ctx, List<DiagnosisResult.Match> matches) {
        if (matches == null || matches.isEmpty() || isDocumentMatch(matches.get(0))
                || matches.get(0).getId() == null) {
            return null;
        }
        return knowledgeBaseRepository.findByIdAndIsDeletedFalse(matches.get(0).getId()).map(kb -> {
            ctx.setSafetyLevel(kb.getSafetyLevel());
            ctx.setSelfCheckAllowed(kb.getSelfCheckAllowed());
            ctx.setReportCondition(kb.getReportCondition());
            if (Boolean.FALSE.equals(kb.getSelfCheckAllowed())) {
                ctx.setRepairRecommended(true);
                if (ctx.getSafetyLevel() == null || ctx.getSafetyLevel().isBlank()) {
                    ctx.setSafetyLevel("HIGH");
                }
            }
            if (kb.getEquipmentType() != null && !kb.getEquipmentType().isBlank()) {
                ctx.setEquipmentType(questionPlanner.normalizeEquipmentType(kb.getEquipmentType()));
            }
            if (kb.getFaultType() != null && !kb.getFaultType().isBlank()) {
                ctx.setFaultType(kb.getFaultType());
            }
            ctx.setSelectedKnowledgeId(kb.getId());
            return kb;
        }).orElse(null);
    }

    /** 只保留"学生可自己做"且非高风险的审核步骤——这是模型与固定文案唯一被允许给出的操作范围 */
    private List<KnowledgeStep> studentSteps(KnowledgeBase kb) {
        if (kb == null || kb.getId() == null) {
            return List.of();
        }
        return knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(kb.getId()).stream()
                .filter(step -> Boolean.FALSE.equals(step.getRequiresProfessional()))
                .filter(step -> !"HIGH".equalsIgnoreCase(step.getRiskLevel()))
                .toList();
    }

    /** 无安全自检步骤可给时，统一引导学生走报修：有报修条件则点明“尤其是…时别自己弄”，否则只给通用提醒。 */
    private String repairRedirectTip(KnowledgeBase kb) {
        StringBuilder sb = new StringBuilder();
        sb.append("这个情况我不建议你自己再继续处理了，安全起见还是交给维修师傅来。");
        if (kb != null && kb.getReportCondition() != null && !kb.getReportCondition().isBlank()) {
            sb.append("尤其是").append(kb.getReportCondition().trim()).append("的时候，更别自己硬弄。");
        }
        sb.append("你可以直接提交报修，把现象说明一下就行。");
        return sb.toString();
    }

    /** 固定追问文案：热水忽冷忽热先给烫伤提醒，再原样带上待确认问题（不调用模型，保证追问措辞稳定）。 */
    private String clarificationReply(DiagnosisContext ctx, List<DiagnosisResult.Match> matches,
                                      KnowledgeBase kb, String pendingQuestion) {
        StringBuilder reply = new StringBuilder();
        if (isUnstableHotWaterIssue(ctx, matches, kb)) {
            reply.append("水温忽冷忽热有烫伤风险，先暂停淋浴、避开突然变烫的水，也别急着反复调热水。");
        }
        return reply.append("我先确认一个关键信息：").append(pendingQuestion).toString();
    }

    /** 命中知识但没有任何“学生可做且非高风险”步骤时的兜底回答：热水忽冷忽热先提示烫伤，其余走 missingStepsRedirectTip。 */
    private String noApprovedStepsReply(DiagnosisContext ctx, List<DiagnosisResult.Match> matches,
                                        KnowledgeBase kb) {
        if (isUnstableHotWaterIssue(ctx, matches, kb)) {
            return "水温忽冷忽热有烫伤风险，建议先暂停淋浴并联系宿管或维修人员检查。"
                    + "目前没有经过审核的安全自检步骤，不要自行拆机或调整燃气、电路。";
        }
        return missingStepsRedirectTip(kb);
    }

    /** "还没试过就先按知识库步骤做"的文案：最多展示 2 步、成功判据折进括号、结尾带上报修条件兜底。
     *  目前未被调用（历史模板，保留备用）。 */
    private String notTriedStepsReply(DiagnosisContext ctx, List<DiagnosisResult.Match> matches,
                                      KnowledgeBase kb, List<KnowledgeStep> studentSteps) {
        StringBuilder sb = new StringBuilder();
        if (isUnstableHotWaterIssue(ctx, matches, kb)) {
            sb.append("水温忽冷忽热有烫伤风险，先暂停淋浴、避开突然变烫的水。");
        }
        String label = knowledgeReferenceLabel(ctx, matches, kb);
        if (label != null) {
            sb.append("还没尝试的话，可以先按“").append(label).append("”里适合同学自己做的步骤来：");
        } else {
            sb.append("还没尝试的话，可以先做这几个安全的检查：");
        }
        List<String> rendered = new ArrayList<>();
        for (KnowledgeStep step : studentSteps) {
            if (step == null || step.getInstruction() == null || step.getInstruction().isBlank()) {
                continue;
            }
            String instruction = step.getInstruction().trim().replaceAll("[。；;\\s]+$", "");
            if (step.getSuccessCriteria() != null && !step.getSuccessCriteria().isBlank()) {
                instruction += "（" + abbrev(step.getSuccessCriteria().trim(), 60).replaceAll("[。；;\\s]+$", "") + "）";
            }
            if (!instruction.isBlank()) {
                rendered.add(instruction);
            }
            if (rendered.size() >= 2) {
                break;
            }
        }
        sb.append(String.join("；", rendered)).append("。");
        if (kb != null && kb.getReportCondition() != null && !kb.getReportCondition().isBlank()) {
            sb.append("如果").append(kb.getReportCondition().trim())
                    .append("，或者按这些步骤试完还没改善，就直接提交报修。");
        } else {
            sb.append("如果试完还是没改善，就不用反复折腾了，直接提交报修更稳妥。");
        }
        return sb.toString();
    }

    /** 电热水器专属知识条目不能直接套用到燃气/太阳能/集中供应等未确认电热水的场景。 */
    private boolean isElectricHotWaterKnowledgeForOtherSource(DiagnosisContext ctx,
                                                              List<DiagnosisResult.Match> matches,
                                                              KnowledgeBase kb) {
        if (kb == null || kb.getTitle() == null || !kb.getTitle().contains("电热水器")) {
            return false;
        }
        if (!isUnstableHotWaterIssue(ctx, matches, kb)) {
            return false;
        }
        String waterSource = ctx == null || ctx.getCollectedSlots() == null
                ? null : ctx.getCollectedSlots().get("water_source");
        return !"electric".equals(waterSource);
    }

    /**
     * 是否属于"热水忽冷忽热"类问题：这类有烫伤风险，追问、转报修、无步骤兜底的文案
     * 都要先加一句防烫伤提醒。判定只看设备类型 + 当前主知识的标题/问题/故障类型，
     * 证据不足时宁可不加，避免给不相干的设备套上烫伤话术。
     */
    private boolean isUnstableHotWaterIssue(DiagnosisContext ctx, List<DiagnosisResult.Match> matches,
                                            KnowledgeBase kb) {
        String equipment = questionPlanner.normalizeEquipmentType(
                ctx == null ? null : ctx.getEquipmentType());
        String knowledgeEquipment = questionPlanner.normalizeEquipmentType(
                kb == null ? null : kb.getEquipmentType());
        boolean hotWaterEquipment = "热水器".equals(equipment) || "热水器".equals(knowledgeEquipment);
        if (!hotWaterEquipment && kb != null) {
            String kbText = (nullToEmpty(kb.getTitle()) + " " + nullToEmpty(kb.getQuestion())).toLowerCase();
            hotWaterEquipment = kbText.contains("热水器") || kbText.contains("水温");
        }
        if (!hotWaterEquipment && matches != null) {
            hotWaterEquipment = matches.stream().filter(Objects::nonNull).limit(3)
                    .map(match -> (nullToEmpty(match.getTitle()) + " " + nullToEmpty(match.getQuestion())).toLowerCase())
                    .anyMatch(text -> text.contains("热水器") || text.contains("水温"));
        }
        if (!hotWaterEquipment) {
            return false;
        }
        StringBuilder evidence = new StringBuilder();
        if (ctx != null && ctx.getFaultType() != null) {
            evidence.append(ctx.getFaultType()).append(' ');
        }
        if (kb != null) {
            evidence.append(nullToEmpty(kb.getTitle())).append(' ')
                    .append(nullToEmpty(kb.getQuestion())).append(' ')
                    .append(nullToEmpty(kb.getFaultType())).append(' ');
        }
        // 只看当前命中的主知识（kb）和本次槽位，不扫描同设备下其它候选项的答案，
        // 否则「不加热」会因为检索到「忽冷忽热」候选而被错误套上烫伤提示。
        String text = evidence.toString().toLowerCase();
        return containsAny(text, List.of("水温", "忽冷忽热", "冷热", "一会烫", "一会凉", "忽上忽下"));
    }

    /** 知识命中但缺可用步骤时的兜底：先说明匹配到的大致情况，再明确“不乱教你”，并按需给出报修触发条件。 */
    private String missingStepsRedirectTip(KnowledgeBase kb) {
        StringBuilder sb = new StringBuilder();
        if (kb != null && kb.getTitle() != null && !kb.getTitle().isBlank()) {
            sb.append("我这边能对上的情况大概是“").append(kb.getTitle().trim()).append("”。");
        }
        sb.append("不过这条没有适合同学自己操作的安全步骤，我就不乱教你了。");
        if (kb != null && kb.getReportCondition() != null && !kb.getReportCondition().isBlank()) {
            sb.append("如果").append(kb.getReportCondition().trim()).append("，就直接报修。");
        } else {
            sb.append("要是还在影响使用，直接报修就好。");
        }
        return sb.toString();
    }

    /** 从上一轮 structuredData.collectedSlots 恢复已确认槽位，让"问过的槽"跨轮次延续 */
    private void restoreCollectedSlots(DiagnosisContext ctx, Map<String, Object> previousState) {
        Object savedSlots = previousState.get("collectedSlots");
        if (!(savedSlots instanceof Map<?, ?> slots)) {
            return;
        }
        slots.forEach((key, value) -> {
            if (key instanceof String slot && value instanceof String answer) {
                ctx.getCollectedSlots().put(slot, answer);
            }
        });
    }

    /**
     * 恢复已问过的槽位，保证同一问题在本会话内不被原样再问。
     * 换话题时引擎不调用本方法（见调用处），否则新设备会被上一轮的追问顺序带偏。
     */
    private void restoreAskedSlots(DiagnosisContext ctx, Map<String, Object> previousState) {
        Object saved = previousState.get("askedSlots");
        if (saved instanceof List<?> values) {
            for (Object value : values) {
                if (value instanceof String slot && !slot.isBlank()) {
                    ctx.getAskedSlots().add(slot);
                }
            }
        }
        // 兼容旧会话状态：没有 askedSlots 字段时，至少把“上一轮刚问过的问题”记为已问。
        String previousPending = stateText(previousState, "pendingQuestion");
        if (previousPending != null && !previousPending.isBlank()) {
            String slot = questionPlanner.slotForQuestionText(previousPending);
            if (slot != null) {
                ctx.getAskedSlots().add(slot);
            }
        }
    }

    /** 恢复追问次数；旧会话没有该字段时，按上一轮 nextAction=ASK_QUESTION 粗略补 1 次，
     *  保证追问次数上限跨轮次仍然生效，不会因为丢字段而无限追问 */
    private int clarificationCount(Map<String, Object> previousState) {
        Object count = previousState.get("clarificationCount");
        if (count instanceof Number number) {
            return Math.max(0, number.intValue());
        }
        return "ASK_QUESTION".equals(stateText(previousState, "nextAction")) ? 1 : 0;
    }

    /** 从上一轮 structuredData 里取非空白字符串字段，缺失或类型不对返回 null（兼容旧数据）。 */
    private String stateText(Map<String, Object> state, String key) {
        Object value = state.get(key);
        if (value instanceof String text && !text.isBlank()) {
            return text;
        }
        return null;
    }

    /** 粗判一句短句或带指代/承接词的问题是否在延续上一轮话题（决定检索时是否拼接历史上下文）。 */
    private boolean looksLikeContextContinuation(String question) {
        String q = question == null ? "" : question.trim();
        if (q.isEmpty()) return false;
        if (q.length() <= 18) return true;
        return containsAny(q, List.of(
                "还是", "就是", "但是", "不过", "然后", "另外", "还有", "也", "又", "了",
                "不行", "不好", "没用", "不可以", "不能", "可以吗", "怎么办", "怎么弄", "咋办",
                "它", "这个", "那个", "同样", "一样", "刚才", "之前", "上面", "还是不"
        ));
    }

    /**
     * 判断这一句是不是明确换了话题（换了设备）。
     * 只看本届问题里明确点名的设备，和上一轮的设备对比；用户只是在回答我们的追问时不算换话题。
     */
    private boolean isTopicSwitched(String question, Map<String, Object> previousAssistantState,
                                    KnowledgeBase previousKb) {
        if (!DiagnosisRules.isRepairRelated(question)) {
            return false;
        }
        String current = questionPlanner.detectEquipmentType(question);
        if (current == null) {
            return false;
        }
        String previous = questionPlanner.normalizeEquipmentType(
                stateText(previousAssistantState, "equipmentType"));
        if (previous == null && previousKb != null) {
            previous = questionPlanner.detectEquipmentType(
                    (previousKb.getTitle() == null ? "" : previousKb.getTitle()) + " "
                            + (previousKb.getQuestion() == null ? "" : previousKb.getQuestion()));
        }
        return previous != null && !previous.isBlank()
                && !questionPlanner.normalizeEquipmentType(current)
                .equals(questionPlanner.normalizeEquipmentType(previous));
    }

    /** 判断本轮追问/回答里是否明确提到了上一轮待确认问题所指的设备，避免把同设备续问答误判成换话题。 */
    private boolean pendingQuestionMentionsEquipment(String question,
                                                     Map<String, Object> previousAssistantState) {
        String currentEquipment = questionPlanner.detectEquipmentType(question);
        String pendingQuestion = stateText(previousAssistantState, "pendingQuestion");
        return currentEquipment != null && pendingQuestion != null
                && currentEquipment.equals(questionPlanner.detectEquipmentType(pendingQuestion));
    }

    /** 文本是否命中任一非空关键词（空文本/空词表均返回 false）。 */
    private boolean containsAny(String text, List<String> words) {
        if (text == null || text.isBlank()) return false;
        for (String w : words) {
            if (w != null && !w.isBlank() && text.contains(w)) return true;
        }
        return false;
    }

    /** 资料里是否包含“积水挨着插座/电器”的用电安全处理，用于强制保留关键安全提醒 */
    private boolean hasElectricalWaterSafety(List<DiagnosisResult.Match> matches) {
        if (matches == null || matches.isEmpty()) return false;
        for (DiagnosisResult.Match m : matches) {
            if (m == null) continue;
            String text = nullToEmpty(m.getAnswer()) + "\n" + nullToEmpty(m.getSectionTitle());
            if (text.contains("积水")
                    && containsAny(text, List.of("插座", "插头", "电器", "触电"))) {
                return true;
            }
        }
        return false;
    }

    /** 当前话题本身是否涉及用水/用电安全，防止跨领域证据触发安全提醒 */
    private boolean hasElectricalWaterContext(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return containsAny(text, List.of(
                "漏水", "积水", "滴水", "渗水", "漫水", "浸水", "水浸", "水淹",
                "插座", "插头", "漏电", "触电", "电器", "用电"));
    }

    /** 追问/待确认回答需要带上一轮设备与话题；明确换话题时不继承上一轮上下文 */
    private String buildRelevanceQuery(String diagnosisQuestion,
                                       String previousQuestion,
                                       KnowledgeBase prevKb,
                                       Map<String, Object> previousAssistantState,
                                       boolean topicSwitched,
                                       String answeredPendingQuestion,
                                       boolean anchored) {
        String current = diagnosisQuestion == null ? "" : diagnosisQuestion.trim();
        boolean includeContext = !topicSwitched && (anchored || answeredPendingQuestion != null);
        if (!includeContext) {
            return current;
        }
        StringBuilder sb = new StringBuilder();
        if (prevKb != null) {
            appendPart(sb, prevKb.getTitle());
            appendPart(sb, prevKb.getQuestion());
            appendPart(sb, prevKb.getEquipmentType());
            appendPart(sb, prevKb.getFaultType());
        }
        if (previousAssistantState != null) {
            appendPart(sb, stateText(previousAssistantState, "equipmentType"));
            appendPart(sb, stateText(previousAssistantState, "faultType"));
        }
        appendPart(sb, previousQuestion);
        appendPart(sb, answeredPendingQuestion);
        appendPart(sb, current);
        return sb.toString().trim();
    }

    /** 以空格拼接非空片段，供检索查询词组拼接时跳过 null/空白字段。 */
    private void appendPart(StringBuilder sb, String part) {
        if (part == null || part.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(part.trim());
    }

    /**
     * 追问续问时的上下文增强检索：把上一轮命中知识的设备/故障/问题 + 本轮问题拼成一个查询再检索一次；
     * 无历史或检索失败时返回空列表，由调用方回退到普通检索结果。
     */
    private List<DiagnosisResult.Match> augmentedContextSearch(String question,
                                                               List<DiagnosisSession> history,
                                                               Long userId,
                                                               String conversationId,
                                                               Long diagnosisSessionId) {
        if (history.isEmpty() || latestTurn(history).getMatchedKbId() == null) {
            return List.of();
        }
        DiagnosisSession previous = latestTurn(history);
        KnowledgeBase kb = knowledgeBaseRepository.findByIdAndIsDeletedFalse(previous.getMatchedKbId())
                .orElse(null);
        if (kb == null) return List.of();
        StringBuilder augmented = new StringBuilder();
        if (kb.getEquipmentType() != null && !kb.getEquipmentType().isBlank()) {
            augmented.append(kb.getEquipmentType()).append(" ");
        }
        if (kb.getFaultType() != null && !kb.getFaultType().isBlank()) {
            augmented.append(kb.getFaultType()).append(" ");
        }
        if (kb.getQuestion() != null && !kb.getQuestion().isBlank()) {
            augmented.append(kb.getQuestion()).append(" ");
        }
        augmented.append(question == null ? "" : question.trim());
        try {
            List<DiagnosisResult.Match> matches = knowledgeRetrievalService.search(
                    augmented.toString(), userId, conversationId, diagnosisSessionId);
            return matches == null ? List.of() : matches;
        } catch (Exception e) {
            log.warn("context-augmented retrieval failed: {}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 构造“沿用上一轮命中知识”的结果（来源标 KNOWLEDGE_BASE、相似度沿用上一轮）：
     * 仅当上一轮知识仍为 APPROVED 且当前检索没有足够有效证据时兜底使用。
     */
    private List<DiagnosisResult.Match> inheritPreviousKnowledge(
            DiagnosisResult result, List<DiagnosisSession> history) {
        if (history.isEmpty() || latestTurn(history).getMatchedKbId() == null) {
            return List.of();
        }
        DiagnosisSession previous = latestTurn(history);
        KnowledgeBase kb = knowledgeBaseRepository.findByIdAndIsDeletedFalse(previous.getMatchedKbId())
                .filter(row -> "APPROVED".equals(row.getReviewStatus()))
                .orElse(null);
        if (kb == null) {
            return List.of();
        }
        Double similarity = previous.getSimilarity() == null
                ? null : previous.getSimilarity().doubleValue();
        DiagnosisResult.Match match = new DiagnosisResult.Match();
        match.setId(kb.getId());
        match.setTitle(kb.getTitle());
        match.setQuestion(kb.getQuestion());
        match.setCategoryId(kb.getCategoryId());
        match.setHelpful(kb.getHelpful() == null ? null : kb.getHelpful().longValue());
        match.setSimilarity(similarity);
        result.setMatches(List.of(match));
        result.setCategoryId(kb.getCategoryId());
        result.setConfidenceScore(similarity);
        result.setConfidenceLevel(null);
        DiagnosisResult.Evidence evidence = new DiagnosisResult.Evidence();
        evidence.setKnowledgeId(kb.getId());
        evidence.setTitle(kb.getTitle());
        evidence.setSourceType("KNOWLEDGE_BASE");
        evidence.setSimilarity(similarity);
        evidence.setSnippet(kb.getQuestion() == null ? kb.getTitle() : kb.getQuestion());
        result.setEvidence(List.of(evidence));
        return List.of(match);
    }

    /**
     * 组装模型用户提示词：本轮问题、已确认槽位、待确认追问、最多 3 条知识/文档依据、最近 4 轮对话、
     * 是否已试过以及审核通过的学生自检步骤；同时约束引用来源、禁止编造并注入用电安全必答句。
     */
    private String buildUserPrompt(String question, List<DiagnosisResult.Match> matches,
                                   List<DiagnosisSession> history, boolean triedBefore,
                                   String answeredPendingQuestion, String pendingQuestion, DiagnosisContext ctx,
                                   KnowledgeBase topKnowledge, List<KnowledgeStep> studentSteps,
                                   boolean electricalWaterAlert) {
        StringBuilder sb = new StringBuilder();
        sb.append("学生本轮说：").append(question).append("\n\n");
        if (answeredPendingQuestion != null && !answeredPendingQuestion.isBlank()) {
            sb.append("【重要】上一轮你问过的待确认问题：").append(answeredPendingQuestion).append("\n");
            sb.append("学生这次的回答就是针对这个问题的：").append(question).append("\n");
            sb.append("请基于这个回答继续判断，不要再重复问同一个问题。\n\n");
        }
        if (ctx.getEquipmentType() != null) {
            sb.append("已识别设备：").append(ctx.getEquipmentType()).append("\n");
        }
        if (ctx.getFaultType() != null) {
            sb.append("已识别故障：").append(ctx.getFaultType()).append("\n");
        }
        if (ctx.getCollectedSlots() != null && !ctx.getCollectedSlots().isEmpty()) {
            sb.append("已确认信息：").append(ctx.getCollectedSlots()).append("\n");
        }
        if (topKnowledge != null) {
            sb.append("知识库匹配：").append(nullToEmpty(topKnowledge.getTitle())).append("\n");
            sb.append("安全等级：").append(nullToEmpty(topKnowledge.getSafetyLevel())).append("\n");
            sb.append("是否允许学生自检：").append(topKnowledge.getSelfCheckAllowed() == null
                    ? "未标注" : topKnowledge.getSelfCheckAllowed() ? "允许" : "不允许").append("\n");
            if (topKnowledge.getReportCondition() != null && !topKnowledge.getReportCondition().isBlank()) {
                sb.append("需要报修的情况：").append(topKnowledge.getReportCondition().trim()).append("\n");
            }
            sb.append("经审核的学生自检步骤（只能用这些，转成口语）：\n");
            if (studentSteps.isEmpty()) {
                if (pendingQuestion != null) {
                    sb.append("无。先完成澄清，不要仅因缺少步骤提前建议报修；只追问 pendingQuestion，不要给操作步骤。\n");
                } else {
                    sb.append("无。不要编步骤；如果需要专业处理就建议报修。\n");
                }
            } else {
                for (KnowledgeStep step : studentSteps) {
                    sb.append(step.getStepOrder()).append(". ").append(nullToEmpty(step.getInstruction()));
                    if (step.getSuccessCriteria() != null && !step.getSuccessCriteria().isBlank()) {
                        sb.append("（判断标准：").append(step.getSuccessCriteria().trim()).append("）");
                    }
                    sb.append("\n");
                }
            }
        }
        if (!history.isEmpty()) {
            sb.append("\n之前的对话（供你理解上下文，不要复述）：\n");
            int start = Math.max(0, history.size() - 4);
            for (int i = start; i < history.size(); i++) {
                DiagnosisSession turn = history.get(i);
                sb.append("学生：").append(turn.getQuestion()).append("\n");
                sb.append("助手：").append(abbrev(turn.getAnswer(), 220)).append("\n");
            }
            sb.append("\n");
        }
        sb.append("学生是否表示上次建议试过没用：").append(triedBefore ? "是" : "否").append("\n");
        if (pendingQuestion != null) {
            sb.append("本轮只能追问这一个问题（用自然口吻问，意思保持一致）：").append(pendingQuestion).append("\n");
        }
        sb.append("\n知识库/文档依据（优先使用这些内容；不要编造资料里没有的结论，也不要整段照抄）：\n");
        for (int i = 0; i < Math.min(matches.size(), 3); i++) {
            DiagnosisResult.Match m = matches.get(i);
            if (isDocumentMatch(m)) {
                sb.append("【知识来源】").append(nullToEmpty(m.getDocumentName())).append("\n");
                if (m.getSectionTitle() != null && !m.getSectionTitle().isBlank()) {
                    sb.append("【章节】").append(m.getSectionTitle().trim()).append("\n");
                }
                sb.append("【正文】").append(abbrev(nullToEmpty(m.getAnswer()).trim(), 600)).append("\n\n");
                continue;
            }
            sb.append("[").append(i + 1).append("] ").append(nullToEmpty(m.getTitle())).append("\n");
            sb.append("问题：").append(nullToEmpty(m.getQuestion())).append("\n");
            if (topKnowledge != null && topKnowledge.getId() != null
                    && topKnowledge.getId().equals(m.getId())) {
                if (topKnowledge.getSymptom() != null && !topKnowledge.getSymptom().isBlank()) {
                    sb.append("现象：").append(topKnowledge.getSymptom().trim()).append("\n");
                }
                if (topKnowledge.getPossibleCauses() != null && !topKnowledge.getPossibleCauses().isBlank()) {
                    sb.append("可能原因：").append(topKnowledge.getPossibleCauses().trim()).append("\n");
                }
            }
        }
        sb.append("\n回答要求：优先依据上面的检索资料作答；资料没有覆盖的内容不要伪装成知识库结论；");
        sb.append("如果用了某条资料，回答里要自然点一下它的标题或文档名，让引用来源和回答对得上；不要输出编号或内部字段。");
        sb.append("资料不足时可以给一般性建议，但要明确说明“知识库里暂时没有对应的处理办法，以下只是一般性建议”。");
        sb.append("不要把与当前设备或故障现象无关的资料当成依据；多条资料冲突时分别说明来源。\n");
        if (electricalWaterAlert) {
            sb.append("资料里包含积水靠近插座/电器的安全处理。回答里必须出现“不要触碰积水中的电器或插头”这句话（可用口语衔接），先把这条安全提醒说清楚，再继续给建议或追问。\n");
        }
        sb.append("\n请直接给用户回复（口语化、自然、简短，像微信聊天）。不要输出“成功判据/知识库依据/置信度/模式”等内部词，不要用表格、标题或编号列表。");
        return sb.toString();
    }

    /**
     * 模型不可用/输出被拦截时的固定兜底答案：按“无知识 / 有知识但无学生步骤 / 有步骤”三种情况拼口语化回复，
     * 最多展示前 2 条审核步骤；存在 pendingQuestion 时保留追问。
     */
    private String safeFallback(KnowledgeBase kb, List<KnowledgeStep> studentSteps,
                                String pendingQuestion) {
        if (kb == null) {
            if (pendingQuestion != null) {
                return "我先不瞎猜，怕给你带偏。你先回我一句：" + pendingQuestion;
            }
            return "我这边暂时没找到特别匹配的处理办法。你可以再补充下设备和具体现象；要是已经影响使用了，直接报修会更快。";
        }
        if (studentSteps.isEmpty()) {
            if (pendingQuestion != null) {
                return "请不要自行维修，我先确认一下这个情况：" + pendingQuestion + " 你回我一下，我再帮你判断。";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("这个情况我不太建议你自己继续处理。");
            if (kb.getReportCondition() != null && !kb.getReportCondition().isBlank()) {
                sb.append("像").append(kb.getReportCondition().trim()).append("这种情况，就别自己弄了。");
            }
            sb.append("直接提交报修，让师傅上门看会更稳妥。");
            return sb.toString();
        }

        StringBuilder sb = new StringBuilder();
        sb.append("我先按你说的情况帮你捋一下：");
        if (kb.getTitle() != null && !kb.getTitle().isBlank()) {
            sb.append("这个比较像“").append(kb.getTitle().trim()).append("”的情况。");
        } else {
            sb.append("可以先做几个简单检查。");
        }

        int shown = 0;
        for (KnowledgeStep step : studentSteps) {
            if (step == null || step.getInstruction() == null || step.getInstruction().isBlank()) continue;
            shown++;
            if (shown == 1) sb.append("\n你可以先").append(step.getInstruction().trim());
            else if (shown == 2) sb.append("；另外再").append(step.getInstruction().trim());
            else break;
            if (step.getSuccessCriteria() != null && !step.getSuccessCriteria().isBlank()) {
                sb.append("（").append(step.getSuccessCriteria().trim()).append("）");
            }
        }
        if (shown == 0) {
            sb.append("\n不过这条记录里没有适合你自己动手的步骤，稳妥点还是报修。");
            return sb.toString();
        }
        sb.append("。");
        if (pendingQuestion != null && !pendingQuestion.isBlank()) {
            sb.append("\n对了，我还想确认一句：").append(pendingQuestion);
        } else {
            sb.append("\n要是这样试完还是不行，就别再折腾了，直接报修更省事。");
        }
        return sb.toString();
    }

    /** 学生表示“试过没用”时的固定转报修文案：点出已试步骤或“刚才按建议试过”，提醒反复尝试无益、建议直接报修。 */
    private String triedBeforeTip(DiagnosisContext ctx, List<DiagnosisResult.Match> matches,
                                  KnowledgeBase kb, List<DiagnosisSession> history) {
        StringBuilder sb = new StringBuilder();
        if (isUnstableHotWaterIssue(ctx, matches, kb)) {
            sb.append("水温忽冷忽热有烫伤风险，先暂停淋浴、避开突然变烫的水。");
        }
        List<String> triedSteps = attemptedSteps(history, true);
        String priorAnswer = latestAssistantAnswer(history);
        if (!triedSteps.isEmpty()) {
            String joined = triedSteps.stream().limit(2).reduce((a, b) -> a + "、" + b).orElse("");
            sb.append("你前面已经试过").append(abbrev(joined, 60)).append("，还是没改善，");
        } else if (hasActionablePriorGuidance(priorAnswer)) {
            sb.append("你刚才按建议试过还是没改善，我就不重复让你再试同样的处理了，");
        } else {
            sb.append("明白，你已经试过一些处理还是没改善，");
        }
        String label = knowledgeReferenceLabel(ctx, matches, kb);
        if (label != null) {
            sb.append("结合“").append(label).append("”里的说明，");
        }
        sb.append("继续反复尝试意义不大，安全起见建议直接提交报修，把做过的处理和现在的现象写进工单，方便师傅更快判断。");
        if (kb != null && kb.getReportCondition() != null && !kb.getReportCondition().isBlank()) {
            sb.append("如果").append(kb.getReportCondition().trim()).append("，更要尽快报修。");
        }
        return sb.toString();
    }

    /** 取会话历史里最近一条非空助手回答，用于判断上一轮是否已给出可执行指导。 */
    private String latestAssistantAnswer(List<DiagnosisSession> history) {
        if (history == null || history.isEmpty()) {
            return null;
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            DiagnosisSession turn = history.get(i);
            if (turn != null && turn.getAnswer() != null && !turn.getAnswer().isBlank()) {
                return turn.getAnswer().trim();
            }
        }
        return null;
    }

    /** 上一轮助手回答是否已给出可执行处理建议（排除纯追问句，需含动作/检查类词）。 */
    private boolean hasActionablePriorGuidance(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        if (containsAny(answer, List.of("我先确认一个关键信息", "尝试过什么处理吗"))) {
            return false;
        }
        return containsAny(answer, List.of("先", "可以", "检查", "清理", "重启", "擦拭", "调",
                "关", "拔", "观察", "试", "处理", "更换", "拧", "滴", "按"));
    }

    /** 取引用展示标签（知识标题或文档名/章节名，截断到 24 字）；电热水器专属知识在未确认电热水源时返回 null，避免张冠李戴。 */
    private String knowledgeReferenceLabel(DiagnosisContext ctx, List<DiagnosisResult.Match> matches,
                                           KnowledgeBase kb) {
        if (kb != null && kb.getTitle() != null && !kb.getTitle().isBlank()) {
            String title = kb.getTitle().trim();
            if (isUnstableHotWaterIssue(ctx, matches, kb) && title.contains("电热水器")) {
                String waterSource = ctx == null || ctx.getCollectedSlots() == null
                        ? null : ctx.getCollectedSlots().get("water_source");
                if (!"electric".equals(waterSource)) {
                    return null;
                }
            }
            return abbrev(title, 24);
        }
        if (matches != null) {
            for (DiagnosisResult.Match match : matches) {
                if (match == null) continue;
                if (isDocumentMatch(match)) {
                    if (match.getDocumentName() != null && !match.getDocumentName().isBlank()) {
                        return abbrev(match.getDocumentName().trim(), 24);
                    }
                    if (match.getSectionTitle() != null && !match.getSectionTitle().isBlank()) {
                        return abbrev(match.getSectionTitle().trim(), 24);
                    }
                }
                if (match.getTitle() != null && !match.getTitle().isBlank()) {
                    return abbrev(match.getTitle().trim(), 24);
                }
            }
        }
        return null;
    }

    /** 从历史助手回答的“③ 分步操作”段落提取已尝试步骤（最多 5 条，去掉成功判据与编号），供“已试过”文案点名。 */
    private List<String> attemptedSteps(List<DiagnosisSession> history, boolean triedBefore) {
        if (!triedBefore || history.isEmpty()) {
            return List.of();
        }
        String answer = null;
        for (int i = history.size() - 1; i >= 0; i--) {
            String candidate = history.get(i).getAnswer();
            if (candidate != null && (candidate.contains("③") || candidate.matches("(?s).*\\d+[.、].*"))) {
                answer = candidate;
                break;
            }
        }
        if (answer == null || answer.isBlank()) {
            return List.of();
        }
        String section = answer;
        int start = answer.indexOf("③");
        if (start >= 0) {
            int end = answer.indexOf("④", start);
            section = answer.substring(start + 1, end < 0 ? answer.length() : end);
        }
        List<String> steps = new ArrayList<>();
        for (String line : section.split("\\r?\\n")) {
            for (String part : line.split("[；;]")) {
                if (part.contains("成功判据") || part.contains("怎么算有效") || part.contains("↳")) {
                    continue;
                }
                String clean = part.trim()
                        .replaceFirst("^(分步操作[:：]\\s*)?", "")
                        .replaceFirst("^[\\d.、\\s]+", "")
                        .replaceAll("[。.\\s]+$", "");
                if (clean.length() >= 4) {
                    steps.add(abbrev(clean, 80));
                }
                if (steps.size() >= 5) {
                    return steps;
                }
            }
        }
        return steps;
    }

    /** 文本截断到 max 字符，超出部分以省略号结尾（null 返回空串）。 */
    private String abbrev(String text, int max) {
        if (text == null) {
            return "";
        }
        String clean = text.trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "…";
    }

    /** null 安全的空串兜底，便于字符串拼接与匹配。 */
    private String nullToEmpty(String text) {
        return text == null ? "" : text;
    }

    /** 引用卡片只带标题和短摘要，避免把整段答案再推一遍；文档命中额外带来源定位 */
    private Map<String, Object> briefMatch(DiagnosisResult.Match m) {
        Map<String, Object> brief = new HashMap<>();
        String snippet = safeCitationText(m);
        brief.put("id", m.getId());
        brief.put("title", m.getTitle());
        brief.put("question", m.getQuestion());
        brief.put("similarity", m.getSimilarity());
        brief.put("answer", snippet);
        brief.put("snippet", snippet);
        brief.put("sourceType", m.getSourceType() == null ? "KNOWLEDGE_BASE" : m.getSourceType());
        if (isDocumentMatch(m)) {
            brief.put("chunkId", m.getChunkId());
            brief.put("documentId", m.getDocumentId());
            brief.put("documentName", m.getDocumentName());
            brief.put("pageNumber", m.getPageNumber());
            brief.put("sectionTitle", m.getSectionTitle());
        }
        return brief;
    }

    /** 引用卡片摘要文本：文档命中用分块 answer 正文（question 只是章节名），否则用 question/title，统一截断到 160 字。 */
    private String safeCitationText(DiagnosisResult.Match match) {
        String text = match.getQuestion();
        // 文档分块的 question 是章节名，真正的正文在 answer 里；引用卡片要展示正文
        if (isDocumentMatch(match) && match.getAnswer() != null && !match.getAnswer().isBlank()) {
            text = match.getAnswer();
        }
        if (text == null || text.isBlank()) {
            text = match.getTitle();
        }
        return abbrev(text, 160);
    }

    /**
     * 清洗模型输出：去掉复述的提示词标题行；若发现推理/审查过程外泄，只保留「诊断」或「判断」标题之后的结论部分，
     * 找不到结论时降级为固定报修提示语；清洗后为空则原样返回。
     */
    private String sanitizeAssistantText(String text) {
        if (text == null) {
            return "";
        }
        String t = text.trim();
        if (t.isEmpty()) {
            return t;
        }
        StringBuilder cleaned = new StringBuilder();
        for (String line : t.split("\\R")) {
            String l = line.trim();
            if (l.startsWith("你是校园宿舍维修助手")
                    || l.startsWith("必须遵守")
                    || l.startsWith("学生本轮描述")
                    || l.startsWith("知识库依据")
                    || l.startsWith("请只依据以上内容")) {
                continue;
            }
            cleaned.append(line).append('\n');
        }
        String out = cleaned.toString().trim();
        if (out.isEmpty()) {
            return t;
        }
        if (containsReasoningDisclosure(out)) {
            int finalSection = Math.max(out.lastIndexOf("**诊断**"), out.lastIndexOf("**判断**"));
            if (finalSection >= 0) {
                return out.substring(finalSection).trim();
            }
            return "我暂时无法确认安全的自行处理方法，请联系宿管提交报修。";
        }
        return out;
    }


    /** 定位上一轮命中的知识库 ID：优先 structuredData.matchedKbId（兼容数字/字符串），否则回退历史会话的 matchedKbId。 */
    private Long previousMatchedKbId(Map<String, Object> previousAssistantState, List<DiagnosisSession> history) {
        if (previousAssistantState != null) {
            Object v = previousAssistantState.get("matchedKbId");
            if (v instanceof Number n && n.longValue() > 0) return n.longValue();
            if (v instanceof String str && !str.isBlank()) {
                try { return Long.parseLong(str.trim()); } catch (Exception ignored) {}
            }
        }
        if (history != null) {
            for (int i = history.size() - 1; i >= 0; i--) {
                Long id = history.get(i).getMatchedKbId();
                if (id != null && id > 0) return id;
            }
        }
        return null;
    }

    /** 追问检索查询拼装：上一轮知识标题/设备/故障 + 上一轮助手状态里的设备/故障 + 本轮问题。 */
    private String buildFollowUpAugmentedQuestion(String question,
                                                  KnowledgeBase kb,
                                                  Map<String, Object> previousAssistantState) {
        StringBuilder sb = new StringBuilder();
        if (kb != null) {
            if (kb.getEquipmentType() != null && !kb.getEquipmentType().isBlank()) sb.append(kb.getEquipmentType()).append(' ');
            if (kb.getFaultType() != null && !kb.getFaultType().isBlank()) sb.append(kb.getFaultType()).append(' ');
            if (kb.getTitle() != null && !kb.getTitle().isBlank()) sb.append(kb.getTitle()).append(' ');
        }
        if (previousAssistantState != null) {
            Object eq = previousAssistantState.get("equipmentType");
            Object ft = previousAssistantState.get("faultType");
            if (eq instanceof String s && !s.isBlank()) sb.append(s).append(' ');
            if (ft instanceof String s && !s.isBlank()) sb.append(s).append(' ');
        }
        String q = question == null ? "" : question.trim();
        sb.append(q);
        return sb.toString().trim();
    }

    /** 按会话加载最近 3 轮诊断历史并按时间升序返回；异常或空会话直接返回空列表，不阻断诊断。 */
    private List<DiagnosisSession> loadHistory(Long userId, String conversationId) {
        if (userId == null || conversationId == null || conversationId.isBlank()) {
            return List.of();
        }
        try {
            List<DiagnosisSession> rows =
                    diagnosisSessionRepository.findTop3ByConversationIdAndUserIdOrderByGmtCreateDesc(
                            conversationId, userId);
            if (rows == null || rows.isEmpty()) return List.of();
            List<DiagnosisSession> asc = new ArrayList<>(rows);
            Collections.reverse(asc);
            return asc;
        } catch (Exception e) {
            log.warn("load diagnosis history failed: {}", e.getMessage());
            return List.of();
        }
    }

    /** 取历史最后一轮（最新的诊断会话记录）。 */
    private DiagnosisSession latestTurn(List<DiagnosisSession> history) {
        return history.get(history.size() - 1);
    }

    /** 读取上一条助手消息的 structuredData（JSON 反序列化为 Map），缺失/解析失败返回空 Map。 */
    private Map<String, Object> loadLatestAssistantState(Long userId, String conversationId) {
        try {
            String json = aiConversationService.latestAssistantStructuredData(userId, conversationId);
            if (json == null || json.isBlank()) return Map.of();
            Map<String, Object> map = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            return map == null ? Map.of() : map;
        } catch (Exception e) {
            log.warn("load latest assistant state failed: {}", e.getMessage());
            return Map.of();
        }
    }

    /** 判断本轮输入是否在回答上一轮的 pendingQuestion（交给 questionPlanner 结合选项判断），是则返回该问题否则 null。 */
    private String answeredPendingQuestion(String answer, Map<String, Object> previousState) {
        if (previousState == null || previousState.isEmpty()) return null;
        String pendingQuestion = stateText(previousState, "pendingQuestion");
        if (pendingQuestion == null || pendingQuestion.isBlank()) return null;
        Object suggestions = previousState.get("suggestions");
        List<String> options = suggestions instanceof List<?> values
                ? values.stream().filter(String.class::isInstance).map(String.class::cast).toList()
                : List.of();
        return questionPlanner.isAnswerToPendingQuestion(answer, pendingQuestion, options)
                ? pendingQuestion : null;
    }

    /** 判断上一轮是否已明确引导学生报修（structuredData.nextAction/diagnosisMode 或助手回答里的报修指向词）。 */
    private boolean previousSuggestedRepair(List<DiagnosisSession> history,
                                            Map<String, Object> previousAssistantState) {
        String nextAction = stateText(previousAssistantState, "nextAction");
        if ("REDIRECT_REPAIR".equalsIgnoreCase(nextAction)) return true;
        String diagnosisMode = stateText(previousAssistantState, "diagnosisMode");
        if ("REPAIR_REDIRECT".equalsIgnoreCase(diagnosisMode)) return true;
        if (history == null || history.isEmpty()) return false;
        String answer = latestTurn(history).getAnswer();
        if (answer == null || !answer.contains("报修")) return false;
        // 只认“明确把用户导向报修”的说法。
        // 不能用 answer.contains("直接") 这类宽泛词判定：追问句里的“也可以直接告诉我”会误伤，
        // 导致下一轮正常的追问回答被当成“上次已经建议报修”而直接切到报修分流。
        return containsAny(answer, List.of(
                "提交报修", "直接报修", "去报修", "走报修", "报修单", "报修处理",
                "联系宿管报修", "找宿管报修", "建议报修", "点击报修"));
    }

    /** 组装推送给前端/落库的引用证据列表：文档命中带 chunkId/documentId/页码等定位信息，知识命中带 knowledgeId。 */
    private List<Map<String, Object>> evidencePayload(DiagnosisResult result, List<DiagnosisResult.Match> matches) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (matches == null || matches.isEmpty()) {
            return list;
        }
        for (DiagnosisResult.Match m : matches) {
            if (m == null) {
                continue;
            }
            Map<String, Object> e = new HashMap<>();
            boolean document = isDocumentMatch(m);
            e.put("knowledgeId", document ? null : m.getId());
            e.put("title", m.getTitle());
            e.put("snippet", safeCitationText(m));
            e.put("similarity", m.getSimilarity());
            e.put("sourceType", document ? SOURCE_DOCUMENT : "KNOWLEDGE_BASE");
            if (document) {
                e.put("chunkId", m.getChunkId());
                e.put("documentId", m.getDocumentId());
                e.put("documentName", m.getDocumentName());
                e.put("pageNumber", m.getPageNumber());
                e.put("sectionTitle", m.getSectionTitle());
            }
            list.add(e);
        }
        return list;
    }

    /**
     * 把模型可能输出的 Markdown 标题/加粗/表格/编号列表等“机器腔”压平成口语段落，并去掉常见模板小标题；
     * 若开头是 **诊断** 则保留该标题原样。
     */
    private String softenChatText(String text) {
        if (text == null || text.isBlank()) return text;
        boolean keepDiagnosisHeading = text.trim().startsWith("**诊断**");
        String out = text.trim();
        if (keepDiagnosisHeading) {
            out = out.replaceFirst("^\\*\\*诊断\\*\\*", "__DIAGNOSIS_HEADING__");
        }
        out = out.replace("**", "")
                .replace("### ", "")
                .replace("## ", "")
                .replace("# ", "")
                .replace("\r\n", "\n");
        // Remove common robotic labels the model may still emit
        String[] labels = {
                "先做两步简单确认：", "先做两步简单确认:", "日常可先自行处理：", "日常可先自行处理:",
                "成功判断：", "成功判断:", "成功判据：", "成功判据:", "判定标准：", "判定标准:",
                "需要提醒你：", "需要提醒你:", "另外想确认一下：", "另外想确认一下:",
                "注意：", "注意:", "建议这样做：", "建议这样做:",
                "你可以先做这几步：", "你可以先做这几步:", "先判断方向：", "先判断方向:",
                "什么时候停止自行处理并报修：", "什么时候停止自行处理并报修:",
                "如果按上面步骤仍无法解决、问题反复出现，或出现异响、异味、漏水、漏电等异常，请立即停止自行处理并提交报修。",
                "如果按上面步骤仍无法解决、问题反复出现，或出现异响、异味、漏水、漏电等异常，请停止自行处理并提交报修。"
        };
        for (String label : labels) {
            out = out.replace(label + "\n", "").replace(label, "");
        }
        StringBuilder cleaned = new StringBuilder();
        for (String line : out.split("\n")) {
            String l = line.trim();
            if (l.startsWith("|") && l.endsWith("|")) continue;
            if (l.matches("^[-: |]{3,}$")) continue;
            if (l.matches("^[一二三四五六七八九十]+、.{0,20}$")) continue;
            l = l.replaceFirst("^\\d+[.、]\\s*", "");
            l = l.replaceFirst("^[-•]\\s*", "");
            if (l.isEmpty()) {
                if (cleaned.length() > 0 && cleaned.charAt(cleaned.length() - 1) != '\n') {
                    cleaned.append('\n');
                }
                continue;
            }
            cleaned.append(l).append('\n');
        }
        out = cleaned.toString().replaceAll("\n{3,}", "\n\n").trim();
        if (keepDiagnosisHeading) {
            out = out.replace("__DIAGNOSIS_HEADING__", "**诊断**");
        }
        return out;
    }

    /** 为 DiagnosisResult 生成 Evidence 列表（snippet 取 answer 前 120 字），文档命中额外附分块定位字段。 */
    private List<DiagnosisResult.Evidence> buildEvidence(List<DiagnosisResult.Match> matches) {
        if (matches == null || matches.isEmpty()) return List.of();
        List<DiagnosisResult.Evidence> list = new ArrayList<>();
        for (DiagnosisResult.Match m : matches) {
            DiagnosisResult.Evidence e = new DiagnosisResult.Evidence();
            boolean document = isDocumentMatch(m);
            e.setKnowledgeId(document ? null : m.getId());
            e.setTitle(m.getTitle());
            e.setSourceType(document ? SOURCE_DOCUMENT : "KNOWLEDGE_BASE");
            e.setSimilarity(m.getSimilarity());
            String snippet = m.getAnswer();
            if (snippet != null && snippet.length() > 120) snippet = snippet.substring(0, 120) + "...";
            e.setSnippet(snippet);
            if (document) {
                e.setChunkId(m.getChunkId());
                e.setDocumentId(m.getDocumentId());
                e.setDocumentName(m.getDocumentName());
                e.setPageNumber(m.getPageNumber());
                e.setSectionTitle(m.getSectionTitle());
            }
            list.add(e);
        }
        return list;
    }

    /** 命中是否来自文档分块（而非结构化知识库）。 */
    private boolean isDocumentMatch(DiagnosisResult.Match match) {
        return match != null && SOURCE_DOCUMENT.equals(match.getSourceType());
    }

    /** 文档命中没有 knowledge_base 主键，不能把它当知识 ID 回填会话 */
    private Long knowledgeIdOf(DiagnosisResult.Match match) {
        return match == null || isDocumentMatch(match) ? null : match.getId();
    }

    /** 是否检测到模型把内部推理/审查步骤（“分析用户输入”“自我修正”等）输出给了用户。 */
    private boolean containsReasoningDisclosure(String text) {
        return List.of("分析用户输入", "识别核心问题", "起草回复结构", "自我修正",
                        "对照约束进行审查", "最终润色", "最终输出生成")
                .stream()
                .anyMatch(text::contains);
    }

    /** 追加一段增量文本到完整答案并推送 delta 事件（固定文案与模型流式输出共用出口）。 */
    private void appendDelta(DiagnosisEventSink sink, StringBuilder fullAnswer, String text) {
        fullAnswer.append(text);
        sink.emit("delta", Map.of("text", text));
    }
}
