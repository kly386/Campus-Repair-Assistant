package com.example.campusrepair.service.diagnosis;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.entity.DiagnosisSession;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiagnosisQuestionPlannerTest {

    private static final String WATER_USE_QUESTION =
            "水温忽冷忽热时，宿舍里是否也有人同时在用其他水龙头？";
    private static final String WATER_SOURCE_QUESTION =
            "你们洗澡用的热水是楼里集中供应，还是单独的热水器（电热水器、燃气热水器或太阳能热水器）？";
    private static final String WATER_USE_CORRELATION_QUESTION =
            "这种情况是否只在别人用水时出现？";
    private static final String WATER_FLOW_QUESTION =
            "水温变化时，花洒出水量也会跟着忽大忽小吗？";
    private static final String ROUTER_INDICATOR_QUESTION =
            "红灯旁边标的是什么（比如 Internet、WAN 或 LOS）？";
    private static final String ROUTER_SCOPE_QUESTION =
            "现在是宿舍里所有设备都连不上网，还是只有个别设备？";
    private static final String INITIAL_QUESTION = "洗澡水一会烫一会凉，忽上忽下的";
    private static final String OUTAGE_SCOPE_QUESTION = "除你们寝室外，楼道或其他寝室也停电了吗？";
    private static final String OUTAGE_COVERAGE_QUESTION =
            "是寝室里所有电器都没电，还是只有部分设备没电？";
    private static final String OUTAGE_SAFETY_QUESTION =
            "停电前后有没有闻到焦味、看到烟或火花，或听到异常声响？";

    private final DiagnosisQuestionPlanner planner = new DiagnosisQuestionPlanner();

    @Test
    void waterUseAnswersLeadToRelevantNonRepeatingFollowUps() {
        assertWaterUseAnswerLeadsTo(
                "有人同时用水", WATER_USE_CORRELATION_QUESTION,
                List.of("只在别人用水时出现", "其他时间也会出现", "不确定"),
                "只在别人用水时出现");
        assertWaterUseAnswerLeadsTo(
                "没有同时用水", WATER_FLOW_QUESTION,
                List.of("出水量也变化", "出水量基本稳定", "不确定"),
                "出水量基本稳定");
        assertWaterUseAnswerLeadsTo(
                "不确定", WATER_FLOW_QUESTION,
                List.of("出水量也变化", "出水量基本稳定", "不确定"),
                "不确定");
    }

    @Test
    void outageQuestionsAreRelevantAndStopAfterThreeClarifications() {
        String initialQuestion = "寝室突然停电了";
        DiagnosisSession firstTurn = turn(initialQuestion, null);
        DiagnosisContext context = newContext();
        planner.updateContext(context, initialQuestion, List.of());

        assertEquals(OUTAGE_SCOPE_QUESTION, planner.planNextQuestion(context, List.of(outageMatch())));
        assertEquals(List.of("只有本寝室", "同层也停电", "整栋楼都停电", "不确定"),
                planner.suggestedAnswers(OUTAGE_SCOPE_QUESTION));
        assertFalse(planner.suggestedAnswers(OUTAGE_SCOPE_QUESTION).contains("水温忽冷忽热"));

        planner.applyPendingAnswer(context, "只有本寝室", OUTAGE_SCOPE_QUESTION);
        planner.updateContext(context, "只有本寝室", List.of(firstTurn));
        assertEquals(OUTAGE_COVERAGE_QUESTION, planner.planNextQuestion(context, List.of(outageMatch())));

        planner.applyPendingAnswer(context, "寝室所有电器都没电", OUTAGE_COVERAGE_QUESTION);
        assertEquals("all", context.getCollectedSlots().get("outage_coverage"));
        planner.updateContext(context, "寝室所有电器都没电", List.of(firstTurn));
        assertEquals(OUTAGE_SAFETY_QUESTION, planner.planNextQuestion(context, List.of(outageMatch())));

        planner.applyPendingAnswer(context, "没有焦味、烟或火花，也没有异常声响", OUTAGE_SAFETY_QUESTION);
        assertEquals("no", context.getCollectedSlots().get("outage_safety_sign"));
        assertEquals(3, context.getClarificationCount());
        assertNull(planner.planNextQuestion(context, List.of(outageMatch())));
    }

    @Test
    void freeTextAnswerToAttemptQuestionIsRecognizedAndStored() {
        DiagnosisContext context = newContext();
        String question = "你之前尝试过什么处理吗？没有尝试过也可以直接告诉我。";

        assertTrue(planner.isAnswerToPendingQuestion("还没尝试", question, List.of("还没尝试")));
        planner.applyPendingAnswer(context, "还没尝试", question);

        assertEquals("not_tried", context.getCollectedSlots().get("already_tried"));
    }

    @Test
    void outageFreeTextCapturesCoverageWithoutRepeatingScopeQuestion() {
        String initialQuestion = "寝室突然停电了";
        DiagnosisContext context = newContext();
        planner.updateContext(context, initialQuestion, List.of());
        planner.planNextQuestion(context, List.of(outageMatch()));

        String freeText = "寝室任何电器都用不了，停电了";
        assertTrue(planner.isAnswerToPendingQuestion(
                freeText, OUTAGE_SCOPE_QUESTION, planner.suggestedAnswers(OUTAGE_SCOPE_QUESTION)));
        planner.applyPendingAnswer(context, freeText, OUTAGE_SCOPE_QUESTION);

        assertEquals("unknown", context.getCollectedSlots().get("outage_scope"));
        assertEquals("all", context.getCollectedSlots().get("outage_coverage"));
        assertEquals(OUTAGE_SAFETY_QUESTION, planner.planNextQuestion(context, List.of(outageMatch())));
    }

    @Test
    void initialDescriptionDoesNotPrefillYesNoSlots() {
        DiagnosisContext context = newContext();
        planner.updateContext(context, INITIAL_QUESTION, List.of());
        // The engine always calls applyPendingAnswer, even when nothing is pending.
        planner.applyPendingAnswer(context, INITIAL_QUESTION, null);

        assertFalse(context.getCollectedSlots().containsKey("water_use_context"));
        assertFalse(context.getCollectedSlots().containsKey("water_use_correlation"));
        assertFalse(context.getCollectedSlots().containsKey("water_flow_context"));
        assertFalse(context.getCollectedSlots().containsKey("water_source"));
        assertEquals("mentioned", context.getCollectedSlots().get("symptom_detail"));
        assertEquals(WATER_SOURCE_QUESTION, planner.planNextQuestion(context, List.of(hotWaterMatch())));
    }

    @Test
    void shortYesAnswerOnlyFillsThePendingSlot() {
        DiagnosisContext context = newContext();
        context.setEquipmentType("热水器");
        context.getCollectedSlots().put("water_source", "central");
        planner.applyPendingAnswer(context, "是的", WATER_USE_QUESTION);

        assertEquals("yes", context.getCollectedSlots().get("water_use_context"));
        assertFalse(context.getCollectedSlots().containsKey("water_use_correlation"));
        assertFalse(context.getCollectedSlots().containsKey("water_flow_context"));
        assertFalse(context.getCollectedSlots().containsKey("already_tried"));
        assertEquals(WATER_USE_CORRELATION_QUESTION, planner.planNextQuestion(context, List.of(hotWaterMatch())));
    }

    @Test
    void routerRedLightIsRecognizedAndGetsTargetedQuestions() {
        String initialQuestion = "宿舍的路由器突然亮红灯了";
        DiagnosisResult.Match routerMatch = new DiagnosisResult.Match();
        routerMatch.setTitle("路由器指示灯亮红");
        routerMatch.setQuestion("路由器亮红灯怎么办？");

        DiagnosisContext context = newContext();
        planner.updateContext(context, initialQuestion, List.of());

        assertEquals("mentioned", context.getCollectedSlots().get("symptom_detail"));
        assertEquals(ROUTER_INDICATOR_QUESTION,
                planner.planNextQuestion(context, List.of(routerMatch)));

        DiagnosisSession firstTurn = turn(initialQuestion, ROUTER_INDICATOR_QUESTION);
        DiagnosisContext followUp = newContext();
        planner.updateContext(followUp, "就是亮红灯啊", List.of(firstTurn));
        planner.applyPendingAnswer(followUp, "就是亮红灯啊", ROUTER_INDICATOR_QUESTION);

        assertEquals(ROUTER_SCOPE_QUESTION, planner.planNextQuestion(followUp, List.of(routerMatch)));
    }

    @Test
    void electricWaterHeaterAliasUsesHotWaterFollowUps() {
        DiagnosisContext context = newContext();
        context.setEquipmentType("电热水器");

        assertEquals(WATER_SOURCE_QUESTION, planner.planNextQuestion(context, List.of(hotWaterMatch())));
    }

    @Test
    void waterSourceAnswerIsStoredAndSkipsTheSourceQuestion() {
        DiagnosisContext context = newContext();
        context.setEquipmentType("热水器");
        planner.applyPendingAnswer(context, "楼里集中供应", WATER_SOURCE_QUESTION);

        assertEquals("central", context.getCollectedSlots().get("water_source"));
        assertEquals(WATER_USE_QUESTION, planner.planNextQuestion(context, List.of(hotWaterMatch())));
    }

    @Test
    void newTopicQuestionUsesItsOwnEquipmentInsteadOfPreviousHistory() {
        DiagnosisSession hotWaterTurn = turn(INITIAL_QUESTION, WATER_FLOW_QUESTION);
        DiagnosisContext context = newContext();
        // 上一轮是热水器水温，用户突然问宿舍跳闸：设备应识别为供电，而不是继续沿用热水器。
        planner.updateContext(context, "宿舍跳闸了怎么办", List.of(hotWaterTurn));
        planner.applyPendingAnswer(context, "宿舍跳闸了怎么办", null);

        assertEquals("供电", context.getEquipmentType());
        assertFalse(context.getCollectedSlots().containsKey("water_use_context"));
        assertFalse(context.getCollectedSlots().containsKey("water_flow_context"));
        assertEquals(OUTAGE_SCOPE_QUESTION, planner.planNextQuestion(context, List.of(outageMatch())));
    }

    @Test
    void newTopicDoesNotAskPreviousWaterFlowQuestion() {
        DiagnosisContext context = newContext();
        // 模拟引擎恢复上一轮状态后遇到新话题：设备已切换为供电。
        context.setEquipmentType("供电");
        context.setMode(DiagnosisMode.GUIDED_DIAGNOSIS);

        String next = planner.planNextQuestion(context, List.of(outageMatch()));

        assertEquals(OUTAGE_SCOPE_QUESTION, next);
        assertNotEquals(WATER_FLOW_QUESTION, next);
    }

    private void assertWaterUseAnswerLeadsTo(String response, String expectedQuestion,
                                             List<String> expectedSuggestions,
                                             String followUpResponse) {
        DiagnosisSession firstTurn = turn(INITIAL_QUESTION, WATER_USE_QUESTION);
        DiagnosisContext context = newContext();
        context.getCollectedSlots().put("water_source", "central");
        planner.updateContext(context, response, List.of(firstTurn));

        assertEquals(expectedQuestion, planner.planNextQuestion(context, List.of(hotWaterMatch())));
        assertEquals(expectedSuggestions, planner.suggestedAnswers(expectedQuestion));

        DiagnosisSession secondTurn = turn(response, expectedQuestion);
        DiagnosisContext nextContext = newContext();
        nextContext.getCollectedSlots().put("water_source", "central");
        planner.updateContext(nextContext, followUpResponse, List.of(firstTurn, secondTurn));

        assertNotEquals(expectedQuestion, planner.planNextQuestion(nextContext, List.of(hotWaterMatch())));
    }

    private DiagnosisContext newContext() {
        DiagnosisContext context = new DiagnosisContext();
        context.setMode(DiagnosisMode.GUIDED_DIAGNOSIS);
        return context;
    }

    private DiagnosisResult.Match hotWaterMatch() {
        DiagnosisResult.Match match = new DiagnosisResult.Match();
        match.setTitle("电热水器水温忽冷忽热");
        match.setQuestion("洗澡时热水器水温忽冷忽热怎么办？");
        return match;
    }

    private DiagnosisResult.Match outageMatch() {
        DiagnosisResult.Match match = new DiagnosisResult.Match();
        match.setTitle("宿舍突然停电怎么办");
        match.setQuestion("寝室停电时应如何处理？");
        return match;
    }

    private DiagnosisSession turn(String question, String answer) {
        DiagnosisSession turn = new DiagnosisSession();
        turn.setQuestion(question);
        turn.setAnswer(answer);
        return turn;
    }
}
