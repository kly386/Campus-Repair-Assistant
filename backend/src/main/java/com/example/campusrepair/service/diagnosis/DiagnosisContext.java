package com.example.campusrepair.service.diagnosis;

import lombok.Data;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 单次诊断上下文（由历史+当前输入+检索结果组装）
 */
@Data
public class DiagnosisContext {
    private DiagnosisMode mode;
    private String equipmentType;
    private String faultType;
    /** 已确认的信息槽，如 power/on_off/noise/error_code 等 */
    private Map<String, String> collectedSlots = new HashMap<>();
    /** 本轮待用户回答的问题（若有） */
    private String pendingQuestion;
    /** 已经问过的槽位，避免同一问题被原样重复追问。 */
    private Set<String> askedSlots = new LinkedHashSet<>();
    /** Number of clarification questions already asked in this diagnosis. */
    private int clarificationCount;
    private Long selectedKnowledgeId;
    private int turnCount;
    private boolean repairRecommended;
    private String safetyLevel;
    private Boolean selfCheckAllowed;
    private String reportCondition;
    private Double topSimilarity;
    private boolean lowConfidence;
    private boolean emergency;
    private boolean offTopic;
    private boolean closing;
    private boolean triedBefore;
    private boolean needsContext;
}
