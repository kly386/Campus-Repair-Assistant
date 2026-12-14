package com.example.campusrepair;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.entity.DiagnosisSession;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.KnowledgeStep;
import com.example.campusrepair.repository.DiagnosisSessionRepository;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.KnowledgeStepRepository;
import com.example.campusrepair.service.AbortHandle;
import com.example.campusrepair.service.AbortRegistry;
import com.example.campusrepair.service.DiagnosisEventSink;
import com.example.campusrepair.service.KnowledgeService;
import com.example.campusrepair.service.DiagnosisChatStreamService;
import com.example.campusrepair.service.AiConversationRecorder;
import com.example.campusrepair.service.DiagnosisRules;
import com.example.campusrepair.entity.AiMessage;
import com.example.campusrepair.service.diagnosis.DiagnosisContext;
import com.example.campusrepair.service.diagnosis.DiagnosisModeResolver;
import com.example.campusrepair.service.diagnosis.DiagnosisQuestionPlanner;
import com.example.campusrepair.service.diagnosis.DiagnosisSafetyGuard;
import com.example.campusrepair.service.impl.DiagnosisEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DiagnosisEngineTest {

    @Mock
    private KnowledgeService knowledgeService;
    @Mock
    private com.example.campusrepair.service.KnowledgeRetrievalService knowledgeRetrievalService;
    @Mock
    private DiagnosisChatStreamService chatStreamService;
    @Mock
    private com.example.campusrepair.service.AiMultimodalService aiMultimodalService;
    @Mock
    private DiagnosisSessionRepository diagnosisSessionRepository;
    @Mock
    private KnowledgeBaseRepository knowledgeBaseRepository;
    @Mock
    private KnowledgeStepRepository knowledgeStepRepository;
    @Mock
    private AiConversationRecorder aiConversationService;
    private DiagnosisEngine engine;

    @BeforeEach
    void setUp() {
        engine = new DiagnosisEngine(
                knowledgeService,
                knowledgeRetrievalService,
                chatStreamService,
                aiMultimodalService,
                diagnosisSessionRepository,
                knowledgeBaseRepository,
                knowledgeStepRepository,
                new AbortRegistry(),
                new DiagnosisModeResolver(),
                new DiagnosisQuestionPlanner(),
                new DiagnosisSafetyGuard(),
                aiConversationService,
                new ObjectMapper());
    }

    @Test
    void promptAndCitationsExcludeAnswerAndUnsafeSteps() throws Exception {
        prepareMatchedKnowledge();
        DiagnosisSession savedSession = new DiagnosisSession();
        when(diagnosisSessionRepository.findById(99L)).thenReturn(Optional.of(savedSession));
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        RecordingSink sink = new RecordingSink();
        doAnswer(invocation -> {
            Consumer<String> onToken = invocation.getArgument(2);
            onToken.accept("1. **分析用户输入：** 这是不应展示的推理。\n"
                    + "**诊断**\n当前现象与知识库条目相关。\n**结论**\n请按安全步骤处理。");
            assertEquals("", sink.deltaText());
            return null;
        }).when(chatStreamService).streamChat(
                anyString(), prompt.capture(), any(), any());

        engine.run(1L, "空调不制冷", "conversation", sink, new AbortHandle());

        String userPrompt = prompt.getValue();
        assertTrue(userPrompt.contains("经审核的学生自检步骤"));
        assertFalse(userPrompt.contains("必须由专业人员执行的拆机操作"));
        assertFalse(userPrompt.contains("高风险带电检修"));
        assertFalse(userPrompt.contains("原始答案中的危险操作"));

        Map<String, Object> meta = sink.dataFor("meta");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> matches = (List<Map<String, Object>>) meta.get("matches");
        assertTrue(matches.get(0).get("snippet").toString().contains("空调开启后不制冷怎么办"));
        assertFalse(matches.get(0).get("snippet").toString().contains("原始答案中的危险操作"));

        Map<String, Object> done = sink.dataFor("done");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> evidence = (List<Map<String, Object>>) done.get("evidence");
        assertTrue(evidence.get(0).get("snippet").toString().contains("空调开启后不制冷怎么办"));
        assertFalse(evidence.get(0).get("snippet").toString().contains("原始答案中的危险操作"));
        assertTrue(done.get("answer").toString().startsWith("**诊断**"));
        assertFalse(done.get("answer").toString().contains("分析用户输入"));
        assertFalse(sink.deltaText().contains("分析用户输入"));
        assertEquals(done.get("answer"), sink.deltaText());
        assertEquals(done.get("answer"), savedSession.getAnswer());
        assertEquals(List.of("还没尝试", "试过但没改善", "其他处理"), done.get("suggestions"));
    }

    @Test
    void modelFailureFallsBackOnlyToApprovedStudentSteps() throws Exception {
        prepareMatchedKnowledge();
        doThrow(new IllegalStateException("模型不可用"))
                .when(chatStreamService).streamChat(anyString(), anyString(), any(), any());
        RecordingSink sink = new RecordingSink();

        engine.run(1L, "空调不制冷", "conversation", sink, new AbortHandle());

        Map<String, Object> done = sink.dataFor("done");
        String answer = done.get("answer").toString();
        assertTrue(answer.contains("查看温度显示"));
        assertFalse(answer.contains("必须由专业人员执行的拆机操作"));
        assertFalse(answer.contains("高风险带电检修"));
        assertFalse(answer.contains("原始答案中的危险操作"));
        assertTrue(Boolean.TRUE.equals(done.get("degraded")));
        verify(chatStreamService).streamChat(anyString(), anyString(), any(), any());
    }

    @Test
    void safetyGuardRedirectsWhenSelfCheckIsDisabledAndIncludesReportCondition() {
        DiagnosisContext context = new DiagnosisContext();
        context.setSelfCheckAllowed(false);
        context.setReportCondition("出现漏电立即报修");

        DiagnosisSafetyGuard.SafetyDecision decision =
                new DiagnosisSafetyGuard().check("空调故障", List.of(), context);

        assertTrue(decision.blocked());
        assertTrue(decision.repairRedirect());
        assertTrue(decision.message().contains("出现漏电立即报修"));
    }

    @Test
    void safetyGuardRedirectsHighSafetyKnowledge() {
        DiagnosisContext context = new DiagnosisContext();
        context.setSafetyLevel("HIGH");

        DiagnosisResult.Match match = new DiagnosisResult.Match();
        DiagnosisSafetyGuard.SafetyDecision decision =
                new DiagnosisSafetyGuard().check("设备故障", List.of(match), context);

        assertTrue(decision.blocked());
        assertTrue(decision.repairRedirect());
    }

    @Test
    void negativeSafetyAnswerIsNotMisclassifiedAsAnEmergency() {
        assertFalse(DiagnosisRules.isEmergency("没有焦味、烟或火花，也没有异常声响"));
        assertTrue(DiagnosisRules.isEmergency("没有焦味，但是看到火花"));
        assertTrue(DiagnosisRules.isEmergency("不确定是否有烟"));
        assertFalse(DiagnosisRules.isEmergency("宿舍跳闸了怎么办"));
        assertTrue(DiagnosisRules.isEmergency("宿舍跳闸合不上"));
    }

    @Test
    void questionPlannerDoesNotRepeatSlotAskedInPreviousAssistantAnswer() {
        DiagnosisContext context = new DiagnosisContext();
        DiagnosisSession previousTurn = new DiagnosisSession();
        previousTurn.setQuestion("不确定");
        previousTurn.setAnswer("设备现在还有通电/有反应吗？");

        DiagnosisQuestionPlanner planner = new DiagnosisQuestionPlanner();
        planner.updateContext(context, "不确定", List.of(previousTurn));

        String nextQuestion = planner.planNextQuestion(context, List.of(new DiagnosisResult.Match()));

        assertFalse("设备现在还有通电/有反应吗？".equals(nextQuestion));
    }

    @Test
    void missingApprovedStepsStillAllowsNaturalDiagnosticFollowUpWithoutUnsafeAdvice() throws Exception {
        String question = "洗澡水一会烫一会凉，忽上忽下的";
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(7L);
        kb.setTitle("电热水器水温忽冷忽热");
        kb.setQuestion("洗澡时热水器水温忽冷忽热怎么办？");
        kb.setSafetyLevel("LOW");
        kb.setSelfCheckAllowed(true);

        DiagnosisResult.Match match = new DiagnosisResult.Match();
        match.setId(7L);
        match.setTitle(kb.getTitle());
        match.setQuestion(kb.getQuestion());
        match.setSimilarity(null);
        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(101L);
        result.setConfidenceLevel("LOW");
        result.setMatches(List.of(match));

        when(knowledgeService.ask(1L, question, "conversation", null)).thenReturn(result);
        when(diagnosisSessionRepository.findTop3ByConversationIdAndUserIdOrderByGmtCreateDesc(
                "conversation", 1L)).thenReturn(List.of());
        when(knowledgeBaseRepository.findByIdAndIsDeletedFalse(7L)).thenReturn(Optional.of(kb));
        when(knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(7L)).thenReturn(List.of());
        AiMessage userMessage = new AiMessage();
        userMessage.setConversationId(501L);
        when(aiConversationService.appendUserMessage(1L, "conversation", question, 101L, null))
                .thenReturn(userMessage);
        AiMessage assistantMessage = new AiMessage();
        assistantMessage.setConversationId(501L);
        assistantMessage.setId(601L);
        when(aiConversationService.appendAssistantMessage(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("conversation"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(101L),
                org.mockito.ArgumentMatchers.eq("COMPLETED"),
                org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(assistantMessage);
        RecordingSink sink = new RecordingSink();
        ArgumentCaptor<String> systemPrompt = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> userPrompt = ArgumentCaptor.forClass(String.class);
        doAnswer(invocation -> {
            Consumer<String> onToken = invocation.getArgument(2);
            onToken.accept("目前还不能确认具体原因。水温变化时，宿舍里是否也有人同时在用其他水龙头？");
            return null;
        }).when(chatStreamService).streamChat(systemPrompt.capture(), userPrompt.capture(), any(), any());

        engine.run(1L, question, "conversation", sink, new AbortHandle());

        assertTrue(systemPrompt.getValue().contains("该问题得到回答前不要给最终方案或建议报修"));
        assertTrue(userPrompt.getValue().contains("先完成澄清，不要仅因缺少步骤提前建议报修"));
        Map<String, Object> meta = sink.dataFor("meta");
        assertEquals(true, meta.get("lowConfidence"));
        Map<String, Object> done = sink.dataFor("done");
        String answer = done.get("answer").toString();
        assertTrue(answer.contains("目前还不能确认具体原因"));
        assertTrue(answer.contains("是否也有人同时在用其他水龙头"));
        assertFalse(answer.contains("如果仍无法解决，请直接提交报修"));
        assertFalse(answer.contains("混水阀"));
        assertEquals("GUIDED_DIAGNOSIS", done.get("diagnosisMode"));
        assertEquals("ASK_QUESTION", done.get("nextAction"));
        assertEquals("水温忽冷忽热时，宿舍里是否也有人同时在用其他水龙头？",
                done.get("pendingQuestion"));
        assertEquals(List.of("有人同时用水", "没有同时用水", "不确定"), done.get("suggestions"));
        assertEquals(501L, done.get("aiConversationId"));
        assertEquals(601L, done.get("aiMessageId"));
        verify(aiConversationService).appendUserMessage(1L, "conversation", question, 101L, null);
        verify(aiConversationService).appendAssistantMessage(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("conversation"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(101L),
                org.mockito.ArgumentMatchers.eq("COMPLETED"),
                org.mockito.ArgumentMatchers.isNull());
        verify(chatStreamService).streamChat(anyString(), anyString(), any(), any());
    }

    @Test
    void operationGuidanceDoesNotInventQuestionsAfterClarificationLimit() throws Exception {
        String question = "还没尝试";
        String attemptQuestion = "你之前尝试过什么处理吗？没有尝试过也可以直接告诉我。";
        DiagnosisSession previousTurn = new DiagnosisSession();
        previousTurn.setQuestion("只在别人用水时出现");
        previousTurn.setAnswer(attemptQuestion);
        previousTurn.setMatchedKbId(7L);
        previousTurn.setSimilarity(BigDecimal.valueOf(0.75));
        when(diagnosisSessionRepository.findTop3ByConversationIdAndUserIdOrderByGmtCreateDesc(
                "conversation", 1L)).thenReturn(List.of(previousTurn));
        when(aiConversationService.latestAssistantStructuredData(1L, "conversation"))
                .thenReturn("{\"nextAction\":\"ASK_QUESTION\","
                        + "\"diagnosisMode\":\"GUIDED_DIAGNOSIS\","
                        + "\"pendingQuestion\":\"" + attemptQuestion + "\","
                        + "\"clarificationCount\":3,"
                        + "\"equipmentType\":\"热水器\","
                        + "\"collectedSlots\":{\"symptom_detail\":\"mentioned\","
                        + "\"water_use_context\":\"yes\",\"water_use_correlation\":\"yes\"}}");

        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(103L);
        result.setMatches(List.of());
        when(knowledgeService.ask(1L, question, "conversation", null)).thenReturn(result);

        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(7L);
        kb.setTitle("电热水器水温忽冷忽热");
        kb.setQuestion("洗澡时热水器水温忽冷忽热怎么办？");
        kb.setEquipmentType("热水器");
        kb.setSafetyLevel("LOW");
        kb.setSelfCheckAllowed(true);
        kb.setReviewStatus("APPROVED");
        when(knowledgeBaseRepository.findByIdAndIsDeletedFalse(7L)).thenReturn(Optional.of(kb));
        when(knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(7L)).thenReturn(List.of());
        when(diagnosisSessionRepository.findById(103L)).thenReturn(Optional.of(new DiagnosisSession()));
        when(aiConversationService.appendUserMessage(1L, "conversation", question, 103L, null))
                .thenReturn(new AiMessage());
        when(aiConversationService.appendAssistantMessage(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("conversation"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(103L),
                org.mockito.ArgumentMatchers.eq("COMPLETED"),
                org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(new AiMessage());

        ArgumentCaptor<String> systemPrompt = ArgumentCaptor.forClass(String.class);
        RecordingSink sink = new RecordingSink();
        doAnswer(invocation -> {
            Consumer<String> onToken = invocation.getArgument(2);
            onToken.accept("已知水温只在同时用水时波动，目前还没有尝试其他处理。");
            return null;
        }).when(chatStreamService).streamChat(systemPrompt.capture(), anyString(), any(), any());

        engine.run(1L, question, "conversation", sink, new AbortHandle());

        assertTrue(systemPrompt.getValue().contains("不要自行新建追问"));
        Map<String, Object> done = sink.dataFor("done");
        assertEquals("GUIDE_OPERATION", done.get("nextAction"));
        assertNull(done.get("pendingQuestion"));
    }

    @Test
    void freeTextAnswerContinuesPendingQuestionWhenModelFallbackMentionsRepair() throws Exception {
        String question = "宿舍里有时会有人同时用其他水龙头";
        String pendingQuestion = "水温忽冷忽热时，宿舍里是否也有人同时在用其他水龙头？";
        DiagnosisSession previousTurn = new DiagnosisSession();
        previousTurn.setQuestion("洗澡水一会烫一会凉，忽上忽下的");
        previousTurn.setAnswer("实时生成暂不可用。当前知识没有经审核的学生自检步骤，请提交报修。");
        previousTurn.setMatchedKbId(7L);
        previousTurn.setSimilarity(BigDecimal.valueOf(0.749));
        when(diagnosisSessionRepository.findTop3ByConversationIdAndUserIdOrderByGmtCreateDesc(
                "conversation", 1L)).thenReturn(List.of(previousTurn));
        when(aiConversationService.latestAssistantStructuredData(1L, "conversation"))
                .thenReturn("{\"nextAction\":\"ASK_QUESTION\","
                        + "\"diagnosisMode\":\"GUIDED_DIAGNOSIS\","
                        + "\"pendingQuestion\":\"" + pendingQuestion + "\"}");

        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(102L);
        result.setAnswer("知识库里暂时没有和这句话对应的维修条目。");
        result.setMatches(List.of());
        when(knowledgeService.ask(1L, question, "conversation", null)).thenReturn(result);

        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(7L);
        kb.setTitle("电热水器水温忽冷忽热");
        kb.setQuestion("洗澡时热水器水温忽冷忽热怎么办？");
        kb.setEquipmentType("热水器");
        kb.setSafetyLevel("LOW");
        kb.setSelfCheckAllowed(true);
        kb.setReviewStatus("APPROVED");
        when(knowledgeBaseRepository.findByIdAndIsDeletedFalse(7L)).thenReturn(Optional.of(kb));
        when(knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(7L)).thenReturn(List.of());
        DiagnosisSession currentTurn = new DiagnosisSession();
        when(diagnosisSessionRepository.findById(102L)).thenReturn(Optional.of(currentTurn));
        when(aiConversationService.appendUserMessage(1L, "conversation", question, 102L, null))
                .thenReturn(new AiMessage());
        doThrow(new IllegalStateException("模型不可用"))
                .when(chatStreamService).streamChat(anyString(), anyString(), any(), any());

        RecordingSink sink = new RecordingSink();
        engine.run(1L, question, "conversation", sink, new AbortHandle());

        Map<String, Object> meta = sink.dataFor("meta");
        assertEquals(false, meta.get("offTopic"));
        assertEquals(true, meta.get("contextFollowUp"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> matches = (List<Map<String, Object>>) meta.get("matches");
        assertEquals(7L, matches.get(0).get("id"));

        Map<String, Object> done = sink.dataFor("done");
        assertEquals("这种情况是否只在别人用水时出现？", done.get("pendingQuestion"));
        assertEquals("ASK_QUESTION", done.get("nextAction"));
        assertTrue(done.get("answer").toString().contains("请不要自行维修"));
        assertFalse(done.get("answer").toString().contains("请提交报修"));
        assertEquals(7L, currentTurn.getMatchedKbId());
        @SuppressWarnings("unchecked")
        Map<String, String> collectedSlots = (Map<String, String>) done.get("collectedSlots");
        assertEquals("yes", collectedSlots.get("water_use_context"));

        ArgumentCaptor<String> structuredData = ArgumentCaptor.forClass(String.class);
        verify(aiConversationService).appendAssistantMessage(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("conversation"),
                org.mockito.ArgumentMatchers.anyString(),
                structuredData.capture(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(102L),
                org.mockito.ArgumentMatchers.eq("COMPLETED"),
                org.mockito.ArgumentMatchers.isNull());
        assertEquals(done.get("suggestions"),
                new ObjectMapper().readValue(structuredData.getValue(), Map.class).get("suggestions"));
        Map<?, ?> persistedState = new ObjectMapper().readValue(structuredData.getValue(), Map.class);
        assertEquals(2, persistedState.get("clarificationCount"));
        assertEquals("yes", ((Map<?, ?>) persistedState.get("collectedSlots"))
                .get("water_use_context"));
    }

    @Test
    void switchingTopicDoesNotInheritPreviousWaterFollowUp() throws Exception {
        String question = "宿舍跳闸了怎么办";
        String waterFlowQuestion = "水温变化时，花洒出水量也会跟着忽大忽小吗？";
        String outageScopeQuestion = "除你们寝室外，楼道或其他寝室也停电了吗？";

        DiagnosisSession previousTurn = new DiagnosisSession();
        previousTurn.setQuestion("还没尝试");
        previousTurn.setAnswer("先观察水温变化和水量。");
        previousTurn.setMatchedKbId(7L);
        previousTurn.setSimilarity(BigDecimal.valueOf(0.8));
        when(diagnosisSessionRepository.findTop3ByConversationIdAndUserIdOrderByGmtCreateDesc(
                "conversation", 1L)).thenReturn(List.of(previousTurn));
        when(aiConversationService.latestAssistantStructuredData(1L, "conversation"))
                .thenReturn("{\"nextAction\":\"GUIDE_OPERATION\","
                        + "\"diagnosisMode\":\"OPERATION_GUIDANCE\","
                        + "\"equipmentType\":\"热水器\","
                        + "\"matchedKbId\":7,"
                        + "\"collectedSlots\":{\"symptom_detail\":\"mentioned\","
                        + "\"water_use_context\":\"no\",\"water_flow_context\":\"yes\","
                        + "\"already_tried\":\"not_tried\"},"
                        + "\"askedSlots\":[\"water_use_context\",\"water_flow_context\",\"already_tried\"],"
                        + "\"clarificationCount\":3}");

        KnowledgeBase waterKb = new KnowledgeBase();
        waterKb.setId(7L);
        waterKb.setTitle("电热水器水温忽冷忽热");
        waterKb.setQuestion("洗澡时热水器水温忽冷忽热怎么办？");
        waterKb.setEquipmentType("热水器");
        when(knowledgeBaseRepository.findById(7L)).thenReturn(Optional.of(waterKb));

        DiagnosisResult.Match outageMatch = new DiagnosisResult.Match();
        outageMatch.setId(8L);
        outageMatch.setTitle("宿舍跳闸了怎么办");
        outageMatch.setQuestion("宿舍跳闸后如何恢复供电？");
        outageMatch.setSimilarity(0.9);
        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(104L);
        result.setMatches(List.of(outageMatch));
        when(knowledgeService.ask(1L, question, "conversation", null)).thenReturn(result);

        KnowledgeBase outageKb = new KnowledgeBase();
        outageKb.setId(8L);
        outageKb.setTitle("宿舍跳闸了怎么办");
        outageKb.setQuestion("宿舍跳闸后如何恢复供电？");
        outageKb.setEquipmentType("供电");
        outageKb.setSafetyLevel("LOW");
        outageKb.setSelfCheckAllowed(true);
        when(knowledgeBaseRepository.findByIdAndIsDeletedFalse(8L)).thenReturn(Optional.of(outageKb));
        when(knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(8L)).thenReturn(List.of());
        when(diagnosisSessionRepository.findById(104L)).thenReturn(Optional.of(new DiagnosisSession()));
        when(aiConversationService.appendUserMessage(1L, "conversation", question, 104L, null))
                .thenReturn(new AiMessage());
        when(aiConversationService.appendAssistantMessage(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("conversation"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(104L),
                org.mockito.ArgumentMatchers.eq("COMPLETED"),
                org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(new AiMessage());

        RecordingSink sink = new RecordingSink();
        doAnswer(invocation -> {
            Consumer<String> onToken = invocation.getArgument(2);
            onToken.accept("先别急，我帮你确认一下停电范围。");
            return null;
        }).when(chatStreamService).streamChat(anyString(), anyString(), any(), any());

        engine.run(1L, question, "conversation", sink, new AbortHandle());

        Map<String, Object> done = sink.dataFor("done");
        assertEquals(outageScopeQuestion, done.get("pendingQuestion"));
        assertNotEquals(waterFlowQuestion, done.get("pendingQuestion"));
        @SuppressWarnings("unchecked")
        Map<String, String> collectedSlots = (Map<String, String>) done.get("collectedSlots");
        assertFalse(collectedSlots.containsKey("water_use_context"));
        assertFalse(collectedSlots.containsKey("water_flow_context"));
    }

    private DiagnosisResult prepareMatchedKnowledge() {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(7L);
        kb.setTitle("空调不制冷");
        kb.setQuestion("空调开启后不制冷怎么办？");
        kb.setSafetyLevel("LOW");
        kb.setSelfCheckAllowed(true);
        kb.setReportCondition("检查后仍不制冷时提交报修");

        KnowledgeStep safeStep = step(1, "查看温度显示", "LOW", false);
        KnowledgeStep professionalStep = step(2, "必须由专业人员执行的拆机操作", "MEDIUM", true);
        KnowledgeStep highRiskStep = step(3, "高风险带电检修", "HIGH", false);

        DiagnosisResult.Match match = new DiagnosisResult.Match();
        match.setId(7L);
        match.setTitle(kb.getTitle());
        match.setQuestion(kb.getQuestion());
        match.setAnswer("原始答案中的危险操作");
        match.setSimilarity(0.95);

        DiagnosisResult.Evidence evidence = new DiagnosisResult.Evidence();
        evidence.setKnowledgeId(7L);
        evidence.setTitle(kb.getTitle());
        evidence.setSimilarity(0.95);
        evidence.setSnippet("原始答案中的危险操作");

        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(99L);
        result.setAnswer("原始答案中的危险操作");
        result.setConfidenceLevel("HIGH");
        result.setMatches(List.of(match));
        result.setEvidence(List.of(evidence));

        when(knowledgeService.ask(1L, "空调不制冷", "conversation", null)).thenReturn(result);
        when(diagnosisSessionRepository.findTop3ByConversationIdAndUserIdOrderByGmtCreateDesc(
                "conversation", 1L)).thenReturn(List.of());
        when(knowledgeBaseRepository.findByIdAndIsDeletedFalse(7L)).thenReturn(Optional.of(kb));
        when(knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(7L))
                .thenReturn(List.of(safeStep, professionalStep, highRiskStep));
        return result;
    }

    private KnowledgeStep step(int order, String instruction, String risk, boolean professional) {
        KnowledgeStep step = new KnowledgeStep();
        step.setStepOrder(order);
        step.setInstruction(instruction);
        step.setRiskLevel(risk);
        step.setRequiresProfessional(professional);
        return step;
    }

    private static final class RecordingSink implements DiagnosisEventSink {
        private final List<Map<String, Object>> events = new ArrayList<>();

        @Override
        public void emit(String event, Object data) {
            Map<String, Object> entry = new HashMap<>();
            entry.put("event", event);
            entry.put("data", data);
            events.add(entry);
        }

        @Override
        public void complete() {
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> dataFor(String event) {
            return events.stream()
                    .filter(item -> event.equals(item.get("event")))
                    .map(item -> (Map<String, Object>) item.get("data"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Missing event: " + event));
        }

        @SuppressWarnings("unchecked")
        String deltaText() {
            return events.stream()
                    .filter(item -> "delta".equals(item.get("event")))
                    .map(item -> (Map<String, Object>) item.get("data"))
                    .map(item -> item.get("text").toString())
                    .reduce("", String::concat);
        }
    }
}
