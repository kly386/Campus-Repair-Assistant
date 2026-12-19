package com.example.campusrepair.service.diagnosis;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.entity.DiagnosisSession;
import com.example.campusrepair.service.DiagnosisRules;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 引导式追问规划器（第一版：规则 + 知识结构，不使用其他 Top-K 标准问题）
 */
@Component
public class DiagnosisQuestionPlanner {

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
    private static final String OUTAGE_SCOPE_QUESTION =
            "除你们寝室外，楼道或其他寝室也停电了吗？";
    private static final String OUTAGE_COVERAGE_QUESTION =
            "是寝室里所有电器都没电，还是只有部分设备没电？";
    private static final String OUTAGE_SAFETY_QUESTION =
            "停电前后有没有闻到焦味、看到烟或火花，或听到异常声响？";
    private static final int MAX_CLARIFICATION_QUESTIONS = 3;

    private static final List<SlotRule> SLOT_RULES = List.of(
            new SlotRule("power", "设备现在还有通电/有反应吗？",
                    List.of("通电", "没电", "断电", "电源", "指示灯", "亮", "不亮", "没反应"),
                    List.of("有反应", "没有反应", "不确定")),
            new SlotRule("symptom_detail", "能再描述一下具体表现吗？",
                    List.of("不工作", "都用不了", "无法使用", "异响", "漏水", "闪烁", "红灯", "红色灯",
                            "亮红", "异常", "报错",
                            "不制冷", "不加热", "断网", "忽冷忽热", "忽上忽下", "忽高忽低",
                            "一会烫", "一会凉", "堵", "打不开", "关不上", "不出水",
                            "拧不动", "松动", "松垮", "耷拉", "卡住", "脱开", "脱落", "错位", "崩", "断了"),
                    List.of("完全无法使用", "有异常声音或气味", "其他，请直接描述")),
            new SlotRule("router_indicator", ROUTER_INDICATOR_QUESTION,
                    List.of("los", "pon", "wan", "internet", "光信号灯", "网络灯", "电源灯"),
                    List.of("LOS/光信号灯", "WAN/Internet 灯", "看不清或其他指示灯")),
            new SlotRule("router_scope", ROUTER_SCOPE_QUESTION,
                    List.of("所有设备都连不上", "全宿舍都连不上", "大家都连不上", "只有一台设备",
                            "只有我的设备", "个别设备连不上"),
                    List.of("所有设备都连不上", "只有个别设备连不上", "不确定")),
            new SlotRule("already_tried", "你之前尝试过什么处理吗？没有尝试过也可以直接告诉我。",
                    List.of("试过", "尝试过", "没尝试", "未尝试", "重启", "清洁", "检查", "换了", "按了", "拔了"),
                    List.of("还没尝试", "试过但没改善", "其他处理")),
            new SlotRule("water_source", WATER_SOURCE_QUESTION,
                    List.of("集中供水", "集中热水", "集中供应", "电热水器", "燃气热水器",
                            "太阳能热水器", "太阳能", "空气能热水器",
                            "独立热水器", "单独的热水器", "即热式热水器"),
                    List.of("楼里集中供应", "电热水器", "燃气热水器", "太阳能热水器", "不清楚")),
            new SlotRule("water_use_context", WATER_USE_QUESTION,
                    List.of("同时用水", "其他水龙头", "有人用水", "用水高峰"),
                    List.of("有人同时用水", "没有同时用水", "不确定")),
            new SlotRule("water_use_correlation", WATER_USE_CORRELATION_QUESTION,
                    List.of(), List.of("只在别人用水时出现", "其他时间也会出现", "不确定")),
            new SlotRule("water_flow_context", WATER_FLOW_QUESTION,
                    List.of(), List.of("出水量也变化", "出水量基本稳定", "不确定")),
            new SlotRule("safety_sign", "有没有异味、冒烟、火花、漏电感或持续漏水？",
                    List.of("异味", "冒烟", "火花", "漏电", "漏水", "焦味", "发烫"),
                    List.of("没有", "有异常情况", "不确定")),
            new SlotRule("outage_scope", OUTAGE_SCOPE_QUESTION,
                    List.of("只有本寝室", "仅本寝室", "同层", "同一层", "整层", "整栋", "整幢", "全楼",
                            "楼道也停电", "其他寝室也停电"),
                    List.of("只有本寝室", "同层也停电", "整栋楼都停电", "不确定")),
            new SlotRule("outage_coverage", OUTAGE_COVERAGE_QUESTION,
                    List.of("所有电器", "所有设备", "全部没电", "全都没电", "部分设备", "只有部分",
                            "有些设备", "任何电器都用不了"),
                    List.of("所有设备都没电", "只有部分设备没电", "不确定")),
            new SlotRule("outage_safety_sign", OUTAGE_SAFETY_QUESTION,
                    List.of("焦味", "烧焦", "冒烟", "火花", "异常声响", "没有异常", "无异常"),
                    List.of("有焦味、烟或火花", "没有这些情况", "不确定"))
    );

    public void updateContext(DiagnosisContext ctx, String question, List<DiagnosisSession> history) {
        if (ctx.getCollectedSlots() == null) ctx.setCollectedSlots(new HashMap<>());
        String allText = collectText(question, history).toLowerCase();
        String waterUseAnswer = getWaterUseAnswer(question, history);
        if (waterUseAnswer != null) {
            ctx.getCollectedSlots().put("water_use_context", waterUseAnswer);
        }

        for (SlotRule rule : SLOT_RULES) {
            if (ctx.getCollectedSlots().containsKey(rule.slot)) continue;
            if (wasAskedInLatestAnswer(rule.question, history)
                    && isAnswerToPendingQuestion(question, rule.question, rule.suggestedAnswers)) {
                String answer = classifyAnswer(rule.slot, question);
                if (answer != null) {
                    ctx.getCollectedSlots().put(rule.slot, answer);
                } else if ("symptom_detail".equals(rule.slot) && isFreeDescription(question)) {
                    ctx.getCollectedSlots().put(rule.slot, question.trim());
                } else if (isOutageSlot(rule.slot) && isOutageRelatedAnswer(question)) {
                    ctx.getCollectedSlots().put(rule.slot, "unknown");
                } else {
                    ctx.getCollectedSlots().put(rule.slot, "answered");
                }
                continue;
            }
            for (String kw : rule.keywords) {
                if (allText.contains(kw.toLowerCase())) {
                    String classified = null;
                    if ("already_tried".equals(rule.slot)) {
                        classified = classifyTried(normalize(allText));
                    } else if ("water_source".equals(rule.slot)) {
                        classified = classifyWaterSource(normalize(allText));
                    }
                    ctx.getCollectedSlots().put(rule.slot, classified != null ? classified : "mentioned");
                    break;
                }
            }
        }
        // 明确设备类型推断（轻量）：本轮问题优先，避免换话题后沿用上一轮的设备。
        if (ctx.getEquipmentType() == null) {
            String fromQuestion = detectEquipment(question == null ? "" : question.toLowerCase());
            ctx.setEquipmentType(fromQuestion != null ? fromQuestion : detectEquipment(allText));
        }
        ctx.setEquipmentType(normalizeEquipmentType(ctx.getEquipmentType()));
        if ("路由器".equals(ctx.getEquipmentType())
                && containsAny(normalize(allText), "红灯", "红色灯", "亮红", "闪红")) {
            ctx.getCollectedSlots().put("router_red_light", "mentioned");
        }
    }

    private String classifyWaterSource(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚", "说不清")) return "unknown";
        if (containsAny(answer, "集中")) return "central";
        if (containsAny(answer, "燃气")) return "gas";
        if (containsAny(answer, "太阳能", "太阳")) return "solar";
        if (containsAny(answer, "空气能")) return "heat_pump";
        if (containsAny(answer, "电热", "电的", "插电")) return "electric";
        if (containsAny(answer, "独立", "单独", "房间", "浴室")) return "individual";
        return null;
    }

    private String classifyRouterIndicator(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚", "看不清")) return "unknown";
        if (containsAny(answer, "los", "pon", "wan", "internet", "光信号", "网络灯", "电源灯")) {
            return "identified";
        }
        return null;
    }

    private String classifyRouterScope(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚")) return "unknown";
        if (containsAny(answer, "所有设备", "全宿舍", "大家都", "所有人都")) return "all";
        if (containsAny(answer, "只有一台", "只有我的", "个别设备", "部分设备")) return "some";
        return null;
    }

    public void applyPendingAnswer(DiagnosisContext ctx, String answer, String pendingQuestion) {
        if (ctx == null || answer == null || answer.isBlank() || pendingQuestion == null) {
            return;
        }
        if (ctx.getCollectedSlots() == null) {
            ctx.setCollectedSlots(new HashMap<>());
        }
        String normalized = answer.trim();
        // "其他，请直接描述" 这类占位选项本身不含信息，不能当成已描述的现象存下来。
        if (isPlaceholderOption(normalized)) {
            return;
        }
        // Pull out clearly stated facts for unambiguous slots (e.g. outage coverage),
        // but never blanket-fill the water yes/no slots: a bare "是的" answers one
        // question, not all of them.
        for (SlotRule rule : SLOT_RULES) {
            if (isWaterSlot(rule.slot)) continue;
            String extracted = classifyAnswer(rule.slot, normalized);
            if (extracted != null) {
                ctx.getCollectedSlots().put(rule.slot, extracted);
            }
        }

        String pendingSlot = slotForQuestion(pendingQuestion);
        if (pendingSlot == null) {
            return;
        }
        String value = classifyAnswer(pendingSlot, normalized);
        if (ctx.getCollectedSlots().containsKey(pendingSlot)) {
            if (value != null) {
                ctx.getCollectedSlots().put(pendingSlot, value);
            }
            return;
        }
        if ("symptom_detail".equals(pendingSlot) && isFreeDescription(normalized)) {
            ctx.getCollectedSlots().put(pendingSlot, normalized);
        } else if (isOutageSlot(pendingSlot) && value == null && isOutageRelatedAnswer(normalized)) {
            ctx.getCollectedSlots().put(pendingSlot, "unknown");
        } else {
            // Fallback: record the raw answer so the same question is not asked again.
            ctx.getCollectedSlots().put(pendingSlot, value != null ? value : normalized);
        }
    }

    private boolean isWaterSlot(String slot) {
        return "water_use_context".equals(slot)
                || "water_use_correlation".equals(slot)
                || "water_flow_context".equals(slot);
    }

    public boolean isAnswerToPendingQuestion(String answer, String pendingQuestion, List<String> options) {
        if (answer == null || answer.isBlank() || pendingQuestion == null) {
            return false;
        }
        String normalized = answer.trim();
        if ((options != null && options.stream().anyMatch(option -> option.equals(normalized)))
                || suggestedAnswers(pendingQuestion).contains(normalized)) {
            return true;
        }
        // Generic short replies to a yes/no style pending question (e.g. "是的/对/不是")
        if (pendingQuestion.contains("是否") || pendingQuestion.contains("吗") || pendingQuestion.endsWith("？") || pendingQuestion.endsWith("?")) {
            String n = normalized.toLowerCase();
            if (n.matches("^(是的|是|对|对的|没错|嗯|嗯嗯|好|好的|有|有的|不是|不对|没有|没|不清楚|不确定|不知道|算是|应该是)$")) {
                return true;
            }
        }

        String slot = slotForQuestion(pendingQuestion);
        if (slot == null) {
            return false;
        }
        if (classifyAnswer(slot, normalized) != null) {
            return true;
        }
        if ("router_indicator".equals(slot)) {
            return isFreeDescription(normalized);
        }
        if ("symptom_detail".equals(slot)) {
            return isFreeDescription(normalized);
        }
        return isOutageSlot(slot) && isOutageRelatedAnswer(normalized);
    }

    private boolean wasAskedInLatestAnswer(String question, List<DiagnosisSession> history) {
        if (history == null || history.isEmpty()) {
            return false;
        }
        String answer = history.get(history.size() - 1).getAnswer();
        return answer != null && answer.contains(question);
    }

    private String classifyWaterUseAnswer(String answer) {
        String normalized = normalize(answer);
        if (normalized.isEmpty()) {
            return null;
        }
        if (containsAny(normalized, "不确定", "不知道", "不清楚", "说不清")) {
            return "unknown";
        }
        if (containsAny(normalized, "没有", "没人", "并没有", "无其他人", "不是", "不对", "不会")) {
            return "no";
        }
        if (containsAny(normalized, "有人", "同时用水", "别人用水", "有时", "偶尔")) {
            return "yes";
        }
        if (isShortConfirmation(normalized)) {
            return "yes";
        }
        return null;
    }

    private String getWaterUseAnswer(String question, List<DiagnosisSession> history) {
        String answer = null;
        if (history != null) {
            for (int i = 1; i < history.size(); i++) {
                if (containsQuestion(history.get(i - 1).getAnswer(), WATER_USE_QUESTION)) {
                    answer = classifyWaterUseAnswer(history.get(i).getQuestion());
                }
            }
            if (wasAskedInLatestAnswer(WATER_USE_QUESTION, history)) {
                answer = classifyWaterUseAnswer(question);
            }
        }
        return answer;
    }

    private boolean containsQuestion(String answer, String question) {
        return answer != null && answer.contains(question);
    }

    public String planNextQuestion(DiagnosisContext ctx, List<DiagnosisResult.Match> matches) {
        if (ctx == null) return null;
        if (ctx.isEmergency() || ctx.isTriedBefore() || ctx.isRepairRecommended()) return null;
        if (ctx.getMode() == DiagnosisMode.REPAIR_REDIRECT || ctx.getMode() == DiagnosisMode.KNOWLEDGE_QA) return null;
        if (matches == null || matches.isEmpty()) return null;
        if (ctx.getClarificationCount() >= MAX_CLARIFICATION_QUESTIONS) {
            ctx.setPendingQuestion(null);
            return null;
        }

        if (isPowerOutageIssue(ctx, matches)) {
            return planPowerOutageQuestions(ctx);
        }

        if (isRouterRedLightIssue(ctx, matches)) {
            if (!ctx.getCollectedSlots().containsKey("router_indicator")) {
                return setPendingQuestion(ctx, ROUTER_INDICATOR_QUESTION);
            }
            if (!ctx.getCollectedSlots().containsKey("router_scope")) {
                return setPendingQuestion(ctx, ROUTER_SCOPE_QUESTION);
            }
        }

        if (isHotWaterTemperatureIssue(ctx, matches)) {
            if (!ctx.getCollectedSlots().containsKey("water_source")
                    && !ctx.getAskedSlots().contains("water_source")) {
                return setPendingQuestion(ctx, WATER_SOURCE_QUESTION);
            }
            String waterUseAnswer = ctx.getCollectedSlots().get("water_use_context");
            if (waterUseAnswer == null && !ctx.getAskedSlots().contains("water_use_context")) {
                return setPendingQuestion(ctx, WATER_USE_QUESTION);
            }
            if ("yes".equals(waterUseAnswer)
                    && !ctx.getCollectedSlots().containsKey("water_use_correlation")
                    && !ctx.getAskedSlots().contains("water_use_correlation")) {
                return setPendingQuestion(ctx, WATER_USE_CORRELATION_QUESTION);
            }
            if (!"yes".equals(waterUseAnswer)
                    && !ctx.getCollectedSlots().containsKey("water_flow_context")
                    && !ctx.getAskedSlots().contains("water_flow_context")) {
                return setPendingQuestion(ctx, WATER_FLOW_QUESTION);
            }
        }

        // 低置信度或引导诊断时，问一个最有价值的缺失槽位
        List<String> priority = prioritySlots(ctx);

        for (String slot : priority) {
            if (ctx.getCollectedSlots().containsKey(slot)) continue;
            // 同一个槽位只追问一次：用户没正面回答时也换个问题，避免原样重复。
            if (ctx.getAskedSlots().contains(slot)) continue;
            SlotRule rule = SLOT_RULES.stream().filter(r -> r.slot.equals(slot)).findFirst().orElse(null);
            if (rule == null) continue;
            // 不重复：pendingQuestion 相同也不再问
            if (rule.question.equals(ctx.getPendingQuestion())) continue;
            return setPendingQuestion(ctx, rule.question);
        }
        ctx.setPendingQuestion(null);
        return null;
    }

    /**
     * 追问优先级要跟着设备走：门锁/家具类不该问“是否有电”，水路类不该问通电，
     * 否则用户会觉得系统在瞎问。
     */
    private List<String> prioritySlots(DiagnosisContext ctx) {
        String equipment = ctx.getEquipmentType();
        boolean electrical = "供电".equals(equipment) || "插座".equals(equipment)
                || "空调".equals(equipment) || "灯具".equals(equipment)
                || "路由器".equals(equipment) || "热水器".equals(equipment);
        boolean water = "水龙头".equals(equipment) || "马桶".equals(equipment)
                || "热水器".equals(equipment) || "空调".equals(equipment);
        if (ctx.isLowConfidence()) {
            List<String> slots = new ArrayList<>();
            slots.add("symptom_detail");
            if (electrical) slots.add("power");
            if (electrical || water) slots.add("safety_sign");
            slots.add("already_tried");
            return slots;
        }
        List<String> slots = new ArrayList<>();
        slots.add("symptom_detail");
        slots.add("already_tried");
        if (electrical) slots.add("power");
        return slots;
    }

    /** 暴露设备识别，供引擎判断“这是不是一个全新话题”。 */
    public String detectEquipmentType(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return normalizeEquipmentType(detectEquipment(text.toLowerCase()));
    }

    public String normalizeEquipmentType(String equipmentType) {
        if (equipmentType == null || equipmentType.isBlank()) {
            return null;
        }
        String normalized = equipmentType.trim();
        if (normalized.contains("热水器")
                || "电热".equals(normalized)
                || "电热水".equals(normalized)
                || "燃热".equals(normalized)
                || "燃气热水".equals(normalized)
                || "太阳能热水".equals(normalized)
                || "空气能热水".equals(normalized)) {
            return "热水器";
        }
        return normalized;
    }

    /** 暴露槽位识别，供引擎恢复“上一轮问过的槽位”使用。 */
    public String slotForQuestionText(String question) {
        return slotForQuestion(question);
    }

    /** 用户这句话是否明确表示“还没尝试/没试过”。 */
    public boolean isNotTriedAnswer(String answer) {
        return "not_tried".equals(classifyTried(normalize(answer)));
    }

    /** 上一轮追问是否在问“之前尝试过哪些处理”。 */
    public boolean isAttemptQuestion(String question) {
        return "already_tried".equals(slotForQuestion(question));
    }

    private String setPendingQuestion(DiagnosisContext ctx, String question) {
        ctx.setPendingQuestion(question);
        String slot = slotForQuestion(question);
        if (slot != null) {
            ctx.getAskedSlots().add(slot);
        }
        ctx.setClarificationCount(ctx.getClarificationCount() + 1);
        return question;
    }

    public List<String> suggestedAnswers(String pendingQuestion) {
        if (pendingQuestion == null) {
            return List.of();
        }
        return SLOT_RULES.stream()
                .filter(rule -> rule.question.equals(pendingQuestion))
                .map(SlotRule::suggestedAnswers)
                .findFirst()
                .orElse(List.of());
    }

    public List<String> suggestedAnswers(String pendingQuestion, DiagnosisContext ctx,
                                         List<DiagnosisResult.Match> matches) {
        if (pendingQuestion != null && pendingQuestion.equals(
                SLOT_RULES.stream().filter(rule -> rule.slot.equals("symptom_detail"))
                        .map(SlotRule::question).findFirst().orElse(null))) {
            if (ctx != null && "热水器".equals(ctx.getEquipmentType())) {
                return List.of("不出热水", "水温忽冷忽热", "其他情况，请直接描述");
            }
            if (ctx != null && "空调".equals(ctx.getEquipmentType())) {
                return List.of("不制冷或不制热", "完全无法启动", "其他情况，请直接描述");
            }
            if (ctx != null && "路由器".equals(ctx.getEquipmentType())) {
                return List.of("所有设备都无法联网", "只有一台设备无法联网", "其他情况，请直接描述");
            }
        }
        return suggestedAnswers(pendingQuestion);
    }

    private String planPowerOutageQuestions(DiagnosisContext ctx) {
        Map<String, String> slots = ctx.getCollectedSlots();
        if (!slots.containsKey("outage_scope")) {
            return setPendingQuestion(ctx, OUTAGE_SCOPE_QUESTION);
        }
        String scope = slots.get("outage_scope");
        if ("room".equals(scope) && !slots.containsKey("outage_coverage")) {
            return setPendingQuestion(ctx, OUTAGE_COVERAGE_QUESTION);
        }
        if (("room".equals(scope) || "unknown".equals(scope))
                && !slots.containsKey("outage_safety_sign")) {
            return setPendingQuestion(ctx, OUTAGE_SAFETY_QUESTION);
        }
        ctx.setPendingQuestion(null);
        return null;
    }

    private boolean isPowerOutageIssue(DiagnosisContext ctx, List<DiagnosisResult.Match> matches) {
        if ("供电".equals(ctx.getEquipmentType())) {
            return true;
        }
        DiagnosisResult.Match top = matches.get(0);
        String evidence = normalize((top.getTitle() == null ? "" : top.getTitle()) + " "
                + (top.getQuestion() == null ? "" : top.getQuestion()));
        return containsAny(evidence, "寝室停电", "宿舍停电", "断电", "停电故障", "跳闸", "电闸", "空开");
    }

    private String classifyAnswer(String slot, String answer) {
        String normalized = normalize(answer);
        return switch (slot) {
            case "water_source" -> classifyWaterSource(normalized);
            case "router_indicator" -> classifyRouterIndicator(normalized);
            case "router_scope" -> classifyRouterScope(normalized);
            case "water_use_context" -> classifyWaterUseAnswer(answer);
            case "water_use_correlation" -> classifyYesNo(normalized,
                    List.of("其他时间也会", "没人在用水时也", "不只在别人用水时"),
                    List.of("只在别人用水时", "别人用水时才", "才会出现"));
            case "water_flow_context" -> classifyYesNo(normalized,
                    List.of("基本稳定", "没有变化", "没变化", "不变"),
                    List.of("也变化", "忽大忽小", "出水量变小"));
            case "power" -> classifyPower(normalized);
            case "already_tried" -> classifyTried(normalized);
            case "safety_sign", "outage_safety_sign" -> classifySafety(normalized);
            case "outage_scope" -> classifyOutageScope(normalized);
            case "outage_coverage" -> classifyOutageCoverage(normalized);
            default -> null;
        };
    }

    private String classifyPower(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚")) return "unknown";
        if (containsAny(answer, "没有反应", "没反应", "没电", "不亮", "都用不了", "都不能用",
                "没有通电", "停电")) return "no";
        if (containsAny(answer, "有反应", "有电", "指示灯亮", "能启动", "能用")) return "yes";
        return null;
    }

    private String classifyTried(String answer) {
        if (containsAny(answer, "还没", "没有尝试", "没尝试", "未尝试", "没试过", "尚未",
                "没处理过", "什么都没做", "没做过", "没有操作", "没操作")) {
            return "not_tried";
        }
        if (containsAny(answer, "试过", "尝试过", "重启", "清洁", "检查", "换了", "按了", "拔了",
                "处理过", "操作过")) {
            return "tried";
        }
        return null;
    }

    private String classifySafety(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚")) return "unknown";
        boolean negated = containsAny(answer, "没有焦味", "没闻到", "没有闻到", "没有烟", "没烟",
                "没有火花", "没火花", "没有异常", "无异常", "没有漏电", "没发现", "未发现",
                "未闻到", "未看到", "没有这些情况", "都没有", "没有听到", "没听到",
                "没有看到", "没看到", "没有异味", "无异味", "没有漏水", "没漏水");
        boolean contrast = containsAny(answer, "但是", "但有", "不过", "然而", "却有");
        if (DiagnosisRules.isEmergency(answer)) {
            return "yes";
        }
        if (negated && !contrast) return "no";
        if (containsAny(answer, "异常", "异味", "漏水", "发烫")) return "yes";
        if (negated || List.of("没有", "无", "都没有").contains(normalize(answer))) return "no";
        return null;
    }

    private String classifyOutageScope(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚")) return "unknown";
        if (containsAny(answer, "整栋", "整幢", "全楼", "整栋楼", "所有寝室")) {
            return "building";
        }
        if (containsAny(answer, "同层", "同一层", "整层", "楼道也", "其他寝室也")) return "floor";
        if (containsAny(answer, "只有本寝室", "仅本寝室", "就我们寝室", "只在我们寝室", "只有我们寝室")) {
            return "room";
        }
        return null;
    }

    private String classifyOutageCoverage(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚")) return "unknown";
        if (containsAny(answer, "部分", "有些设备", "只有几个", "个别设备")) return "partial";
        if (containsAny(answer, "所有电器", "所有设备", "全部没电", "全都没电", "任何电器都用不了",
                "都用不了")) return "all";
        return null;
    }

    private String classifyYesNo(String answer, List<String> noPhrases, List<String> yesPhrases) {
        if (containsAny(answer, "不确定", "不知道", "不清楚")) return "unknown";
        if (noPhrases.stream().anyMatch(answer::contains)) return "no";
        if (yesPhrases.stream().anyMatch(answer::contains)) return "yes";
        if (containsAny(answer, "不是", "不对", "没有", "没", "不会", "否")) return "no";
        if (isShortConfirmation(answer)) return "yes";
        return null;
    }

    /** Short standalone confirmations; kept exact-match so \"一会烫\" is not read as a \"yes\". */
    private boolean isShortConfirmation(String normalized) {
        return List.of("是", "是的", "是的呀", "对", "对的", "没错", "嗯", "嗯嗯",
                "有", "有的", "会", "确实", "算是", "应该是").contains(normalized);
    }

    private boolean isFreeDescription(String answer) {
        String normalized = normalize(answer);
        return !normalized.isBlank() && normalized.length() <= 300
                && !normalized.endsWith("?") && !normalized.endsWith("？")
                && !containsAny(normalized, "为什么", "怎么处理", "能不能", "可不可以")
                && !isPlaceholderOption(normalized)
                && classifyTried(normalized) == null;
    }

    /** 识别“其他，请直接描述 / 其他处理”这类不含信息的占位选项。 */
    private boolean isPlaceholderOption(String answer) {
        String normalized = normalize(answer);
        if (normalized.isEmpty()) return false;
        boolean other = normalized.contains("其他") || normalized.contains("其它");
        return other && containsAny(normalized, "直接描述", "描述", "补充", "处理");
    }

    private boolean isOutageRelatedAnswer(String answer) {
        return containsAny(normalize(answer), "寝室", "宿舍", "停电", "断电", "电器", "插座",
                "楼道", "楼层", "整栋", "照明", "用不了", "没电");
    }

    private boolean isOutageSlot(String slot) {
        return "outage_scope".equals(slot) || "outage_coverage".equals(slot)
                || "outage_safety_sign".equals(slot);
    }

    private String slotForQuestion(String question) {
        if (question == null) return null;
        return SLOT_RULES.stream()
                .filter(rule -> rule.question.equals(question))
                .map(SlotRule::slot)
                .findFirst()
                .orElse(null);
    }

    private boolean containsAny(String text, String... phrases) {
        return Arrays.stream(phrases).anyMatch(text::contains);
    }

    private String normalize(String text) {
        return text == null ? "" : text.toLowerCase().replaceAll("\\s+", "");
    }

    private boolean isHotWaterTemperatureIssue(DiagnosisContext ctx, List<DiagnosisResult.Match> matches) {
        if (matches == null || matches.isEmpty()) {
            return false;
        }
        List<String> evidenceTexts = matches.stream().filter(Objects::nonNull).limit(3)
                .map(match -> normalize((match.getTitle() == null ? "" : match.getTitle()) + " "
                        + (match.getQuestion() == null ? "" : match.getQuestion())))
                .toList();
        boolean temperatureEvidence = evidenceTexts.stream()
                .anyMatch(evidence -> containsAny(evidence, "水温", "忽冷忽热", "冷热", "一会烫", "一会凉", "忽上忽下"));
        if (!temperatureEvidence) {
            return false;
        }
        return "热水器".equals(normalizeEquipmentType(ctx.getEquipmentType()))
                || evidenceTexts.stream().anyMatch(evidence -> evidence.contains("热水器"));
    }

    private boolean isRouterRedLightIssue(DiagnosisContext ctx, List<DiagnosisResult.Match> matches) {
        if (!"路由器".equals(normalizeEquipmentType(ctx.getEquipmentType()))) {
            return false;
        }
        if (ctx.getCollectedSlots().containsKey("router_red_light")) {
            return true;
        }
        return matches != null && matches.stream().filter(Objects::nonNull).limit(3)
                .map(match -> normalize((match.getTitle() == null ? "" : match.getTitle()) + " "
                        + (match.getQuestion() == null ? "" : match.getQuestion())))
                .anyMatch(evidence -> containsAny(evidence, "红灯", "红色灯", "亮红", "闪红"));
    }

    private String collectText(String question, List<DiagnosisSession> history) {
        StringBuilder sb = new StringBuilder();
        if (question != null) sb.append(question).append(' ');
        if (history != null) {
            for (DiagnosisSession s : history) {
                if (s.getQuestion() != null) sb.append(s.getQuestion()).append(' ');
            }
        }
        return sb.toString();
    }

    private String detectEquipment(String text) {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put("空调", List.of("空调"));
        map.put("热水器", List.of("热水器", "洗澡水"));
        map.put("路由器", List.of("路由器", "wifi", "网络", "断网"));
        map.put("灯具", List.of("灯", "灯管", "台灯"));
        map.put("门锁", List.of("门锁", "钥匙", "门禁"));
        map.put("马桶", List.of("马桶", "坐便器"));
        map.put("水龙头", List.of("水龙头", "花洒", "淋浴"));
        map.put("插座", List.of("插座", "插排"));
        map.put("洗衣机", List.of("洗衣机"));
        map.put("冰箱", List.of("冰箱"));
        map.put("电风扇", List.of("电风扇", "风扇"));
        map.put("供电", List.of("停电", "断电", "寝室没电", "宿舍没电", "跳闸", "电闸", "空开", "空气开关"));
        for (Map.Entry<String, List<String>> e : map.entrySet()) {
            for (String kw : e.getValue()) {
                if ("灯".equals(kw)
                        && containsAny(text, "红灯", "红色灯", "亮红", "闪红")) {
                    continue;
                }
                if (text.contains(kw)) return e.getKey();
            }
        }
        return null;
    }

    private record SlotRule(String slot, String question, List<String> keywords,
                            List<String> suggestedAnswers) {}
}
