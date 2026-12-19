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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
        String question = "空调通电但不制冷，还没尝试过";
        prepareMatchedKnowledge(question);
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

        engine.run(1L, question, "conversation", sink, new AbortHandle());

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
        assertTrue(done.get("answer").toString().contains("当前现象与知识库条目相关"));
        assertFalse(done.get("answer").toString().contains("分析用户输入"));
        assertFalse(sink.deltaText().contains("分析用户输入"));
        assertEquals(done.get("answer"), sink.deltaText());
        assertEquals(done.get("answer"), savedSession.getAnswer());
        assertEquals(List.of(), done.get("suggestions"));
    }

    @Test
    void modelFailureFallsBackOnlyToApprovedStudentSteps() throws Exception {
        String question = "空调通电但不制冷，还没尝试过";
        prepareMatchedKnowledge(question);
        doThrow(new IllegalStateException("模型不可用"))
                .when(chatStreamService).streamChat(anyString(), anyString(), any(), any());
        RecordingSink sink = new RecordingSink();

        engine.run(1L, question, "conversation", sink, new AbortHandle());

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
        kb.setEquipmentType("电热水器");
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
        engine.run(1L, question, "conversation", sink, new AbortHandle());

        Map<String, Object> meta = sink.dataFor("meta");
        assertEquals(true, meta.get("lowConfidence"));
        Map<String, Object> done = sink.dataFor("done");
        String answer = done.get("answer").toString();
        assertTrue(answer.contains("有烫伤风险"));
        assertTrue(answer.contains("楼里集中供应，还是单独的热水器"));
        assertFalse(answer.contains("如果仍无法解决，请直接提交报修"));
        assertFalse(answer.contains("混水阀"));
        assertEquals("GUIDED_DIAGNOSIS", done.get("diagnosisMode"));
        assertEquals("ASK_QUESTION", done.get("nextAction"));
        assertEquals("你们洗澡用的热水是楼里集中供应，还是单独的热水器（电热水器、燃气热水器或太阳能热水器）？",
                done.get("pendingQuestion"));
        assertEquals(List.of("楼里集中供应", "电热水器", "燃气热水器", "太阳能热水器", "不清楚"),
                done.get("suggestions"));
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
        verify(chatStreamService, org.mockito.Mockito.never())
                .streamChat(anyString(), anyString(), any(), any());
    }

    @Test
    void routerRedLightQuestionUsesDeterministicRelevantFollowUp() throws Exception {
        String question = "宿舍的路由器突然亮红灯了";
        DiagnosisResult.Match match = knowledgeMatch(9L, "路由器红灯",
                "路由器指示灯亮红怎么办？", "先确认设备指示灯和网络情况。", 0.9);
        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(106L);
        result.setConfidenceLevel("HIGH");
        result.setMatches(List.of(match));
        when(knowledgeService.ask(1L, question, "conversation", null)).thenReturn(result);

        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(9L);
        kb.setTitle("路由器红灯");
        kb.setQuestion("路由器指示灯亮红怎么办？");
        kb.setEquipmentType("路由器");
        kb.setSafetyLevel("LOW");
        kb.setSelfCheckAllowed(true);
        kb.setReviewStatus("APPROVED");
        when(knowledgeBaseRepository.findByIdAndIsDeletedFalse(9L)).thenReturn(Optional.of(kb));
        when(knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(9L)).thenReturn(List.of());
        when(diagnosisSessionRepository.findById(106L)).thenReturn(Optional.of(new DiagnosisSession()));

        RecordingSink sink = new RecordingSink();
        engine.run(1L, question, "conversation", sink, new AbortHandle());

        Map<String, Object> done = sink.dataFor("done");
        assertEquals("红灯旁边标的是什么（比如 Internet、WAN 或 LOS）？", done.get("pendingQuestion"));
        assertTrue(done.get("answer").toString().contains("红灯旁边标的是什么"));
        assertFalse(done.get("answer").toString().contains("设备老化"));
        assertFalse(done.get("answer").toString().contains("线路松动"));
        assertFalse(done.get("answer").toString().contains("漏水"));
        verify(chatStreamService, org.mockito.Mockito.never())
                .streamChat(anyString(), anyString(), any(), any());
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
        DiagnosisResult.Match anchored = new DiagnosisResult.Match();
        anchored.setId(7L);
        anchored.setTitle(kb.getTitle());
        anchored.setQuestion(kb.getQuestion());
        anchored.setSimilarity(0.75);
        when(knowledgeRetrievalService.search(anyString(), eq(1L), eq("conversation"), isNull()))
                .thenReturn(List.of(anchored));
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

        RecordingSink sink = new RecordingSink();
        engine.run(1L, question, "conversation", sink, new AbortHandle());

        Map<String, Object> done = sink.dataFor("done");
        assertEquals("GUIDE_OPERATION", done.get("nextAction"));
        assertNull(done.get("pendingQuestion"));
        assertTrue(done.get("answer").toString().contains("没有经过审核的安全自检步骤"));
        verify(chatStreamService, org.mockito.Mockito.never())
                .streamChat(anyString(), anyString(), any(), any());
    }

    @Test
    void freeTextAnswerContinuesWithNextPlannedQuestionWithoutModelGeneration() throws Exception {
        String question = "宿舍里有时会有人同时用其他水龙头";
        String pendingQuestion = "水温忽冷忽热时，宿舍里是否也有人同时在用其他水龙头？";
        DiagnosisSession previousTurn = new DiagnosisSession();
        previousTurn.setQuestion("洗澡水一会烫一会凉，忽上忽下的");
        previousTurn.setAnswer("实时生成暂不可用。当前知识没有经审核的学生自检步骤，可以稍后报修。");
        previousTurn.setMatchedKbId(7L);
        previousTurn.setSimilarity(BigDecimal.valueOf(0.749));
        when(diagnosisSessionRepository.findTop3ByConversationIdAndUserIdOrderByGmtCreateDesc(
                "conversation", 1L)).thenReturn(List.of(previousTurn));
        when(aiConversationService.latestAssistantStructuredData(1L, "conversation"))
                .thenReturn("{\"nextAction\":\"ASK_QUESTION\","
                        + "\"diagnosisMode\":\"GUIDED_DIAGNOSIS\","
                        + "\"equipmentType\":\"热水器\","
                        + "\"clarificationCount\":1,"
                        + "\"collectedSlots\":{\"water_source\":\"central\"},"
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
        DiagnosisResult.Match anchored = new DiagnosisResult.Match();
        anchored.setId(7L);
        anchored.setTitle(kb.getTitle());
        anchored.setQuestion(kb.getQuestion());
        anchored.setSimilarity(0.75);
        when(knowledgeRetrievalService.search(anyString(), eq(1L), eq("conversation"), isNull()))
                .thenReturn(List.of(anchored));
        when(knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(7L)).thenReturn(List.of());
        DiagnosisSession currentTurn = new DiagnosisSession();
        when(diagnosisSessionRepository.findById(102L)).thenReturn(Optional.of(currentTurn));
        when(aiConversationService.appendUserMessage(1L, "conversation", question, 102L, null))
                .thenReturn(new AiMessage());
        RecordingSink sink = new RecordingSink();
        engine.run(1L, question, "conversation", sink, new AbortHandle());

        Map<String, Object> meta = sink.dataFor("meta");
        Map<String, Object> done = sink.dataFor("done");
        assertEquals(false, meta.get("offTopic"));
        assertEquals(true, meta.get("contextFollowUp"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> matches = (List<Map<String, Object>>) meta.get("matches");
        assertEquals(7L, matches.get(0).get("id"));

        assertEquals("这种情况是否只在别人用水时出现？", done.get("pendingQuestion"));
        assertEquals("ASK_QUESTION", done.get("nextAction"));
        assertTrue(done.get("answer").toString().contains("我先确认一个关键信息"));
        assertFalse(done.get("answer").toString().contains("提交报修"));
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
        verify(chatStreamService, org.mockito.Mockito.never())
                .streamChat(anyString(), anyString(), any(), any());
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
        previousTurn.setIsSolved(false);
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
        engine.run(1L, question, "conversation", sink, new AbortHandle());

        Map<String, Object> done = sink.dataFor("done");
        assertEquals(outageScopeQuestion, done.get("pendingQuestion"));
        assertNotEquals(waterFlowQuestion, done.get("pendingQuestion"));
        assertEquals(false, sink.dataFor("meta").get("triedBefore"));
        assertEquals(false, sink.dataFor("meta").get("contextFollowUp"));
        @SuppressWarnings("unchecked")
        Map<String, String> collectedSlots = (Map<String, String>) done.get("collectedSlots");
        assertFalse(collectedSlots.containsKey("water_use_context"));
        assertFalse(collectedSlots.containsKey("water_flow_context"));
    }

    @Test
    void documentFollowUpKeepsPreviousTopicAndInjectsDocumentBody() throws Exception {
        String previousQuestion = "宿舍空调漏水，而且旁边就是插座，我应该怎么办？";
        String pendingQuestion = "你之前尝试过什么处理吗？没有尝试过也可以直接告诉我。";

        DiagnosisSession previousTurn = new DiagnosisSession();
        previousTurn.setQuestion(previousQuestion);
        // 真实第一轮回答：包含“直接”（在追问句里），不应被误判为“上一轮已建议报修”
        previousTurn.setAnswer("我大概懂你的意思了，漏水又挨着插座确实得小心点。你先别碰积水里的插头和电器，"
                + "也先别开空调了，离那一片远一点，尽快找宿管或维修来报修。"
                + "对了，你之前尝试过什么处理吗？没有尝试过也可以直接告诉我。");
        // 文档分块命中不写 matched_kb_id，这里模拟真实的 null
        previousTurn.setMatchedKbId(null);
        when(diagnosisSessionRepository.findTop3ByConversationIdAndUserIdOrderByGmtCreateDesc(
                "conversation", 1L)).thenReturn(List.of(previousTurn));
        when(aiConversationService.latestAssistantStructuredData(1L, "conversation"))
                .thenReturn("{\"nextAction\":\"ASK_QUESTION\","
                        + "\"diagnosisMode\":\"GUIDED_DIAGNOSIS\","
                        + "\"equipmentType\":\"空调\","
                        + "\"matchedKbId\":null,"
                        + "\"clarificationCount\":1,"
                        + "\"suggestions\":[\"还没尝试\",\"试过但没改善\"],"
                        + "\"pendingQuestion\":\"" + pendingQuestion + "\"}");

        DiagnosisResult.Match junk = new DiagnosisResult.Match();
        junk.setId(200L);
        junk.setTitle("自助诊断没解决");
        junk.setQuestion("自助诊断没解决怎么办？");
        junk.setAnswer("按诊断回答逐项尝试后仍无效，点击去报修。");
        junk.setSimilarity(0.42);
        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(105L);
        result.setAnswer(junk.getAnswer());
        result.setMatches(List.of(junk));
        when(knowledgeService.ask(1L, "还没尝试", "conversation", null)).thenReturn(result);

        DiagnosisResult.Match doc = new DiagnosisResult.Match();
        doc.setId(6L);
        doc.setChunkId(6L);
        doc.setDocumentId(1L);
        doc.setDocumentName("校园宿舍空调常见故障排查与报修指南.docx");
        doc.setTitle("校园宿舍空调常见故障排查与报修指南.docx");
        doc.setSectionTitle("3.3 室内机漏水");
        doc.setQuestion("3.3 室内机漏水");
        doc.setAnswer("安全处理：如果漏水靠近插座、插排、电脑或其他电器，"
                + "不要触碰积水中的电器或插头，先远离该区域并联系宿管或维修人员。");
        doc.setSimilarity(0.74);
        doc.setSourceType("DOCUMENT_CHUNK");

        ArgumentCaptor<String> augmentedQuery = ArgumentCaptor.forClass(String.class);
        when(knowledgeRetrievalService.search(augmentedQuery.capture(), eq(1L), eq("conversation"), isNull()))
                .thenReturn(List.of(doc));
        when(diagnosisSessionRepository.findById(105L)).thenReturn(Optional.of(new DiagnosisSession()));
        when(aiConversationService.appendUserMessage(1L, "conversation", "还没尝试", 105L, null))
                .thenReturn(new AiMessage());
        when(aiConversationService.appendAssistantMessage(
                org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("conversation"),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(105L),
                org.mockito.ArgumentMatchers.eq("COMPLETED"),
                org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(new AiMessage());

        RecordingSink sink = new RecordingSink();
        engine.run(1L, "还没尝试", "conversation", sink, new AbortHandle());

        assertTrue(augmentedQuery.getValue().contains("漏水"),
                "上一轮命中文档时，追问检索必须带上上一轮原问题的话题词");
        Map<String, Object> meta = sink.dataFor("meta");
        assertNotEquals("REPAIR_REDIRECT", meta.get("diagnosisMode"),
                "追问句里的“也可以直接告诉我”不能被当成上一轮已建议报修");
        Map<String, Object> done = sink.dataFor("done");
        assertTrue(done.get("answer").toString().contains("不要触碰积水中的电器或插头"),
                "文档追问应保留标准安全提醒且不生成未审核的操作步骤");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> matches = (List<Map<String, Object>>) meta.get("matches");
        assertEquals(6L, matches.get(0).get("chunkId"));
        verify(chatStreamService, org.mockito.Mockito.never())
                .streamChat(anyString(), anyString(), any(), any());
    }

    @Test
    void doorNoiseQuestionDoesNotInjectElectricalWaterSafetyOrCiteIrrelevantEvidence() throws Exception {
        String question = "我想知道寝室的门一直嘎嘎响";

        DiagnosisResult.Match relevant = knowledgeMatch(29L, "门合页异响下垂",
                "宿舍门开关时嘎吱响、合页松动或门体下垂怎么办？",
                "1.在合页处滴少量润滑油，开关几次；2.用螺丝刀拧紧合页固定螺丝；3.门体明显下垂影响上锁时报修调整合页。",
                0.682);
        DiagnosisResult.Match reschedule = knowledgeMatch(94L, "改约上门时间",
                "师傅还没来，我想改个上门时间怎么办？",
                "1.打开工单详情，查看是否提供改约入口；2.选择新的可用时间窗并提交，等待师傅确认。",
                null);
        DiagnosisResult.Match lock = knowledgeMatch(7L, "门锁打不开",
                "宿舍门锁钥匙拧不动打不开怎么办？",
                "1.往锁孔里滴少量铅笔芯粉或润滑油再试；2.切勿暴力踹门，直接报修换锁芯更安全。",
                0.603);
        DiagnosisResult.Match airConditionerTable = documentMatch(3L, 1L,
                "校园宿舍空调常见故障排查与报修指南.docx", "二、常见故障快速判断",
                "空调能开机但不制冷 | 模式设置错误；滤网积尘；门窗未关闭 | 调整设置后仍不制冷，提交维修。",
                0.5835);
        DiagnosisResult.Match airConditionerReport = documentMatch(8L, 1L,
                "校园宿舍空调常见故障排查与报修指南.docx", "四、报修信息填写建议",
                "为了减少维修人员反复确认信息，提交报修时建议按以下格式描述：设备名称 宿舍空调 / 室内机。",
                0.5752);

        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(201L);
        result.setAnswer(reschedule.getAnswer());
        result.setCategoryId(999L);
        result.setMatches(List.of(reschedule, relevant, lock, airConditionerTable, airConditionerReport));
        when(knowledgeService.ask(1L, question, "conversation", null)).thenReturn(result);

        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(29L);
        kb.setTitle("门合页异响下垂");
        kb.setQuestion("宿舍门开关时嘎吱响、合页松动或门体下垂怎么办？");
        kb.setEquipmentType("门锁");
        kb.setFaultType("异响");
        kb.setSafetyLevel("LOW");
        kb.setSelfCheckAllowed(true);
        kb.setReviewStatus("APPROVED");
        when(knowledgeBaseRepository.findByIdAndIsDeletedFalse(29L)).thenReturn(Optional.of(kb));
        when(knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(29L))
                .thenReturn(List.of(step(1, "在合页处滴少量润滑油，开关几次", "LOW", false)));
        DiagnosisSession savedSession = new DiagnosisSession();
        when(diagnosisSessionRepository.findById(201L)).thenReturn(Optional.of(savedSession));

        RecordingSink sink = new RecordingSink();
        engine.run(1L, question, "conversation", sink, new AbortHandle());

        verify(chatStreamService, org.mockito.Mockito.never())
                .streamChat(anyString(), anyString(), any(), any());

        Map<String, Object> meta = sink.dataFor("meta");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> metaMatches = (List<Map<String, Object>>) meta.get("matches");
        assertEquals(1, metaMatches.size());
        assertEquals("门合页异响下垂", metaMatches.get(0).get("title"));

        Map<String, Object> done = sink.dataFor("done");
        String answer = done.get("answer").toString();
        assertFalse(answer.contains("不要触碰积水中的电器或插头"));
        assertFalse(answer.startsWith("先提醒一句"));
        assertTrue(answer.contains("我先确认一个关键信息"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> evidence = (List<Map<String, Object>>) done.get("evidence");
        assertEquals(1, evidence.size());
        assertEquals(29L, evidence.get(0).get("knowledgeId"));
        assertEquals("门合页异响下垂", evidence.get(0).get("title"));
        assertEquals("KNOWLEDGE_BASE", evidence.get(0).get("sourceType"));
        assertEquals(29L, savedSession.getMatchedKbId());
        assertEquals(answer, savedSession.getAnswer());
    }

    @Test
    void airConditionerLeakQuestionKeepsElectricalWaterSafetyAndDocumentCitation() throws Exception {
        String question = "宿舍空调漏水，而且旁边就是插座，我应该怎么办？";
        DiagnosisResult.Match leakChunk = documentMatch(6L, 1L,
                "校园宿舍空调常见故障排查与报修指南.docx", "3.3 室内机漏水",
                "典型表现：室内机出风口、机壳边缘或连接管附近滴水。安全处理：如果漏水靠近插座、插排、电脑或其他电器，"
                        + "不要触碰积水中的电器或插头，先远离该区域并联系宿管或维修人员。",
                0.33);
        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(202L);
        result.setAnswer(leakChunk.getAnswer());
        result.setMatches(List.of(leakChunk));
        when(knowledgeService.ask(1L, question, "conversation", null)).thenReturn(result);
        when(diagnosisSessionRepository.findById(202L)).thenReturn(Optional.of(new DiagnosisSession()));

        RecordingSink sink = new RecordingSink();
        engine.run(1L, question, "conversation", sink, new AbortHandle());

        Map<String, Object> done = sink.dataFor("done");
        String answer = done.get("answer").toString();
        assertTrue(answer.startsWith("先提醒一句：不要触碰积水中的电器或插头"),
                "低相似度但同领域同症状的漏水文档分块不能被误删，安全提醒仍应保留");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> evidence = (List<Map<String, Object>>) done.get("evidence");
        assertEquals(1, evidence.size());
        assertEquals(6L, evidence.get(0).get("chunkId"));
        assertEquals("3.3 室内机漏水", evidence.get(0).get("sectionTitle"));
        verify(chatStreamService, org.mockito.Mockito.never())
                .streamChat(anyString(), anyString(), any(), any());
    }

    @Test
    void irrelevantRetrievalFallsBackToGeneralAdviceWithoutCitations() throws Exception {
        String question = "宿舍洗衣机不排水";
        DiagnosisResult.Match airConditioner = documentMatch(3L, 1L,
                "校园宿舍空调常见故障排查与报修指南.docx", "二、常见故障快速判断",
                "空调能开机但不制冷，模式设置错误或滤网积尘。", 0.58);
        DiagnosisResult.Match reschedule = knowledgeMatch(94L, "改约上门时间",
                "师傅还没来，我想改个上门时间怎么办？",
                "1.打开工单详情，查看是否提供改约入口。", null);
        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(203L);
        result.setAnswer(reschedule.getAnswer());
        result.setMatches(List.of(airConditioner, reschedule));
        when(knowledgeService.ask(1L, question, "conversation", null)).thenReturn(result);
        DiagnosisSession savedSession = new DiagnosisSession();
        savedSession.setMatchedKbId(94L);
        savedSession.setCategoryId(7L);
        savedSession.setSimilarity(BigDecimal.valueOf(0.6));
        when(diagnosisSessionRepository.findById(203L)).thenReturn(Optional.of(savedSession));

        RecordingSink sink = new RecordingSink();
        engine.run(1L, question, "conversation", sink, new AbortHandle());

        Map<String, Object> done = sink.dataFor("done");
        String answer = done.get("answer").toString();
        assertTrue(answer.contains("暂时没找到"));
        assertTrue(answer.contains("一般性建议"));
        assertFalse(answer.contains("打开工单详情"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> evidence = (List<Map<String, Object>>) done.get("evidence");
        assertTrue(evidence.isEmpty());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> metaMatches = (List<Map<String, Object>>) sink.dataFor("meta").get("matches");
        assertTrue(metaMatches.isEmpty());
        verify(chatStreamService, org.mockito.Mockito.never()).streamChat(anyString(), anyString(), any(), any());
        assertNull(savedSession.getMatchedKbId());
        assertNull(savedSession.getCategoryId());
        assertNull(savedSession.getSimilarity());
    }

    private DiagnosisResult.Match knowledgeMatch(Long id, String title, String question,
                                                 String answer, Double similarity) {
        DiagnosisResult.Match match = new DiagnosisResult.Match();
        match.setId(id);
        match.setTitle(title);
        match.setQuestion(question);
        match.setAnswer(answer);
        match.setSimilarity(similarity);
        match.setSourceType("KNOWLEDGE_BASE");
        return match;
    }

    private DiagnosisResult.Match documentMatch(Long chunkId, Long documentId, String documentName,
                                                String sectionTitle, String answer, Double similarity) {
        DiagnosisResult.Match match = new DiagnosisResult.Match();
        match.setId(chunkId);
        match.setChunkId(chunkId);
        match.setDocumentId(documentId);
        match.setDocumentName(documentName);
        match.setTitle(documentName);
        match.setQuestion(sectionTitle);
        match.setSectionTitle(sectionTitle);
        match.setAnswer(answer);
        match.setSimilarity(similarity);
        match.setSourceType("DOCUMENT_CHUNK");
        return match;
    }

    private DiagnosisResult prepareMatchedKnowledge(String question) {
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
        evidence.setSnippet(kb.getQuestion());

        DiagnosisResult result = new DiagnosisResult();
        result.setSessionId(99L);
        result.setAnswer("原始答案中的危险操作");
        result.setConfidenceLevel("HIGH");
        result.setMatches(List.of(match));
        result.setEvidence(List.of(evidence));

        when(knowledgeService.ask(1L, question, "conversation", null)).thenReturn(result);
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
