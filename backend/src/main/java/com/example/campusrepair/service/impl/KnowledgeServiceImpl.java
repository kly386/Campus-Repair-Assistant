package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.datasource.Slave;
import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.dto.KnowledgeDetailDTO;
import com.example.campusrepair.dto.KnowledgeSaveRequest;
import com.example.campusrepair.dto.KnowledgeStepDTO;
import com.example.campusrepair.entity.DiagnosisSession;
import com.example.campusrepair.entity.KnowledgeHistory;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.KnowledgeStep;
import com.example.campusrepair.event.KnowledgeChangedEvent;
import com.example.campusrepair.repository.DiagnosisSessionRepository;
import com.example.campusrepair.repository.KnowledgeHistoryRepository;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.KnowledgeStepRepository;
import com.example.campusrepair.service.DiagnosisRules;
import com.example.campusrepair.service.AiMultimodalService;
import com.example.campusrepair.service.KnowledgeService;
import com.example.campusrepair.service.KnowledgeVectorCache;
import com.example.campusrepair.service.diagnosis.EvidenceRelevanceFilter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 知识库业务实现（knowledge_base 唯一数据源）
 *
 * @Description CRUD（写历史快照）/审核四态流转/回滚/软删/浏览/搜索/helpful，
 *              以及诊断问答落库。检索统一委托 KnowledgeVectorCache：
 *              启动全量向量进内存、余弦 Top3、异常降级 MySQL keywords LIKE。
 *              P0 修复：所有写操作事务提交后发布 KnowledgeChangedEvent，
 *              由监听器自动重建向量索引；反馈 markSolved 幂等，防重复计数。
 * @Author 闵娟
 * @Date 2026-11-17
 * @Version 1.2
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeServiceImpl implements KnowledgeService {

    /** 审核状态机合法取值 */
    private static final Set<String> REVIEW_STATUSES = Set.of("PENDING", "APPROVED", "REJECTED", "OFFLINE");
    private static final Set<String> SAFETY_LEVELS = Set.of("LOW", "MEDIUM", "HIGH");
    private static final Set<String> RISK_LEVELS = Set.of("LOW", "MEDIUM", "HIGH");

    private final KnowledgeBaseRepository knowledgeRepository;
    private final KnowledgeHistoryRepository knowledgeHistoryRepository;
    private final DiagnosisSessionRepository diagnosisSessionRepository;
    private final KnowledgeStepRepository knowledgeStepRepository;
    private final KnowledgeVectorCache knowledgeVectorCache;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final com.example.campusrepair.service.KnowledgeRetrievalService knowledgeRetrievalService;
    private final com.example.campusrepair.config.RagProperties ragProperties;
    private final com.example.campusrepair.service.AiMultimodalService aiMultimodalService;

    /* ---------- 管理员端 ---------- */

    /**
     * 新增知识条目。
     *
     * @param request 结构化内容（标题/问答/分类/步骤等），字段做 trim 与枚举归一校验
     * @return 落库后的条目：初始 PENDING、index_status=PENDING、content_version=1、source=MANUAL
     * 副作用：全量替换 knowledge_step；发布 KnowledgeChangedEvent(CREATE)——
     *         监听器在事务提交后才重建（AFTER_COMMIT），PENDING 条目不进正式检索，此处事件仅兜底刷缓存
     */
    @Override
    @Transactional
    public KnowledgeBase create(KnowledgeSaveRequest request) {
        validateStructuredFields(request, "PENDING");
        LocalDateTime now = LocalDateTime.now();
        KnowledgeBase kb = new KnowledgeBase();
        applyRequest(kb, request);
        kb.setSource("MANUAL");
        kb.setHelpful(0);
        kb.setReviewStatus("PENDING");
        kb.setIsDeleted(false);
        kb.setContentVersion(1);
        kb.setIndexStatus("PENDING");
        kb.setIndexModifiedAt(null);
        kb.setGmtCreate(now);
        kb.setGmtModified(now);
        KnowledgeBase saved = knowledgeRepository.save(kb);
        replaceSteps(saved.getId(), request.getSteps(), now);
        // 新知识默认 PENDING 不进学生索引，但同样触发重建：
        // 一方面确认缓存不含该条目，另一方面兜底将来"直接创建即上架"的入口
        eventPublisher.publishEvent(new KnowledgeChangedEvent(saved.getId(), "CREATE"));
        return saved;
    }

    /**
     * 编辑知识条目。
     * 先把当前内容快照进 knowledge_history（只增不改，形成版本链），再覆盖新内容并版本号 +1；
     * 仅已上架（APPROVED）条目把 index_status 重置为 PENDING，等待重建完成后再进正式检索。
     * 副作用：替换 knowledge_step、发布 KnowledgeChangedEvent(UPDATE)。
     */
    @Override
    @Transactional
    public KnowledgeBase update(Long id, KnowledgeSaveRequest request) {
        KnowledgeBase kb = requireKnowledge(id);
        validateStructuredFields(request, kb.getReviewStatus());
        // 编辑前快照当前内容进历史，形成版本链（只增不改）
        knowledgeHistoryRepository.save(snapshot(kb));
        applyRequest(kb, request);
        kb.setContentVersion(kb.getContentVersion() == null ? 2 : kb.getContentVersion() + 1);
        // 内容变了，索引状态先标为 PENDING，等重建监听器/刷新实际完成后再由缓存状态体现；
        // 未审核知识本来也不进正式检索。
        if ("APPROVED".equals(kb.getReviewStatus())) {
            kb.setIndexStatus("PENDING");
        }
        kb.setGmtModified(LocalDateTime.now());
        KnowledgeBase saved = knowledgeRepository.save(kb);
        replaceSteps(saved.getId(), request.getSteps(), saved.getGmtModified());
        eventPublisher.publishEvent(new KnowledgeChangedEvent(saved.getId(), "UPDATE"));
        return saved;
    }

    /**
     * 审核状态四态流转（PENDING/APPROVED/REJECTED/OFFLINE）。
     *
     * @param reviewStatus 目标状态，null/非法值抛 400
     * @return 更新后的条目。副作用：APPROVED 前先做高风险校验，index_status 随目标态联动
     *         （通过→PENDING 等重建，其余→OFFLINE 不进检索），发布 KnowledgeChangedEvent(REVIEW:<目标态>)
     */
    @Override
    @Transactional
    public KnowledgeBase review(Long id, String reviewStatus) {
        String target = reviewStatus == null ? "" : reviewStatus.trim().toUpperCase();
        if (!REVIEW_STATUSES.contains(target)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "审核状态不合法：" + reviewStatus + "（允许值 PENDING/APPROVED/REJECTED/OFFLINE）");
        }
        KnowledgeBase kb = requireKnowledge(id);
        validateForReview(kb, target);
        kb.setReviewStatus(target);
        if ("APPROVED".equals(target)) {
            kb.setIndexStatus("PENDING"); // 审核通过后等待索引重建进入正式检索
        } else {
            kb.setIndexStatus(target.equals("PENDING") ? "PENDING" : "OFFLINE");
        }
        kb.setGmtModified(LocalDateTime.now());
        KnowledgeBase saved = knowledgeRepository.save(kb);
        eventPublisher.publishEvent(new KnowledgeChangedEvent(saved.getId(), "REVIEW:" + target));
        return saved;
    }

    /**
     * 回滚到指定历史版本。
     *
     * @param historyId knowledge_history 主键，不存在抛 404
     * @return 回滚后的条目。步骤：还原快照字段（V1 旧快照缺结构化字段时保留现值）→
     *         对当前内容再存一次快照（回滚本身也可再回滚）→ 版本号 +1 →
     *         替换 knowledge_step（仅 V2 快照含步骤）→ 发布 KnowledgeChangedEvent(ROLLBACK)
     */
    @Override
    @Transactional
    public KnowledgeBase rollback(Long historyId) {
        KnowledgeHistory history = knowledgeHistoryRepository.findById(historyId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "History version not found: " + historyId));
        KnowledgeBase kb = requireKnowledge(history.getKnowledgeId());
        boolean hasV2Snapshot = history.getKeyword() != null;
        List<KnowledgeStepDTO> rollbackSteps = hasV2Snapshot
                ? readStepsSnapshot(history.getStepsJson())
                : stepsToDTO(knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(kb.getId()));
        String restoredSafetyLevel = hasV2Snapshot ? history.getSafetyLevel() : kb.getSafetyLevel();
        String restoredReportCondition = hasV2Snapshot ? history.getReportCondition() : kb.getReportCondition();
        validateHighRiskKnowledge(restoredSafetyLevel, restoredReportCondition, rollbackSteps,
                "APPROVED".equals(history.getReviewStatus()));
        // Snapshot current state before rollback so rollback itself is versioned.
        knowledgeHistoryRepository.save(snapshot(kb));

        kb.setTitle(history.getTitle());
        kb.setQuestion(history.getQuestion());
        kb.setAnswer(history.getAnswer());
        kb.setReviewStatus(history.getReviewStatus());
        // Legacy snapshots predate V2 fields; preserve current values when they are absent.
        if (hasV2Snapshot) {
            kb.setKeyword(history.getKeyword());
            kb.setCategoryId(history.getCategoryId());
            kb.setEquipmentType(history.getEquipmentType());
            kb.setFaultType(history.getFaultType());
            kb.setSymptom(history.getSymptom());
            kb.setSynonyms(history.getSynonyms());
            kb.setPossibleCauses(history.getPossibleCauses());
            kb.setSafetyLevel(history.getSafetyLevel());
            kb.setSelfCheckAllowed(history.getSelfCheckAllowed());
            kb.setReportCondition(history.getReportCondition());
        }
        kb.setContentVersion(kb.getContentVersion() == null ? 2 : kb.getContentVersion() + 1);
        kb.setIndexStatus("APPROVED".equals(kb.getReviewStatus()) ? "PENDING" : "OFFLINE");
        kb.setGmtModified(LocalDateTime.now());
        KnowledgeBase saved = knowledgeRepository.save(kb);
        if (hasV2Snapshot) {
            replaceSteps(saved.getId(), rollbackSteps, saved.getGmtModified());
        }
        log.info("Knowledge {} rolled back to history {} by {}", kb.getId(), historyId, AuthContext.userId());
        eventPublisher.publishEvent(new KnowledgeChangedEvent(saved.getId(), "ROLLBACK"));
        return saved;
    }

    /** 软删除（is_deleted=true，不物理删）；发 DELETE 事件后监听器重建，该条目即从内存缓存剔除 */
    @Override
    @Transactional
    public void delete(Long id) {
        KnowledgeBase kb = requireKnowledge(id);
        kb.setIsDeleted(true);
        kb.setGmtModified(LocalDateTime.now());
        knowledgeRepository.save(kb);
        eventPublisher.publishEvent(new KnowledgeChangedEvent(kb.getId(), "DELETE"));
    }

    /** 管理端列表：状态/分类为空表示不过滤；@Slave 走从库读，避免大列表查询压主库 */
    @Override
    @Slave
    public List<KnowledgeBase> adminList(String reviewStatus, Long categoryId) {
        String status = reviewStatus == null || reviewStatus.isBlank()
                ? null : reviewStatus.trim().toUpperCase();
        return knowledgeRepository.adminList(status, categoryId);
    }

    /** 管理端详情：主表 + knowledge_step 步骤组装为 DTO；@Slave 走从库读 */
    @Override
    @Slave
    public KnowledgeDetailDTO adminDetail(Long id) {
        KnowledgeBase kb = requireKnowledge(id);
        List<KnowledgeStep> steps = knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(id);
        return toDetailDTO(kb, steps);
    }

    /** 条目版本快照列表（update/rollback 前写入），按 id 升序；@Slave 走从库读 */
    @Override
    @Slave
    public List<KnowledgeHistory> history(Long knowledgeId) {
        return knowledgeHistoryRepository.findByKnowledgeIdOrderByIdAsc(knowledgeId);
    }

    /* ---------- 学生端 ---------- */

    /** 学生端浏览：browseApproved 仅返回已上架且未删除条目，categoryId 可空；@Slave 走从库读 */
    @Override
    @Slave
    public List<KnowledgeBase> browse(Long categoryId) {
        return knowledgeRepository.browseApproved(categoryId);
    }

    /** 学生端关键词搜索（MySQL LIKE）；空白关键词不查库直接返回空列表；@Slave 走从库读 */
    @Override
    @Slave
    public List<KnowledgeBase> search(String keyword) {
        String q = keyword == null ? "" : keyword.trim();
        if (q.isEmpty()) {
            return List.of();
        }
        return knowledgeRepository.searchApproved(q);
    }

    /**
     * 点赞 helpful +1 并返回最新计数。
     * 计数由 SQL 原子自增（incrementHelpful），命中 0 行说明条目不存在或未上架，抛 404。
     */
    @Override
    @Transactional
    public long helpful(Long id) {
        int rows = knowledgeRepository.incrementHelpful(id);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "知识条目不存在或未上架：" + id);
        }
        return knowledgeRepository.findByIdAndIsDeletedFalse(id)
                .map(kb -> kb.getHelpful().longValue())
                .orElse(0L);
    }

    /* ---------- 自助诊断（RAG 问答） ---------- */

    /** 无附件兼容入口，直接委托 4 参重载 */
    @Override
    public DiagnosisResult ask(Long userId, String question, String conversationId) {
        return ask(userId, question, conversationId, null);
    }

    /**
     * 自助诊断问答（RAG）核心入口。
     *
     * 流程：附件图片先做多模态识别（非报修图片短路不检索，直接给澄清回复）→
     * 统一委托 KnowledgeRetrievalService 检索（hybrid/向量/LIKE，含文档分块兜底）→
     * EvidenceRelevanceFilter 相关性过滤 → 按 Top1 相似度定置信度与诊断模式
     * （应急提问强制转报修 REPAIR_REDIRECT）→ 落 diagnosis_session。
     *
     * @param userId 提问学生 id，用于图片识别上下文与会话归属
     * @param question 学生问题，空白抛 400；可已被 DiagnosisEngine 拼过图片上下文
     * @param conversationId 多轮会话 id，用于检索锚定与会话关联
     * @param attachmentIds 图片附件 id，可空；问题未带"【图片识别"标记时才做图像识别
     * @return 含 answer/matches/evidence/searchMode/sessionId 的诊断结果
     * 副作用：写入一条 diagnosis_session（本方法无 @Transactional，检索与落库不在同一事务内）
     */
    @Override
    public DiagnosisResult ask(Long userId, String question, String conversationId, java.util.List<Long> attachmentIds) {
        String q = question == null ? "" : question.trim();
        if (q.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Question must not be empty");
        }
        String diagnosisQuestion = q;
        boolean nonRepairImage = q.contains("【图片识别：非报修");
        String imageNonRepairReason = nonRepairImage && aiMultimodalService != null
                ? aiMultimodalService.imageReasonFromContext(q) : "";
        // Guard: DiagnosisEngine may already have appended image context into question.
        if (attachmentIds != null && !attachmentIds.isEmpty() && !q.contains("【图片识别")) {
            String imageContext = "";
            try {
                AiMultimodalService.ImageInsight insight = aiMultimodalService == null ? null
                        : aiMultimodalService.inspectImagesForDiagnosis(userId, attachmentIds, q);
                if (insight != null) {
                    nonRepairImage = insight.nonRepair();
                    imageNonRepairReason = insight.reason();
                    imageContext = insight.context();
                }
            } catch (Exception e) {
                log.warn("image context build failed, continue text-only: {}", e.getMessage());
            }
            if (imageContext != null && !imageContext.isBlank()) {
                diagnosisQuestion = q + "\n\n" + imageContext;
            }
        }

        DiagnosisResult result = new DiagnosisResult();
        // 统一走检索服务：非 hybrid 时它内部仍用内存向量 + LIKE，但会补上文档分块兜底
        List<DiagnosisResult.Match> rawMatches = List.of();
        String observedMode = null;
        if (!nonRepairImage) {
            rawMatches = knowledgeRetrievalService.search(diagnosisQuestion, userId, conversationId, null);
            observedMode = knowledgeRetrievalService.consumeLastSearchMode();
        }
        List<DiagnosisResult.Match> matches = nonRepairImage ? List.of()
                : EvidenceRelevanceFilter.filter(diagnosisQuestion, rawMatches);
        boolean vectorMode = matches.stream().anyMatch(m -> m.getSimilarity() != null);
        String normalizedObserved = normalizeSearchMode(observedMode);
        String mode = nonRepairImage ? "IMAGE"
                : normalizedObserved != null ? normalizedObserved
                : (ragProperties.isHybridEnabled() ? "HYBRID" : (vectorMode ? "VECTOR" : "LIKE"));
        result.setSearchMode(mode);
        Double topSimilarity = matches.isEmpty() ? null : matches.get(0).getSimilarity();
        result.setConfidenceScore(topSimilarity);
        // P2: in hybrid mode RRF score is not cosine similarity; use vectorSimilarity carried by match when available.
        // When only BM25/no vector score exists, keep conservative LOW.
        result.setConfidenceLevel(confidenceLevel(topSimilarity, matches.isEmpty()));
        if (nonRepairImage) {
            // 图片明显不是宿舍设施（如 X 光片、人物照）：不检索知识库，也不硬套宿舍故障。
            result.setAnswer(aiMultimodalService == null
                    ? "这张图片看起来不属于宿舍设施报修范围。"
                    : aiMultimodalService.nonRepairReply(imageNonRepairReason));
            result.setDiagnosisMode("KNOWLEDGE_QA");
            result.setNextAction("ANSWER");
        } else if (matches.isEmpty()) {
            result.setAnswer("知识库里暂时没有和这句话对应的维修条目。请补充设备名称和具体现象，或直接提交报修工单。");
            result.setDiagnosisMode("REPAIR_REDIRECT");
            result.setNextAction("REDIRECT_REPAIR");
        } else {
            DiagnosisResult.Match top = matches.get(0);
            result.setAnswer(top.getAnswer());
            result.setCategoryId(top.getCategoryId());
            boolean related = DiagnosisRules.isRepairRelated(q);
            String conf = result.getConfidenceLevel();
            if (!related) {
                result.setDiagnosisMode("KNOWLEDGE_QA");
                result.setNextAction("ANSWER");
            } else if ("HIGH".equals(conf) || "MEDIUM".equals(conf) || (conf == null && topSimilarity == null && ragProperties.isHybridEnabled())) {
                // hybrid BM25-only (no vector score) still gives a usable hit; guide user with caution
                result.setDiagnosisMode("GUIDED_DIAGNOSIS");
                result.setNextAction("ANSWER");
            } else {
                result.setDiagnosisMode("GUIDED_DIAGNOSIS");
                result.setNextAction("ASK_QUESTION");
            }
        }
        result.setMatches(matches);
        result.setEvidence(buildEvidence(matches));
        result.setConversationId(conversationId);

        String emergencyLevel = DiagnosisRules.emergencyLevel(DiagnosisRules.isEmergency(q));
        result.setEmergencyLevel(emergencyLevel);
        if (DiagnosisRules.isEmergency(q)) {
            result.setDiagnosisMode("REPAIR_REDIRECT");
            result.setNextAction("REDIRECT_REPAIR");
        }

        // Persist diagnosis session (aborted defaults false)
        DiagnosisSession session = new DiagnosisSession();
        session.setUserId(userId);
        session.setConversationId(conversationId);
        session.setQuestion(q);
        session.setAnswer(result.getAnswer());
        session.setEmergencyLevel(emergencyLevel);
        if (!matches.isEmpty()) {
            DiagnosisResult.Match top = matches.get(0);
            // 文档分块的 id 是 chunkId，不能写进 matched_kb_id（会污染下一轮的追问锚定）
            if (!"DOCUMENT_CHUNK".equals(top.getSourceType())) {
                session.setMatchedKbId(top.getId());
                session.setCategoryId(top.getCategoryId());
            }
            if (top.getSimilarity() != null) {
                session.setSimilarity(java.math.BigDecimal.valueOf(top.getSimilarity())
                        .setScale(3, java.math.RoundingMode.HALF_UP));
            }
        }
        session.setIsSolved(null);
        session.setAborted(false);
        session.setGmtCreate(LocalDateTime.now());
        session.setGmtModified(LocalDateTime.now());
        DiagnosisSession saved = diagnosisSessionRepository.save(session);
        result.setSessionId(saved.getId());
        return result;
    }

    /**
     * 学生反馈会话"是否解决"，幂等设计防重复计数。
     *
     * 幂等点：updateSolvedIfChanged 仅在 is_solved 实际变化时命中 1 行，命中 0 行直接返回；
     * 仅状态发生翻转才调整 helpful——首次标解决 +1，改回未解决 -1。
     *
     * @param userId 仅允许评价本人会话，否则抛 403；会话不存在抛 404
     */
    @Override
    @Transactional
    public void markSolved(Long sessionId, Long userId, boolean solved) {
        DiagnosisSession session = diagnosisSessionRepository.findById(sessionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found: " + sessionId));
        if (!session.getUserId().equals(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You can only rate your own session");
        }
        Boolean previous = session.getIsSolved();
        int updated = diagnosisSessionRepository.updateSolvedIfChanged(
                sessionId, userId, solved, LocalDateTime.now());
        if (updated == 0) {
            return;
        }
        Long kbId = session.getMatchedKbId();
        if (kbId == null) {
            return;
        }
        if (solved && !Boolean.TRUE.equals(previous)) {
            knowledgeRepository.incrementHelpful(kbId);
        } else if (!solved && Boolean.TRUE.equals(previous)) {
            knowledgeRepository.decrementHelpful(kbId);
        }
    }

    /* ---------- private helpers ---------- */

/** 按 ID 取未删除知识条目，不存在抛 404。 */
    private KnowledgeBase requireKnowledge(Long id) {
        return knowledgeRepository.findByIdAndIsDeletedFalse(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Knowledge item not found: " + id));
    }

    /**
     * 把知识条目当前内容拷贝为历史快照，操作人取当前登录人。
     * 快照含步骤 JSON（供 rollback 还原），knowledge_history 只增不改；仅组装实体，由调用方 save。
     */
    private KnowledgeHistory snapshot(KnowledgeBase kb) {
        KnowledgeHistory h = new KnowledgeHistory();
        h.setKnowledgeId(kb.getId());
        h.setTitle(kb.getTitle());
        h.setQuestion(kb.getQuestion());
        h.setAnswer(kb.getAnswer());
        h.setReviewStatus(kb.getReviewStatus());
        h.setOperatorId(AuthContext.userId());
        h.setKeyword(kb.getKeyword());
        h.setCategoryId(kb.getCategoryId());
        h.setEquipmentType(kb.getEquipmentType());
        h.setFaultType(kb.getFaultType());
        h.setSymptom(kb.getSymptom());
        h.setSynonyms(kb.getSynonyms());
        h.setPossibleCauses(kb.getPossibleCauses());
        h.setSafetyLevel(kb.getSafetyLevel());
        h.setSelfCheckAllowed(kb.getSelfCheckAllowed());
        h.setReportCondition(kb.getReportCondition());
        h.setContentVersion(kb.getContentVersion());
        List<KnowledgeStep> steps = knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(kb.getId());
        h.setStepsJson(toJson(stepsToDTO(steps)));
        LocalDateTime now = LocalDateTime.now();
        h.setGmtCreate(now);
        h.setGmtModified(now);
        return h;
    }

    /** 把请求字段覆盖到实体：trim、枚举归一（非法抛 400）、字符串列表序列化为 JSON 存列 */
    private void applyRequest(KnowledgeBase kb, KnowledgeSaveRequest request) {
        kb.setTitle(request.getTitle());
        kb.setKeyword(request.getKeyword().trim());
        kb.setQuestion(request.getQuestion().trim());
        kb.setAnswer(request.getAnswer());
        kb.setCategoryId(request.getCategoryId());
        kb.setEquipmentType(trimToNull(request.getEquipmentType()));
        kb.setFaultType(trimToNull(request.getFaultType()));
        kb.setSymptom(trimToNull(request.getSymptom()));
        kb.setSynonyms(toJson(normalizeStringList(request.getSynonyms())));
        kb.setPossibleCauses(toJson(normalizeStringList(request.getPossibleCauses())));
        kb.setSafetyLevel(normalizeEnum(request.getSafetyLevel(), SAFETY_LEVELS, "安全等级"));
        kb.setSelfCheckAllowed(request.getSelfCheckAllowed());
        kb.setReportCondition(trimToNull(request.getReportCondition()));
    }

    /** 步骤全量替换：先删旧再插新（无软删）；空/全空白列表视为清空，步骤顺序缺省时按插入序补 */
    private void replaceSteps(Long knowledgeId, List<KnowledgeStepDTO> stepDTOs, LocalDateTime now) {
        knowledgeStepRepository.deleteByKnowledgeId(knowledgeId);
        if (stepDTOs == null || stepDTOs.isEmpty()) {
            return;
        }
        List<KnowledgeStep> rows = new ArrayList<>();
        int order = 1;
        for (KnowledgeStepDTO dto : stepDTOs) {
            if (dto == null || isBlank(dto.getInstruction())) {
                continue;
            }
            KnowledgeStep step = new KnowledgeStep();
            step.setKnowledgeId(knowledgeId);
            step.setStepOrder(dto.getStepOrder() != null && dto.getStepOrder() > 0 ? dto.getStepOrder() : order);
            step.setInstruction(dto.getInstruction().trim());
            step.setSuccessCriteria(trimToNull(dto.getSuccessCriteria()));
            step.setRiskLevel(normalizeEnum(dto.getRiskLevel(), RISK_LEVELS, "步骤风险等级"));
            step.setRequiresProfessional(Boolean.TRUE.equals(dto.getRequiresProfessional()));
            step.setGmtCreate(now);
            step.setGmtModified(now);
            rows.add(step);
            order++;
        }
        if (!rows.isEmpty()) {
            knowledgeStepRepository.saveAll(rows);
        }
    }

    /** 解析历史 stepsJson 快照；解析失败抛 409 并中止回滚——宁可不回滚也不写坏数据 */
    private List<KnowledgeStepDTO> readStepsSnapshot(String stepsJson) {
        if (isBlank(stepsJson)) {
            return List.of();
        }
        try {
            List<KnowledgeStepDTO> steps = objectMapper.readValue(
                    stepsJson, new TypeReference<List<KnowledgeStepDTO>>() {});
            return steps == null ? List.of() : steps;
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "历史步骤快照无法读取，未执行回滚", e);
        }
    }

    /** 保存前校验：高风险知识规则 + 有步骤时每步必须显式声明 requiresProfessional 且风险等级合法 */
    private void validateStructuredFields(KnowledgeSaveRequest request, String reviewStatus) {
        String safety = normalizeEnum(request.getSafetyLevel(), SAFETY_LEVELS, "安全等级");
        List<KnowledgeStepDTO> steps = request.getSteps();
        validateHighRiskKnowledge(safety, request.getReportCondition(), steps,
                "APPROVED".equals(reviewStatus));
        boolean hasSteps = steps != null && steps.stream().anyMatch(s -> s != null && !isBlank(s.getInstruction()));
        if (hasSteps) {
            for (int i = 0; i < steps.size(); i++) {
                KnowledgeStepDTO s = steps.get(i);
                if (s == null || isBlank(s.getInstruction())) {
                    continue;
                }
                if (s.getRequiresProfessional() == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "第 " + (i + 1) + " 步必须明确 requiresProfessional（是否必须由专业人员处理）");
                }
                normalizeEnum(s.getRiskLevel(), RISK_LEVELS, "步骤风险等级");
            }
        }
    }

    /** 审核流转前校验：仅目标态为 APPROVED（真正上架）时做高风险校验，其余状态直接放行 */
    private void validateForReview(KnowledgeBase kb, String targetStatus) {
        if (!"APPROVED".equals(targetStatus)) {
            return;
        }
        List<KnowledgeStepDTO> steps = stepsToDTO(
                knowledgeStepRepository.findByKnowledgeIdOrderByStepOrderAsc(kb.getId()));
        validateHighRiskKnowledge(kb.getSafetyLevel(), kb.getReportCondition(), steps, true);
    }

    /** HIGH 安全等级约束：不得含学生可自行操作的步骤；已上架（approved）时必须填报修条件 */
    private void validateHighRiskKnowledge(String safetyLevel, String reportCondition,
                                           List<KnowledgeStepDTO> steps, boolean approved) {
        if (!"HIGH".equals(safetyLevel)) {
            return;
        }
        boolean anyStudentStep = steps != null && steps.stream()
                .filter(step -> step != null && !isBlank(step.getInstruction()))
                .anyMatch(step -> !Boolean.TRUE.equals(step.getRequiresProfessional()));
        if (anyStudentStep) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "HIGH 安全等级知识不能包含学生自行操作步骤");
        }
        if (approved && isBlank(reportCondition)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "HIGH 安全等级已审核知识必须填写报修条件");
        }
    }

    /** 组装管理端详情 DTO：主表字段 + 结构化字段 JSON 反序列化 + 步骤列表 */
    private KnowledgeDetailDTO toDetailDTO(KnowledgeBase kb, List<KnowledgeStep> steps) {
        KnowledgeDetailDTO dto = new KnowledgeDetailDTO();
        dto.setId(kb.getId());
        dto.setTitle(kb.getTitle());
        dto.setKeyword(kb.getKeyword());
        dto.setQuestion(kb.getQuestion());
        dto.setAnswer(kb.getAnswer());
        dto.setCategoryId(kb.getCategoryId());
        dto.setSource(kb.getSource());
        dto.setSourceOrderId(kb.getSourceOrderId());
        dto.setHelpful(kb.getHelpful());
        dto.setReviewStatus(kb.getReviewStatus());
        dto.setIsDeleted(kb.getIsDeleted());
        dto.setEquipmentType(kb.getEquipmentType());
        dto.setFaultType(kb.getFaultType());
        dto.setSymptom(kb.getSymptom());
        dto.setSynonyms(fromJsonList(kb.getSynonyms(), new TypeReference<List<String>>() {}));
        dto.setPossibleCauses(fromJsonList(kb.getPossibleCauses(), new TypeReference<List<String>>() {}));
        dto.setSafetyLevel(kb.getSafetyLevel());
        dto.setSelfCheckAllowed(kb.getSelfCheckAllowed());
        dto.setReportCondition(kb.getReportCondition());
        dto.setContentVersion(kb.getContentVersion());
        dto.setIndexStatus(kb.getIndexStatus());
        dto.setIndexModifiedAt(kb.getIndexModifiedAt());
        dto.setGmtCreate(kb.getGmtCreate());
        dto.setGmtModified(kb.getGmtModified());
        dto.setSteps(stepsToDTO(steps));
        return dto;
    }

/** 步骤实体列表转 DTO 列表（空列表返回空表），供详情/快照返回。 */
    private List<KnowledgeStepDTO> stepsToDTO(List<KnowledgeStep> steps) {
        if (steps == null || steps.isEmpty()) {
            return List.of();
        }
        List<KnowledgeStepDTO> dtos = new ArrayList<>();
        for (KnowledgeStep s : steps) {
            KnowledgeStepDTO dto = new KnowledgeStepDTO();
            dto.setId(s.getId());
            dto.setStepOrder(s.getStepOrder());
            dto.setInstruction(s.getInstruction());
            dto.setSuccessCriteria(s.getSuccessCriteria());
            dto.setRiskLevel(s.getRiskLevel());
            dto.setRequiresProfessional(s.getRequiresProfessional());
            dtos.add(dto);
        }
        return dtos;
    }

    /** 枚举字段归一（trim + 大写），空值返回 null；不在允许集合内抛 400 */
    private String normalizeEnum(String value, Set<String> allowed, String fieldName) {
        if (isBlank(value)) {
            return null;
        }
        String v = value.trim().toUpperCase();
        if (!allowed.contains(v)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    fieldName + "不合法：" + value + "（允许值 " + String.join("/", allowed) + "）");
        }
        return v;
    }

    /** 字符串列表去空白去重（LinkedHashSet 保序），全空返回 null 而非空数组 */
    private List<String> normalizeStringList(List<String> values) {
        if (values == null) {
            return null;
        }
        LinkedHashSet<String> cleaned = new LinkedHashSet<>();
        for (String v : values) {
            if (!isBlank(v)) {
                cleaned.add(v.trim());
            }
        }
        return cleaned.isEmpty() ? null : new ArrayList<>(cleaned);
    }

/** 结构化字段序列化为 JSON 存列；序列化失败抛 400。 */
    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "结构化字段序列化失败: " + e.getMessage());
        }
    }

/** JSON 列反序列化为 List（空值直接空表；坏数据告警后降级空表）。 */
    private <T> List<T> fromJsonList(String json, TypeReference<List<T>> type) {
        if (isBlank(json)) {
            return List.of();
        }
        try {
            List<T> list = objectMapper.readValue(json, type);
            return list == null ? List.of() : list;
        } catch (Exception e) {
            log.warn("结构化字段反序列化失败，已忽略: {}", e.getMessage());
            return List.of();
        }
    }

    /** 将检索服务实际执行的内部模式归一为前端可识别的四种模式。 */
    private String normalizeSearchMode(String mode) {
        if (mode == null) return null;
        String upper = mode.trim().toUpperCase(Locale.ROOT);
        if (upper.isEmpty()) return null;
        if ("EMPTY".equals(upper) || "NONE".equals(upper)) return "EMPTY";
        if (upper.startsWith("HYBRID")) return "HYBRID";
        if (upper.startsWith("VECTOR") || upper.startsWith("CHROMA")) return "VECTOR";
        if (upper.startsWith("LIKE") || upper.startsWith("FALLBACK_LEGACY")) return "LIKE";
        return null;
    }

    /** 相似度→置信度：无命中 NONE，≥0.80 HIGH，≥0.70 MEDIUM，其余（含无评分的 LIKE 降级）保守 LOW */
    private String confidenceLevel(Double topSimilarity, boolean noMatch) {
        if (noMatch) return "NONE";
        if (topSimilarity == null) return "LOW"; // LIKE 降级无真实相似度，保守
        if (topSimilarity >= 0.80) return "HIGH";
        if (topSimilarity >= 0.70) return "MEDIUM";
        return "LOW";
    }

    /** 组装前端"证据卡片"列表：文档分块命中附带 chunk/文档/页码定位，snippet 统一截断到 120 字 */
    private List<DiagnosisResult.Evidence> buildEvidence(List<DiagnosisResult.Match> matches) {
        if (matches == null || matches.isEmpty()) return List.of();
        List<DiagnosisResult.Evidence> list = new ArrayList<>();
        for (DiagnosisResult.Match m : matches) {
            DiagnosisResult.Evidence e = new DiagnosisResult.Evidence();
            e.setKnowledgeId(m.getId());
            e.setTitle(m.getTitle());
            e.setSourceType(m.getSourceType() == null ? "KNOWLEDGE_BASE" : m.getSourceType());
            e.setSimilarity(m.getSimilarity());
            if ("DOCUMENT_CHUNK".equals(m.getSourceType())) {
                e.setChunkId(m.getChunkId());
                e.setDocumentId(m.getDocumentId());
                e.setDocumentName(m.getDocumentName());
                e.setPageNumber(m.getPageNumber());
                e.setSectionTitle(m.getSectionTitle());
            }
            String snippet = m.getAnswer();
            if (snippet != null && snippet.length() > 120) snippet = snippet.substring(0, 120) + "…";
            e.setSnippet(snippet);
            list.add(e);
        }
        return list;
    }

/** 去首尾空白，空串转 null。 */
    private String trimToNull(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

/** null 或全空白判定。 */
    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
