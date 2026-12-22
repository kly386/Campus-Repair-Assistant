package com.example.campusrepair.service.diagnosis;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.entity.DiagnosisSession;
import com.example.campusrepair.service.DiagnosisRules;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 引导式追问规划器（第一版：规则 + 知识结构，不使用其他 Top-K 标准问题）
 *
 * 自助诊断链路里负责"问什么、问到什么程度"：
 * SLOT_RULES 是槽位规则表（槽位名 → 追问文案 → 抽槽关键词 → 建议选项），
 * updateContext / applyPendingAnswer 负责从历史与本轮回答里抽槽，
 * planNextQuestion 按设备相关的优先级挑出下一个缺失槽位，一次只返回一个问题。
 * 全程受 MAX_CLARIFICATION_QUESTIONS=3 与 askedSlots 双重约束，保证同一槽位不被原样重复追问。
 * 产出的 pendingQuestion 随 structuredData 落库，下一轮由引擎识别学生是否已作答。
 */
@Component
public class DiagnosisQuestionPlanner {

    /* ---------- 固定追问文案与追问次数上限（改动会直接影响落库的历史问题文本） ---------- */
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

    /* ---------- 槽位规则表：槽位名 → 追问文案 → 抽槽关键词 → 前端建议选项（顺序即追问优先级兜底顺序） ---------- */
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

    /* ---------- 槽位收集：从历史与本轮回答里抽槽 ---------- */

    /**
     * 从"上一轮追问 + 学生本轮回答 + 全部历史问题"里抽取信息槽，写入 ctx.collectedSlots。
     *
     * @param ctx     本轮上下文，直接被就地修改（副作用：抽槽、推断并归一化 equipmentType）
     * @param question 学生本轮原话
     * @param history 本会话历史轮次，用于识别"上一轮问过哪个槽位"
     * 两条路径：① 上一轮确实问过该问题且这句是对它的回答 → 按答案分类落槽；
     * ② 否则退化为关键词命中落槽（值为 mentioned，只证明"提过"不证明"确认过"）。
     */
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

/** 热水器水源分类：unknown/central/gas/solar/heat_pump/electric/individual，无法判断返回 null。 */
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

/** 路由器指示灯回答分类：明确说了指示灯状态记 identified，不确定记 unknown，否则 null。 */
    private String classifyRouterIndicator(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚", "看不清")) return "unknown";
        if (containsAny(answer, "los", "pon", "wan", "internet", "光信号", "网络灯", "电源灯")) {
            return "identified";
        }
        return null;
    }

/** 断网范围分类：全宿舍 all / 个别设备 some / 不确定 unknown。 */
    private String classifyRouterScope(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚")) return "unknown";
        if (containsAny(answer, "所有设备", "全宿舍", "大家都", "所有人都")) return "all";
        if (containsAny(answer, "只有一台", "只有我的", "个别设备", "部分设备")) return "some";
        return null;
    }

    /**
     * 把学生对 pendingQuestion 的回答落进槽位（引擎在识别出"这句是在回答上一轮追问"时调用）。
     *
     * @param ctx             本轮上下文，就地写入 collectedSlots
     * @param answer          学生本轮原话
     * @param pendingQuestion 上一轮追问原文，用于反查它对应哪个槽位
     * 无副作用地直接返回：入参为空、或答案是"其他，请直接描述"这类占位选项时，
     * 不能把它当成已描述的现象存下来，否则会污染后续判断。
     */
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

/** 是否为热水器用水相关槽位（这几类不能用“是的”批量填）。 */
    private boolean isWaterSlot(String slot) {
        return "water_use_context".equals(slot)
                || "water_use_correlation".equals(slot)
                || "water_flow_context".equals(slot);
    }

    /**
     * 判断学生这句是不是在回答上一轮追问。
     *
     * @param answer          学生本轮原话
     * @param pendingQuestion 上一轮追问原文
     * @param options         上一轮随 structuredData 落库的建议选项（可空）
     * @return 是回答则返回 true；判定链依次为：选项精确匹配 → 是/否类短确认 →
     *         槽位答案分类命中 → 症状/路由器灯的自由描述 → 停电类相关回答
     *         （放得比较宽，宁可当成回答多收一个槽，也不要让追问卡死）
     */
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

/** 上一轮助手回答里是否问过指定追问（按问题文本包含关系判断）。 */
    private boolean wasAskedInLatestAnswer(String question, List<DiagnosisSession> history) {
        if (history == null || history.isEmpty()) {
            return false;
        }
        String answer = history.get(history.size() - 1).getAnswer();
        return answer != null && answer.contains(question);
    }

/** 用水上下文分类：同时/偶尔有人用水记 yes，明确否认记 no，不确定记 unknown。 */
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

/** 从历史对话里回溯“别人同时用水时是否也这样”的答案；最新一轮若正是该追问则用本轮问题分类。 */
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

/** 文本是否包含指定追问原文。 */
    private boolean containsQuestion(String answer, String question) {
        return answer != null && answer.contains(question);
    }

    /* ---------- 追问规划：一次只挑一个缺失槽位 ---------- */

    /**
     * 规划本轮要追问的下一个问题，并把追问状态写回 ctx。
     *
     * @param ctx     本轮上下文；副作用：设置 pendingQuestion、把槽位记入 askedSlots、
     *                clarificationCount+1（走 setPendingQuestion 时）
     * @param matches 本轮知识命中，用于识别"停电/路由器红灯/热水忽冷忽热"这类有专用追问链的场景
     * @return 追问文案；不需要问或已达上限时返回 null 并清空 pendingQuestion
     * 短路顺序：紧急/已试过/已建议报修或模式为报修、知识咨询 → 不问；
     * 达到 MAX_CLARIFICATION_QUESTIONS → 不问；专用追问链（停电、红灯、水温）→ 按其内部顺序问；
     * 否则按 prioritySlots 的优先级找第一个"既没收过槽也没问过"的槽位。
     */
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

/** 设备名归一化：把电热/燃热/太阳能/空气能等热水器细分统一归到“热水器”，空值返回 null。 */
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

    /**
     * 统一的"发起追问"出口：三步状态流转——记 pendingQuestion、把槽位标记为已问、追问计数+1。
     * 集中在这里是为了保证 askedSlots 和 clarificationCount 永远同步更新，
     * 避免某条追问路径漏记导致同一问题被原样再问一遍或无限追问。
     */
    private String setPendingQuestion(DiagnosisContext ctx, String question) {
        ctx.setPendingQuestion(question);
        String slot = slotForQuestion(question);
        if (slot != null) {
            ctx.getAskedSlots().add(slot);
        }
        ctx.setClarificationCount(ctx.getClarificationCount() + 1);
        return question;
    }

    /**
     * 取该追问在 SLOT_RULES 里登记的建议选项（前端渲染成快捷按钮）。
     *
     * @param pendingQuestion 追问原文，必须与规则表里的文案逐字一致
     * @return 选项列表；不认识的问题返回空表
     */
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

    /**
     * 带设备上下文的建议选项：症状追问在不同设备下选项差异很大
     * （热水器问"不出热水/忽冷忽热"，路由器问"全都连不上/只有一台"），
     * 没有匹配到设备或不是症状追问时回退到规则表默认选项。
     */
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

    /**
     * 停电场景专用追问链，按"范围 → 覆盖面 → 安全征兆"的顺序推进。
     * 为什么这么排：先问停电范围才能决定后面还值不值得问——
     * 整栋楼/同层都停电属于外部原因，学生自己处理不了，直接停问；
     * 只有"仅本寝室"或"范围不明"才继续问是否全屋没电、有没有焦味冒烟（安全征兆优先级最高）。
     */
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

/** 是否停电类问题：设备已识别为供电，或 Top1 命中标题/问题的证据含停电/跳闸/空开等关键词。 */
    private boolean isPowerOutageIssue(DiagnosisContext ctx, List<DiagnosisResult.Match> matches) {
        if ("供电".equals(ctx.getEquipmentType())) {
            return true;
        }
        DiagnosisResult.Match top = matches.get(0);
        String evidence = normalize((top.getTitle() == null ? "" : top.getTitle()) + " "
                + (top.getQuestion() == null ? "" : top.getQuestion()));
        return containsAny(evidence, "寝室停电", "宿舍停电", "断电", "停电故障", "跳闸", "电闸", "空开");
    }

    /* ---------- 回答分类：把口语答案归一化成槽位值（unknown/yes/no/room…） ---------- */

    /**
     * 槽位值分发器：按槽位名路由到对应分类器。
     * 返回 null 表示"这句没给出可用信息"，由调用方决定存自由描述还是存占位值（answered/mentioned）。
     */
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

/** 通电状态分类：明确没反应/没电/停电记 no，有电/有反应/灯亮记 yes，不确定记 unknown。 */
    private String classifyPower(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚")) return "unknown";
        if (containsAny(answer, "没有反应", "没反应", "没电", "不亮", "都用不了", "都不能用",
                "没有通电", "停电")) return "no";
        if (containsAny(answer, "有反应", "有电", "指示灯亮", "能启动", "能用")) return "yes";
        return null;
    }

/** 是否已尝试过处理：含“还没/没试过…”记 not_tried，含“试过/重启/检查…”记 tried，否则 null。 */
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

    /**
     * 安全征兆分类。难点在否定式："没闻到焦味/没看到火花"必须判成 no，
     * 但"没有烟，但是有焦味"里带转折词，否定不成立，仍要判 yes（有异常）。
     * 所以顺序是：先记否定词与转折词，再让高危词表优先，最后才看否定是否生效。
     */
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

/** 停电范围分类：整栋 building / 同层 floor / 仅本寝室 room / 不确定 unknown。 */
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

/** 寝室停电覆盖面分类：部分电器 partial / 全部电器 all / 不确定 unknown。 */
    private String classifyOutageCoverage(String answer) {
        if (containsAny(answer, "不确定", "不知道", "不清楚")) return "unknown";
        if (containsAny(answer, "部分", "有些设备", "只有几个", "个别设备")) return "partial";
        if (containsAny(answer, "所有电器", "所有设备", "全部没电", "全都没电", "任何电器都用不了",
                "都用不了")) return "all";
        return null;
    }

/** 通用是/否分类（按给定否定/肯定短语表 + 否定词 + 短确认词兜底），不确定记 unknown。 */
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

    /**
     * 什么算"可直接当症状描述的自由文本"：长度≤300、不是问句、
     * 不是"其他，请直接描述"这类占位选项、也没有被识别成"试过某处理"。
     * 满足才把学生原话整句存进 symptom_detail，避免把追问或选项误当现象。
     */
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

/** 自由回答是否仍与停电话题相关（含寝室/停电/电器/楼道等词），用于把模糊回答收回停电槽位。 */
    private boolean isOutageRelatedAnswer(String answer) {
        return containsAny(normalize(answer), "寝室", "宿舍", "停电", "断电", "电器", "插座",
                "楼道", "楼层", "整栋", "照明", "用不了", "没电");
    }

/** 是否为停电场景专用槽位。 */
    private boolean isOutageSlot(String slot) {
        return "outage_scope".equals(slot) || "outage_coverage".equals(slot)
                || "outage_safety_sign".equals(slot);
    }

/** 按追问原文反查槽位名（需与 SLOT_RULES 文案逐字一致），找不到返回 null。 */
    private String slotForQuestion(String question) {
        if (question == null) return null;
        return SLOT_RULES.stream()
                .filter(rule -> rule.question.equals(question))
                .map(SlotRule::slot)
                .findFirst()
                .orElse(null);
    }

/** 文本是否包含任一给定短语。 */
    private boolean containsAny(String text, String... phrases) {
        return Arrays.stream(phrases).anyMatch(text::contains);
    }

/** 文本归一化：null 转空串、转小写并去掉全部空白字符。 */
    private String normalize(String text) {
        return text == null ? "" : text.toLowerCase().replaceAll("\\s+", "");
    }

/** 是否热水器水温异常（忽冷忽热/水温）问题：Top3 证据含水温类词，且设备/证据指向热水器。 */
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

/** 是否路由器红灯问题：设备为路由器，且槽位已标记红灯或 Top3 证据含红灯类词。 */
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

    /* ---------- 文本工具与设备识别 ---------- */

/** 收集本轮问题 + 历史会话所有问题文本，供设备推断使用。 */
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

/** 轻量设备识别（按关键词表首个命中返回设备名）；提到“红灯”时跳过“灯”字避免误判为灯具。 */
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
                    // 提到"红灯"时不把"灯"判成灯具：红灯通常是路由器指示灯，交给路由器分支
                    continue;
                }
                if (text.contains(kw)) return e.getKey();
            }
        }
        return null;
    }

    /**
     * 一条槽位规则。question 必须与历史记录里落库的问题文本逐字一致，
     * wasAskedInLatestAnswer / slotForQuestion 都靠字符串精确匹配来反查槽位，改动文案会断开关联。
     */
    private record SlotRule(String slot, String question, List<String> keywords,
                            List<String> suggestedAnswers) {}
}
