package com.example.campusrepair.controller;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.dto.KnowledgeDetailDTO;
import com.example.campusrepair.dto.KnowledgeSaveRequest;
import com.example.campusrepair.dto.RetrievalTestRequest;
import com.example.campusrepair.dto.RetrievalTestResponse;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.KnowledgeHistory;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.KnowledgeRetrievalService;
import com.example.campusrepair.service.KnowledgeService;
import com.example.campusrepair.service.KnowledgeStreamService;
import com.example.campusrepair.service.KnowledgeVectorCache;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库接口
 *
 * @Description 学生口（浏览/检索/有帮助计数，权限 menu:diagnosis）与
 *              管理员口（增删改/审核/回滚/版本历史，权限 knowledge:manage，
 *              权限码见 docs/sql/knowledge-patch.sql）。
 * @Author 闵娟
 * @Date 2026-11-17
 * @Version 1.0
 */
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeController {

    private final KnowledgeService knowledgeService;
    private final KnowledgeStreamService knowledgeStreamService;
    private final KnowledgeVectorCache knowledgeVectorCache;
    private final KnowledgeRetrievalService knowledgeRetrievalService;
    private final com.example.campusrepair.repository.KnowledgeRetrievalLogRepository retrievalLogRepository;
    private final com.example.campusrepair.config.RagProperties ragProperties;
    private final com.example.campusrepair.config.ChromaProperties chromaProperties;
    private final com.example.campusrepair.service.rag.ChromaVectorStoreClient chromaVectorStoreClient;
    private final com.example.campusrepair.repository.AiUsageLogRepository aiUsageLogRepository;
    private final com.example.campusrepair.repository.AiConversationFeedbackRepository aiConversationFeedbackRepository;
    private final com.example.campusrepair.repository.DiagnosisSessionRepository diagnosisSessionRepository;

    /* ---------- 学生口 ---------- */

    /**
     * 全部已上架知识（有帮助数排序）
     *
     * <p>GET /api/knowledge —— 无入参，返回已上架知识列表（元素为 KnowledgeBase）；
     * 权限 menu:diagnosis；只读接口，无副作用。
     */
    @GetMapping
    @RequirePermission("menu:diagnosis")
    public ApiResponse<List<KnowledgeBase>> browseAll() {
        return ApiResponse.success(knowledgeService.browse(null));
    }

    /**
     * 按故障类别浏览已上架知识
     *
     * <p>GET /api/knowledge/category/{categoryId} —— 入参为路径变量 categoryId（故障类别 ID）；
     * 返回该类别已上架知识列表；权限 menu:diagnosis；只读接口，无副作用。
     */
    @GetMapping("/category/{categoryId}")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<List<KnowledgeBase>> browseByCategory(@PathVariable Long categoryId) {
        return ApiResponse.success(knowledgeService.browse(categoryId));
    }

    /**
     * 关键词检索（阶段一 LIKE 保底；阶段二升级为向量检索，路径不变）
     *
     * <p>GET /api/knowledge/search?q=关键词 —— 入参为查询串 q（必填，空串返回空列表）；
     * 返回匹配的知识列表；权限 menu:diagnosis；只读接口（走从库查询），无副作用。
     */
    @GetMapping("/search")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<List<KnowledgeBase>> search(@RequestParam String q) {
        return ApiResponse.success(knowledgeService.search(q));
    }

    /**
     * "有帮助"计数 +1，返回最新计数
     *
     * <p>POST /api/knowledge/helpful/{id} —— 入参为路径变量 id（知识条目 ID），无请求体；
     * 返回 Map {"helpful": 最新计数}；权限 menu:diagnosis；副作用：该条目 helpful 计数 +1。
     */
    @PostMapping("/helpful/{id}")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Map<String, Long>> helpful(@PathVariable Long id) {
        long count = knowledgeService.helpful(id);
        return ApiResponse.success("感谢反馈", Map.of("helpful", count));
    }

    /**
     * 自助诊断提问：RAG 检索 Top-K + 问答记录落库
     *
     * <p>POST /api/knowledge/session —— 入参 JSON {question, conversationId}；
     * 返回 DiagnosisResult（命中知识、回答等）；权限 menu:diagnosis；
     * 副作用：诊断会话与检索日志落库；同步版本，前端可降级用它兜底 SSE 流式。
     */
    @PostMapping("/session")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<DiagnosisResult> ask(@RequestBody Map<String, String> body) {
        String question = body == null ? null : body.get("question");
        String conversationId = body == null ? null : body.get("conversationId");
        return ApiResponse.success(knowledgeService.ask(AuthContext.userId(), question, conversationId));
    }

    /**
     * 实时流式自助诊断：RAG 检索 + grounded LLM 逐字输出（SSE）。
     * 事件顺序：meta（命中/状态）→ delta（逐字）→ done（反馈/追问），失败发 error。
     * 原同步 /session 保留，前端可随时降级。
     *
     * <p>POST /api/knowledge/session/stream —— 入参 JSON {question, conversationId, attachmentIds}；
     * 权限 menu:diagnosis；返回 SseEmitter（Content-Type: text/event-stream）；
     * 副作用与 /session 相同（诊断会话、检索日志落库），另把增量文本实时推给前端，
     * 客户端断开或超时会通过 AbortRegistry 中止上游 LLM 请求。
     */
    @PostMapping(value = "/session/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RequirePermission("menu:diagnosis")
    public SseEmitter askStream(@RequestBody Map<String, Object> body) {
        String question = body == null ? null : str(body.get("question"));
        String conversationId = body == null ? null : str(body.get("conversationId"));
        java.util.List<Long> attachmentIds = longList(body == null ? null : body.get("attachmentIds"));
        return knowledgeStreamService.streamAsk(AuthContext.userId(), question, conversationId, attachmentIds);
    }

    /**
     * 自助诊断热门问题（按历史提问文本分组计数降序取 Top5；无数据时返回内置兜底问题）。
     *
     * <p>GET /api/knowledge/hot-questions —— 无入参，返回 [{question, count}] 列表；
     * 权限 menu:diagnosis；只读接口，无副作用。
     */
    @GetMapping("/hot-questions")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<List<Map<String, Object>>> hotQuestions() {
        return ApiResponse.success(knowledgeStreamService.hotQuestions());
    }

    /**
     * 自助诊断统计：总提问 / 已解决 / 解决率 / 未命中
     *
     * <p>GET /api/knowledge/diagnosis/stats —— 无入参，返回统计 Map（服务层 stats()）；
     * 权限 menu:diagnosis；只读接口，无副作用。
     */
    @GetMapping("/diagnosis/stats")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Map<String, Object>> diagnosisStats() {
        return ApiResponse.success(knowledgeStreamService.stats());
    }

    /**
     * 问答反馈：?solved=true|false（解决时命中条目 helpful +1）
     *
     * <p>PUT /api/knowledge/session/{sessionId}/solved —— 入参路径变量 sessionId 与查询串 solved（默认 true）；
     * 返回成功提示；权限 menu:diagnosis；副作用：更新诊断会话 is_solved（仅本人会话，否则 403），
     * 状态翻转时命中知识条目 helpful 计数 +1/-1，重复提交同一状态幂等不重复计数。
     */
    @PutMapping("/session/{sessionId}/solved")
    @RequirePermission("menu:diagnosis")
    public ApiResponse<Void> markSolved(@PathVariable Long sessionId,
                                        @RequestParam(defaultValue = "true") boolean solved) {
        knowledgeService.markSolved(sessionId, AuthContext.userId(), solved);
        return ApiResponse.success("感谢反馈", null);
    }

    /**
     * 手动刷新知识库内存向量缓存：不用重启 SpringBoot 即可让新增/审核条目生效。
     * P0 后常规变更已由 KnowledgeChangedEvent 自动重建，此接口保留为兜底手段，
     * 返回实际索引数量与状态（READY/PARTIAL/EMPTY/FAILED + 失败原因）。
     *
     * <p>POST /api/knowledge/cache/refresh —— 无入参，返回刷新后的索引状态 Map；
     * 权限 knowledge:manage；副作用：同步重建内存向量索引（请求线程阻塞至重建完成）。
     */
    @PostMapping("/cache/refresh")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Map<String, Object>> refreshCache() {
        knowledgeVectorCache.refresh();
        return ApiResponse.success("知识库缓存已刷新", cacheStatusMap());
    }

    /**
     * 当前向量索引状态：条目数 / 向量化情况 / 最近刷新时间 / 失败原因
     *
     * <p>GET /api/knowledge/cache/status —— 无入参，返回状态 Map（见 cacheStatusMap 组装）；
     * 权限 knowledge:manage；只读接口，无副作用。
     */
    @GetMapping("/cache/status")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Map<String, Object>> cacheStatus() {
        return ApiResponse.success(cacheStatusMap());
    }

    private String str(Object v) { return v == null ? null : String.valueOf(v); }

    @SuppressWarnings("unchecked")
    private java.util.List<Long> longList(Object v) {
        if (!(v instanceof java.util.List<?> list)) return null;
        java.util.List<Long> out = new java.util.ArrayList<>();
        for (Object o : list) {
            if (o instanceof Number n) out.add(n.longValue());
            else if (o != null) {
                try { out.add(Long.parseLong(String.valueOf(o).trim())); } catch (Exception ignored) {}
            }
        }
        return out.isEmpty() ? null : out;
    }

    private Map<String, Object> cacheStatusMap() {
        KnowledgeVectorCache.IndexStatus s = knowledgeVectorCache.status();
        Map<String, Object> result = new LinkedHashMap<>();
        // 兼容旧回显字段：已向量化条目数
        result.put("cachedEntries", knowledgeVectorCache.cachedSize());
        result.put("state", s.state());
        result.put("totalRows", s.totalRows());
        result.put("vectorized", s.vectorized());
        result.put("failedRows", s.failedRows());
        result.put("refreshedAt", s.refreshedAt() == null ? null : s.refreshedAt().toString());
        result.put("lastError", s.lastError());
        return result;
    }

    /* ---------- 管理员口 ---------- */

    /**
     * 新增（初始 PENDING 待审核）
     *
     * <p>POST /api/knowledge —— 入参 KnowledgeSaveRequest（@Valid，keyword/question/answer 必填）；
     * 返回新建的 KnowledgeBase；权限 knowledge:manage；
     * 副作用：新增 PENDING 待审核条目（content_version=1，不进学生检索），
     * 全量替换 knowledge_step 并发布 KnowledgeChangedEvent(CREATE) 兜底刷缓存。
     */
    @PostMapping
    @RequirePermission("knowledge:manage")
    public ApiResponse<KnowledgeBase> create(@Valid @RequestBody KnowledgeSaveRequest request) {
        return ApiResponse.success(knowledgeService.create(request));
    }

    /**
     * 编辑（旧内容自动进历史快照）
     *
     * <p>PUT /api/knowledge/{id} —— 入参路径变量 id 与 KnowledgeSaveRequest（@Valid）；
     * 返回更新后的 KnowledgeBase；权限 knowledge:manage；
     * 副作用：旧内容写入 knowledge_history 快照供回滚，内容变更触发向量索引重建。
     */
    @PutMapping("/{id}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KnowledgeBase> update(@PathVariable Long id,
                                             @Valid @RequestBody KnowledgeSaveRequest request) {
        return ApiResponse.success(knowledgeService.update(id, request));
    }

    /**
     * 审核状态流转：?status=PENDING|APPROVED|REJECTED|OFFLINE
     *
     * <p>PUT /api/knowledge/review/{id}?status=xxx —— 入参路径变量 id 与查询串 status
     * （仅允许 PENDING/APPROVED/REJECTED/OFFLINE，非法值抛 400）；
     * 返回流转后的 KnowledgeBase；权限 knowledge:manage；
     * 副作用：更新审核状态并联动 index_status，发布 KnowledgeChangedEvent，
     * 由监听器重建内存向量索引（APPROVED 进检索，其余剔除），APPROVED 前还有高风险校验。
     */
    @PutMapping("/review/{id}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KnowledgeBase> review(@PathVariable Long id, @RequestParam String status) {
        return ApiResponse.success(knowledgeService.review(id, status));
    }

    /**
     * 回滚到指定历史快照（回滚前现状先再次快照）
     *
     * <p>POST /api/knowledge/rollback/{historyId} —— 入参为历史快照 ID（非知识条目 ID）；
     * 返回回滚后的 KnowledgeBase；权限 knowledge:manage；
     * 副作用：回滚会覆盖当前内容，覆盖前把现状再存一份快照，保证回滚可再回滚。
     */
    @PostMapping("/rollback/{historyId}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KnowledgeBase> rollback(@PathVariable Long historyId) {
        return ApiResponse.success(knowledgeService.rollback(historyId));
    }

    /**
     * 软删除（is_deleted=1，历史保留）
     *
     * <p>DELETE /api/knowledge/{id} —— 入参为路径变量 id，无响应体内容；
     * 权限 knowledge:manage；副作用：置 is_deleted=1 并发布 KnowledgeChangedEvent，
     * 监听器重建后该条目从内存索引剔除；不物理删除数据，历史快照保留。
     */
    @DeleteMapping("/{id}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        knowledgeService.delete(id);
        return ApiResponse.success("已删除", null);
    }

    /**
     * 管理员列表：?status=&categoryId= 全部可选
     *
     * <p>GET /api/knowledge/admin/list?status=&categoryId= —— 两个查询串均可省略（空表示不过滤）；
     * 返回管理端视角的知识条目列表（含未上架条目）；权限 knowledge:manage；
     * 只读接口（@Slave 走从库），无副作用。
     */
    @GetMapping("/admin/list")
    @RequirePermission("knowledge:manage")
    public ApiResponse<List<KnowledgeBase>> adminList(@RequestParam(required = false) String status,
                                                      @RequestParam(required = false) Long categoryId) {
        return ApiResponse.success(knowledgeService.adminList(status, categoryId));
    }

    /**
     * 管理端知识详情（含结构化字段与步骤）
     *
     * <p>GET /api/knowledge/admin/{id} —— 入参为路径变量 id；
     * 返回 KnowledgeDetailDTO（结构化字段 + steps 列表，不直接暴露 Entity）；权限 knowledge:manage；
     * 只读接口，无副作用。
     */
    @GetMapping("/admin/{id}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<KnowledgeDetailDTO> adminDetail(@PathVariable Long id) {
        return ApiResponse.success(knowledgeService.adminDetail(id));
    }

    /**
     * 管理端检索测试：真实 TopK/相似度/阈值/模式，LIKE 降级 similarity 为 null
     *
     * <p>POST /api/knowledge/admin/retrieval/test —— 入参 RetrievalTestRequest（可空，缺省用默认查询）；
     * 返回 RetrievalTestResponse（命中列表、检索模式、耗时等）；权限 knowledge:manage；
     * 副作用：会写入一条检索日志（KnowledgeRetrievalLog），便于检索效果统计。
     */
    @PostMapping("/admin/retrieval/test")
    @RequirePermission("knowledge:manage")
    public ApiResponse<RetrievalTestResponse> retrievalTest(@RequestBody(required = false) RetrievalTestRequest request) {
        return ApiResponse.success(knowledgeRetrievalService.test(request));
    }



    /**
     * 手动把已上架知识条目全量同步到 Chroma 向量集合（兜底/巡检用）。
     *
     * <p>POST /api/knowledge/admin/rag/sync-chroma —— 无入参，返回同步结果 Map
     * （enabled/totalApproved/synced/failed/message 等）；权限 knowledge:manage；
     * 副作用：批量 upsert 向量并回写条目索引状态；Chroma 未启用或集合不可用时只返回失败信息、不报错。
     */
    @PostMapping("/admin/rag/sync-chroma")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Map<String, Object>> syncChroma() {
        return ApiResponse.success(knowledgeRetrievalService.syncChromaIndex());
    }
    /**
     * RAG 运行状态总览：混合检索开关与各阶段 TopK、Chroma 健康度、内存索引状态。
     *
     * <p>GET /api/knowledge/admin/rag/status —— 无入参，返回配置 + chroma.describe()/healthy() +
     * 索引状态 Map；权限 knowledge:manage；只读接口（healthy 会向 Chroma 发一次探测请求），无副作用。
     */
    @GetMapping("/admin/rag/status")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Map<String, Object>> ragStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("hybridEnabled", ragProperties.isHybridEnabled());
        result.put("bm25Enabled", ragProperties.isBm25Enabled());
        result.put("rerankerEnabled", ragProperties.isRerankerEnabled());
        result.put("vectorTopK", ragProperties.getVectorTopK());
        result.put("bm25TopK", ragProperties.getBm25TopK());
        result.put("fusionTopK", ragProperties.getFusionTopK());
        result.put("finalTopK", ragProperties.getFinalTopK());
        result.put("chroma", chromaVectorStoreClient.describe());
        result.put("chromaHealthy", chromaVectorStoreClient.healthy());
        result.put("index", cacheStatusMap());
        return ApiResponse.success(result);
    }
    /**
     * 检索日志列表（按创建时间倒序），用于排查"没搜到/搜得慢"的问题。
     *
     * <p>GET /api/knowledge/admin/retrieval/logs?limit= —— 入参 limit（默认 50，越界收敛到 1~200）；
     * 返回 KnowledgeRetrievalLog 列表；权限 knowledge:manage；只读接口，无副作用。
     */
    @GetMapping("/admin/retrieval/logs")
    @RequirePermission("knowledge:manage")
    public ApiResponse<List<com.example.campusrepair.entity.KnowledgeRetrievalLog>> retrievalLogs(
            @RequestParam(defaultValue = "50") int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        return ApiResponse.success(retrievalLogRepository.findAllByOrderByGmtCreateDesc(org.springframework.data.domain.PageRequest.of(0, n)));
    }

    /**
     * 版本历史（最早快照在前）
     *
     * <p>GET /api/knowledge/{id}/history —— 入参为路径变量 id（知识条目 ID）；
     * 返回 KnowledgeHistory 列表；权限 knowledge:manage；只读接口，无副作用。
     */
    @GetMapping("/{id}/history")
    @RequirePermission("knowledge:manage")
    public ApiResponse<List<KnowledgeHistory>> history(@PathVariable Long id) {
        return ApiResponse.success(knowledgeService.history(id));
    }

    /* ---------- 别名路由（对接 KnowledgeReview.vue 前端契约，伍梦瑶） ---------- */

    /** GET /knowledge/list —— 管理员列表别名（同 admin/list）
     *  <p>完整路径 GET /api/knowledge/list，参数与返回同 adminList；权限 knowledge:manage；只读。
     */
    @GetMapping("/list")
    @RequirePermission("knowledge:manage")
    public ApiResponse<List<KnowledgeBase>> listAlias(@RequestParam(required = false) String status,
                                                      @RequestParam(required = false) Long categoryId) {
        return adminList(status, categoryId);
    }

    /** GET /knowledge/history/{knowledgeId} —— 版本历史别名（同 /{id}/history）
     *  <p>完整路径 GET /api/knowledge/history/{knowledgeId}；权限 knowledge:manage；只读。
     */
    @GetMapping("/history/{knowledgeId}")
    @RequirePermission("knowledge:manage")
    public ApiResponse<List<KnowledgeHistory>> historyAlias(@PathVariable Long knowledgeId) {
        return history(knowledgeId);
    }
    /** Stage 5: AI 概览/用量/反馈/检索效果（管理端） */
    /** Stage 5: AI usage/feedback/diagnosis/retrieval overview (admin).
     *  <p>GET /api/knowledge/admin/ai/overview —— 无入参，返回 usage / feedback / diagnosis /
     *  retrieval / ragStatus 五块概览 Map；权限 knowledge:manage；只读接口，
     *  各块统计基于最近 500/200/100 条采样，避免全表加载。
     */
    @GetMapping("/admin/ai/overview")
    @RequirePermission("knowledge:manage")
    public ApiResponse<Map<String, Object>> aiOverview() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();

        // usage (bounded): use counts + recent window for avg cost, avoid full-table load
        long usageTotal = aiUsageLogRepository.count();
        java.util.List<com.example.campusrepair.entity.AiUsageLog> recentUsage = aiUsageLogRepository
                .findAll(org.springframework.data.domain.PageRequest.of(0, 500,
                        org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "gmtCreate")))
                .getContent();
        long usageSuccess = recentUsage.stream().filter(x -> Boolean.TRUE.equals(x.getSuccess())).count();
        long usageMock = recentUsage.stream().filter(x -> Boolean.TRUE.equals(x.getIsMock())).count();
        double avgCost = recentUsage.stream().map(com.example.campusrepair.entity.AiUsageLog::getCostMs)
                .filter(java.util.Objects::nonNull).mapToLong(Integer::longValue).average().orElse(0);
        result.put("usage", Map.of(
                "total", usageTotal,
                "success", usageSuccess,
                "failed", Math.max(0, recentUsage.size() - usageSuccess),
                "mock", usageMock,
                "avgCostMs", Math.round(avgCost),
                "sampleSize", recentUsage.size()
        ));

        // feedback (bounded)
        long feedbackTotal = aiConversationFeedbackRepository.count();
        java.util.List<com.example.campusrepair.entity.AiConversationFeedback> recentFeedbacks = aiConversationFeedbackRepository
                .findAll(org.springframework.data.domain.PageRequest.of(0, 500,
                        org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "gmtCreate")))
                .getContent();
        long up = recentFeedbacks.stream().filter(x -> "UP".equalsIgnoreCase(String.valueOf(x.getRating()))).count();
        long down = recentFeedbacks.stream().filter(x -> "DOWN".equalsIgnoreCase(String.valueOf(x.getRating()))).count();
        result.put("feedback", Map.of("total", feedbackTotal, "up", up, "down", down, "sampleSize", recentFeedbacks.size()));

        // diagnosis quality (reuse stats + recent no-match, bounded)
        result.put("diagnosis", knowledgeStreamService.stats());
        java.util.List<com.example.campusrepair.entity.DiagnosisSession> recent = diagnosisSessionRepository
                .findAll(org.springframework.data.domain.PageRequest.of(0, 200,
                        org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "gmtCreate")))
                .getContent();
        java.util.List<Map<String, Object>> noMatch = new java.util.ArrayList<>();
        for (com.example.campusrepair.entity.DiagnosisSession d : recent) {
            if (d == null) continue;
            boolean bad = d.getMatchedKbId() == null || Boolean.TRUE.equals(d.getAborted()) || Boolean.FALSE.equals(d.getIsSolved());
            if (!bad) continue;
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", d.getId());
            m.put("question", d.getQuestion());
            m.put("matchedKbId", d.getMatchedKbId());
            m.put("isSolved", d.getIsSolved());
            m.put("aborted", d.getAborted());
            m.put("gmtCreate", d.getGmtCreate());
            noMatch.add(m);
            if (noMatch.size() >= 20) break;
        }
        result.put("recentProblemCases", noMatch);

        // retrieval quality (already bounded)
        java.util.List<com.example.campusrepair.entity.KnowledgeRetrievalLog> logs = retrievalLogRepository.findAllByOrderByGmtCreateDesc(org.springframework.data.domain.PageRequest.of(0, 100));
        long retrievalTotal = logs.size();
        long noResult = logs.stream().filter(x -> {
            String fh = x.getFinalHits();
            return fh == null || fh.isBlank() || "[]".equals(fh.trim()) || "0".equals(fh.trim());
        }).count();
        double avgLatency = logs.stream().map(com.example.campusrepair.entity.KnowledgeRetrievalLog::getLatencyMs).filter(java.util.Objects::nonNull).mapToInt(Integer::intValue).average().orElse(0);
        result.put("retrieval", Map.of(
                "recentTotal", retrievalTotal,
                "noResultCount", noResult,
                "avgLatencyMs", Math.round(avgLatency)
        ));
        java.util.List<Map<String, Object>> recentNoResult = new java.util.ArrayList<>();
        for (com.example.campusrepair.entity.KnowledgeRetrievalLog l : logs) {
            if (l == null) continue;
            String fh = l.getFinalHits();
            boolean empty = fh == null || fh.isBlank() || "[]".equals(fh.trim()) || "0".equals(fh.trim());
            if (!empty) continue;
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", l.getId());
            m.put("query", l.getQueryText());
            m.put("retrievalMode", l.getSearchMode());
            m.put("gmtCreate", l.getGmtCreate());
            recentNoResult.add(m);
            if (recentNoResult.size() >= 20) break;
        }
        result.put("recentNoResultQueries", recentNoResult);

        result.put("ragStatus", Map.of(
                "hybridEnabled", ragProperties.isHybridEnabled(),
                "chroma", chromaVectorStoreClient.describe(),
                "chromaHealthy", chromaVectorStoreClient.healthy()
        ));
        return ApiResponse.success(result);
    }
}
