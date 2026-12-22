package com.example.campusrepair.service.diagnosis;

import lombok.Data;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 单次诊断上下文（由历史+当前输入+检索结果组装）
 *
 * 一次问答内的共享状态对象，贯穿安全闸门 → 模式判定 → 追问规划整条链路：
 * DiagnosisEngine 先从上一轮 structuredData 恢复槽位与已问槽，再由 DiagnosisQuestionPlanner
 * 的 updateContext / applyPendingAnswer 抽取本轮信息填充本对象，最后交给
 * DiagnosisSafetyGuard 与 DiagnosisModeResolver 做安全与模式判定。
 * 本轮结束时 collectedSlots / askedSlots / clarificationCount 等会随 structuredData 落库，
 * 下一轮读回即可让"追问状态机"跨轮次延续。
 */
@Data
public class DiagnosisContext {
    /** 本轮判定出的诊断模式，决定提示词分支与 nextAction */
    private DiagnosisMode mode;
    /** 识别出的设备类型（空调/热水器/路由器…），追问优先级跟着它走 */
    private String equipmentType;
    /** 故障类型，多来自命中知识条目的分类字段 */
    private String faultType;
    /** 已确认的信息槽，如 power/on_off/noise/error_code 等 */
    private Map<String, String> collectedSlots = new HashMap<>();
    /** 本轮待用户回答的问题（若有） */
    private String pendingQuestion;
    /** 已经问过的槽位，避免同一问题被原样重复追问。 */
    private Set<String> askedSlots = new LinkedHashSet<>();
    /** Number of clarification questions already asked in this diagnosis. */
    private int clarificationCount;
    /** 本轮主命中知识条目 ID（文档分块命中时为 null，不能当知识 ID 回填） */
    private Long selectedKnowledgeId;
    /** 当前是第几轮对话（含本轮） */
    private int turnCount;
    /** 是否应转报修：上一轮已明确建议报修，或命中知识标注禁止学生自检 */
    private boolean repairRecommended;
    /** 命中知识的安全等级，HIGH 时安全闸门拦截自行处理 */
    private String safetyLevel;
    /** 知识库是否允许学生自行自检，false 时强制转报修 */
    private Boolean selfCheckAllowed;
    /** 知识库写明的报修条件，拼进转报修文案里给学生看 */
    private String reportCondition;
    /** Top-1 相似度，用于置信度分档（LIKE 降级检索时为 null） */
    private Double topSimilarity;
    /** 相似度低于配置阈值：先声明把握不大，并优先补问缺失槽位 */
    private boolean lowConfidence;
    /** 命中高危词或安全闸门拦截：只给安全提示，不输出操作步骤 */
    private boolean emergency;
    /** 与维修无关的闲聊：走固定拒答文案 */
    private boolean offTopic;
    /** 收尾语（"好的我试试"等整句命中）：短回一句，不再检索追问 */
    private boolean closing;
    /** 用户反馈上轮建议试过无效：不再让他重复试，倾向引导报修 */
    private boolean triedBefore;
    /** 无历史且无知识命中却像追问：怕误判，先让学生补充设备与现象 */
    private boolean needsContext;
}
