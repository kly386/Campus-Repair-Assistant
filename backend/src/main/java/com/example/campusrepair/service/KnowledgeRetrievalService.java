package com.example.campusrepair.service;

import com.example.campusrepair.config.RagProperties;
import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.dto.RetrievalTestRequest;
import com.example.campusrepair.dto.RetrievalTestResponse;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.KnowledgeRetrievalLog;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.KnowledgeRetrievalLogRepository;
import com.example.campusrepair.service.rag.RetrievedDoc;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 知识检索服务（阶段2：本地向量/BM25/Chroma 混合检索）
 * - hybrid-enabled=false：保持原向量/LIKE 回退行为
 * - hybrid-enabled=true：BM25（本地）+向量+Chroma 结果做 RRF 融合
 *
 * <p>主流程（{@link #search(String, Long, String, Long)}）按“召回 → 融合 → 过滤 → 日志”四段组织：
 * 1) 召回：知识条目向量（Chroma，失败回退本地缓存）+ 知识 BM25 + 文档分块向量/BM25，
 *    文档两路都空时用 LIKE 兜底；2) 融合：五路候选按 docKey 去重后做 RRF(k=60) 加权融合，
 *    文档通道权重取 app.rag.document-channel-weight（默认 0.8，防止候选量少的文档通道被淹没或反超）；
 * 3) 过滤：先在整个融合候选集上重排序，再按 finalTopK（默认 5）截断，并做同文档分块数上限与跨设备剪枝；
 * 4) 日志：query、BM25/向量/融合/重排/最终命中、置信度与耗时写入 knowledge_retrieval_log。
 * 相似度阈值 minSimilarity 由 KnowledgeVectorCache 统一提供（Chroma 召回同样按它过滤）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeRetrievalService {

    private final KnowledgeVectorCache knowledgeVectorCache;
    private final KnowledgeIndexStatusService indexStatusService;
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KnowledgeRetrievalLogRepository retrievalLogRepository;
    private final RagProperties ragProperties;
    private final ObjectMapper objectMapper;
    private final com.example.campusrepair.service.rag.Reranker reranker;
    private final EmbeddingService embeddingService;
    private final com.example.campusrepair.service.rag.VectorStoreClient chromaVectorStoreClient;
    private final KnowledgeDocumentBuilder documentBuilder;
    private final DocumentChunkSearchService documentChunkSearchService;

    /** 记录同一线程本次 search 实际使用的检索模式，供上层结果组装读取。 */
    private static final ThreadLocal<String> LAST_SEARCH_MODE = new ThreadLocal<>();

    /** 读取并清理最近一次 search 的检索模式（调用方必须与 search 在同一线程）。 */
    public String consumeLastSearchMode() {
        String mode = LAST_SEARCH_MODE.get();
        LAST_SEARCH_MODE.remove();
        return mode;
    }

    /**
     * 检索便捷入口（不带用户/会话上下文，日志中 userId 等字段为空）。
     *
     * @param question 用户问题 / 查询句
     * @return 命中的知识条目与文档分块，按最终排序返回
     */
    public List<DiagnosisResult.Match> search(String question) {
        return search(question, null, null, null);
    }

    /**
     * 混合检索主入口：召回（向量 + BM25 + 文档分块）→ RRF 融合 → 重排序 → 过滤 → 写检索日志。
     *
     * @param question           查询句；空白时直接返回空列表（检索模式记为 EMPTY，不写日志）
     * @param userId             业务上下文，仅用于写 knowledge_retrieval_log 定位来源
     * @param conversationId     会话标识，同上，仅入日志
     * @param diagnosisSessionId 诊断会话标识，同上，仅入日志
     * @return {@link DiagnosisResult.Match} 列表（similarity 保留原始向量相似度，RRF 融合分不写入该字段）
     * 副作用：每次调用写一行 knowledge_retrieval_log（含各阶段命中与延迟），
     * 并通过 ThreadLocal 记录本次检索模式，供 {@link #consumeLastSearchMode()} 读取
     */
    public List<DiagnosisResult.Match> search(String question, Long userId, String conversationId, Long diagnosisSessionId) {
        long start = System.currentTimeMillis();
        LAST_SEARCH_MODE.remove();
        String q = question == null ? "" : question.trim();
        if (q.isEmpty()) {
            LAST_SEARCH_MODE.set("EMPTY");
            return List.of();
        }
        if (!ragProperties.isHybridEnabled()) {
            // 关闭混合检索：沿用旧链路（本地向量/LIKE），文档分块只按剩余名额追加
            List<DiagnosisResult.Match> knowledgeMatches = knowledgeVectorCache.search(q);
            List<DiagnosisResult.Match> matches = alignEquipment(
                    mergeLegacyMatches(knowledgeMatches, documentFallbackMatches(q)), q);
            String mode = detectMode(matches);
            LAST_SEARCH_MODE.set(mode);
            logSafe(buildLog(userId, conversationId, diagnosisSessionId, q, mode, 3,
                    List.of(), toHitMaps(matches, mode), toHitMaps(matches, mode), List.of(), toHitMaps(matches, "FINAL"),
                    null, elapsed(start), null));
            return matches;
        }

        try {
            // 召回阶段：查询向量化只算一次，知识/文档两条向量通道共用同一个向量
            Optional<float[]> queryEmbedding = embedQuery(q);
            VectorSearch vector = vectorSearch(q, queryEmbedding,
                    Math.max(1, ragProperties.getVectorTopK()));
            List<ScoredDoc> knowledgeVectorHits = vector.hits();
            List<ScoredDoc> knowledgeBm25Hits = ragProperties.isBm25Enabled()
                    ? bm25Search(q, ragProperties.getBm25TopK()) : List.of();
            // 文档分块两路：向量（Chroma 回查 MySQL）+ BM25；都为空时用 LIKE 兜底
            List<ScoredDoc> documentVectorHits = documentVectorSearch(
                    queryEmbedding.orElse(null), ragProperties.getVectorTopK());
            List<ScoredDoc> documentBm25Hits = ragProperties.isBm25Enabled()
                    ? documentBm25Search(q, ragProperties.getBm25TopK()) : List.of();
            List<ScoredDoc> documentLikeHits = List.of();
            if (documentChunkSearchService != null
                    && documentVectorHits.isEmpty() && documentBm25Hits.isEmpty()) {
                documentLikeHits = documentLikeSearch(q, ragProperties.getBm25TopK());
            }

            // 四路召回统一去重 + RRF(k=60)：知识向量 / 知识 BM25 / 文档向量 / 文档 BM25（+ LIKE 兜底）
            // 文档通道按可配置权重参与融合：文档候选通常远少于知识条目，不加权会系统性放大文档来源
            double docWeight = ragProperties.getDocumentChannelWeight();
            List<ScoredDoc> fused = rrfFuse(List.of(
                            new Channel(knowledgeVectorHits, 1.0),
                            new Channel(knowledgeBm25Hits, 1.0),
                            new Channel(documentVectorHits, docWeight),
                            new Channel(documentBm25Hits, docWeight),
                            new Channel(documentLikeHits, docWeight)),
                    ragProperties.getFusionTopK());

            boolean hasDocument = !documentVectorHits.isEmpty() || !documentBm25Hits.isEmpty()
                    || !documentLikeHits.isEmpty();
            if ("VECTOR_LOW".equals(vector.mode()) && knowledgeVectorHits.isEmpty()
                    && knowledgeBm25Hits.isEmpty() && documentVectorHits.isEmpty()
                    && documentBm25Hits.isEmpty() && documentLikeHits.isEmpty()) {
                // 全通道零召回兜底：回退旧的本地向量/LIKE 检索，避免混合模式下空手而归
                List<DiagnosisResult.Match> fallbackMatches = alignEquipment(knowledgeVectorCache.search(q), q);
                LAST_SEARCH_MODE.set(fallbackMatches.isEmpty() ? "EMPTY" : "LIKE");
                logSafe(buildLog(userId, conversationId, diagnosisSessionId, q, "LIKE", 3,
                        List.of(), toHitMaps(fallbackMatches, "LIKE"), toHitMaps(fallbackMatches, "LIKE"), List.of(),
                        toHitMaps(fallbackMatches, "LIKE"), null, elapsed(start), null));
                return fallbackMatches;
            }
            String mode = resolveMode(vector.mode(), knowledgeBm25Hits, hasDocument);
            // 关键顺序：先在整个融合候选集上重排序，再做 Top-K 截断。
            // 否则第 6 名这类“本该进 Top-5”的分块会被永久截掉，重排序无从补救。
            List<ScoredDoc> reranked = rerankDocs(q, fused);
            List<DiagnosisResult.Match> ordered = alignEquipment(
                    reranked.stream().map(this::toMatch).toList(), q);
            List<DiagnosisResult.Match> matches = diversify(ordered, ragProperties.getFinalTopK());
            // 过滤后仍为空时对外报告 EMPTY，避免上层把“有候选但被过滤掉”误判成有结果
            LAST_SEARCH_MODE.set(matches.isEmpty() ? "EMPTY" : mode);
            // 置信度取融合榜首的 RRF 分（不是余弦相似度），仅作日志参考
            Double topScore = fused.isEmpty() ? null : fused.get(0).score();
            logSafe(buildLog(userId, conversationId, diagnosisSessionId, q, mode, ragProperties.getFinalTopK(),
                    toDocMaps(concat(knowledgeBm25Hits, documentBm25Hits)),
                    toDocMaps(concat(knowledgeVectorHits, documentVectorHits, documentLikeHits)),
                    toDocMaps(fused),
                    toHitMaps(ordered, "RERANK"), toDocMaps(keepOrder(fused, matches)),
                    topScore, elapsed(start), null));
            return matches;
        } catch (Exception e) {
            // 降级策略：混合链路任一环节异常都回退旧的本地向量/LIKE 检索，日志模式记 FALLBACK_LEGACY
            log.warn("Hybrid retrieval failed, fallback to legacy search: {}", e.getMessage());
            List<DiagnosisResult.Match> matches = alignEquipment(knowledgeVectorCache.search(q), q);
            String mode = detectMode(matches);
            LAST_SEARCH_MODE.set(mode);
            logSafe(buildLog(userId, conversationId, diagnosisSessionId, q, "FALLBACK_LEGACY", 3,
                    List.of(), toHitMaps(matches, mode), toHitMaps(matches, mode), List.of(), toHitMaps(matches, "FINAL"),
                    null, elapsed(start), e.getMessage()));
            return matches;
        }
    }

    /**
     * 管理端检索效果测试：完整跑一遍召回/融合/重排，日志上下文（userId/会话）为空；
     * 混合模式额外写一行 searchMode=TEST_HYBRID 的检索日志。
     *
     * @param request 查询句、可选分类过滤（仅旧链路生效）、topK；topK 缺省 5，实际钳制在 1~20
     * @return 各阶段候选（vectorHits / bm25Hits / fusedHits / hits=最终结果）、
     * 检索模式、embedding 模型名与相似度阈值（来自索引状态服务，即 KnowledgeVectorCache 的 minSimilarity）
     */
    public RetrievalTestResponse test(RetrievalTestRequest request) {
        String q = request == null ? "" : request.getQuestion();
        int topK = request == null || request.getTopK() == null ? 5 : request.getTopK();
        Long categoryId = request == null ? null : request.getCategoryId();
        RetrievalTestResponse resp = new RetrievalTestResponse();
        resp.setEmbeddingModel(indexStatusService.embeddingModel());
        resp.setThreshold(indexStatusService.minSimilarity());
        int boundedTopK = Math.max(1, Math.min(topK, 20)); // topK 钳制到 [1,20]，防止管理员传入超大值拖垮测试
        resp.setTopK(boundedTopK);
        if (!ragProperties.isHybridEnabled()) {
            KnowledgeVectorCache.DetailedSearchResult result =
                    knowledgeVectorCache.searchDetailed(q, categoryId, boundedTopK);
            resp.setSearchMode(result.searchMode());
            resp.setHits(result.hits().stream()
                    .map(hit -> toResponseHit(hit, hit.selected()))
                    .toList());
            return resp;
        }

        Optional<float[]> queryEmbedding = embedQuery(q);
        VectorSearch vector = vectorSearch(q, queryEmbedding, boundedTopK);
        resp.setSearchMode(vector.mode());
        resp.setHits(toResponseHitsFromDocs(vector.hits()));

        try {
            List<ScoredDoc> bm25Hits = ragProperties.isBm25Enabled()
                    ? bm25Search(q, ragProperties.getBm25TopK()) : List.of();
            List<ScoredDoc> vectorHits = vector.hits();
            // 文档分块也纳入检索测试，便于管理员验证文档是否可召回
            List<ScoredDoc> documentVectorHits = documentVectorSearch(
                    queryEmbedding.orElse(null), boundedTopK);
            List<ScoredDoc> documentBm25Hits = ragProperties.isBm25Enabled()
                    ? documentBm25Search(q, ragProperties.getBm25TopK()) : List.of();
            List<ScoredDoc> allBm25Hits = new ArrayList<>(bm25Hits);
            allBm25Hits.addAll(documentBm25Hits);
            double docWeight = ragProperties.getDocumentChannelWeight();
            List<ScoredDoc> fused = rrfFuse(
                    List.of(new Channel(vectorHits, 1.0),
                            new Channel(bm25Hits, 1.0),
                            new Channel(documentVectorHits, docWeight),
                            new Channel(documentBm25Hits, docWeight)),
                    ragProperties.getFusionTopK());
            // 先重排序，再按管理员指定的 Top-K 截断
            List<ScoredDoc> finalHits = rerankDocs(q, fused).stream()
                    .limit(boundedTopK)
                    .toList();
            resp.setHits(toResponseHitsFromDocs(finalHits));
            resp.setBm25Hits(toResponseHitsFromDocs(allBm25Hits));
            resp.setVectorHits(toResponseHitsFromDocs(vectorHits));
            resp.setFusedHits(toResponseHitsFromDocs(fused));
            resp.setSearchMode(vector.mode() + (allBm25Hits.isEmpty() ? "+RRF" : "+BM25_RRF"));
            resp.setNote("Production vector source, BM25, and fused candidates; category filter is not used by production.");
            logSafe(buildLog(null, null, null, q, "TEST_HYBRID", boundedTopK,
                    toDocMaps(bm25Hits), toDocMaps(vectorHits), toDocMaps(fused), List.of(), toDocMaps(finalHits),
                    null, 0, null));
        } catch (Exception e) {
            log.warn("hybrid test failed: {}", e.getMessage());
            resp.setNote("hybrid test failed: " + e.getMessage());
        }
        return resp;
    }

    /* ---------- 召回：查询向量化与四路候选 ---------- */

    /**
     * 查询向量化：embedding 服务缺失或异常时返回 empty，调用方据此降级到 LIKE/旧链路，不阻断检索。
     */
    private Optional<float[]> embedQuery(String query) {
        if (embeddingService == null || query == null || query.isBlank()) {
            return Optional.empty();
        }
        try {
            return embeddingService.embed(query);
        } catch (Exception e) {
            log.warn("query embedding failed: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 知识条目向量召回：优先走 Chroma（topK 由 app.rag.vector-top-k 决定），失败/未启用则回退本地向量缓存。
     * 过滤口径：已删除、非 APPROVED、相似度低于 KnowledgeVectorCache.minSimilarity 的命中一律丢弃；
     * 本地缓存返回 VECTOR_LOW 模式时再补一次 LIKE 检索（向量分数不足时的兜底）。
     *
     * @return mode 为 CHROMA / VECTOR / LIKE / VECTOR_LOW，供后续 resolveMode 生成检索模式标签
     */
    private VectorSearch vectorSearch(String query, Optional<float[]> queryEmbedding, int topK) {
        if (chromaVectorStoreClient != null && chromaVectorStoreClient.enabled()
                && queryEmbedding != null && queryEmbedding.isPresent()) {
            try {
                List<com.example.campusrepair.service.rag.VectorStoreClient.QueryHit> chromaHits =
                        chromaVectorStoreClient.query(queryEmbedding.get(), topK);
                if (!chromaHits.isEmpty()) {
                    Map<Long, KnowledgeBase> byId = new HashMap<>();
                    for (KnowledgeBase kb : knowledgeBaseRepository.findAllById(
                            chromaHits.stream().map(
                                    com.example.campusrepair.service.rag.VectorStoreClient.QueryHit::knowledgeId
                            ).toList())) {
                        byId.put(kb.getId(), kb);
                    }
                    List<ScoredDoc> hits = new ArrayList<>();
                    for (var hit : chromaHits) {
                        KnowledgeBase kb = byId.get(hit.knowledgeId());
                        // 可见性 + 阈值双重过滤：Chroma 只存向量，状态必须回表确认；分数低于 minSimilarity 视为未命中
                        if (kb == null || Boolean.TRUE.equals(kb.getIsDeleted())
                                || !"APPROVED".equals(kb.getReviewStatus())
                                || hit.score() < knowledgeVectorCache.minSimilarity()) {
                            continue;
                        }
                        hits.add(new ScoredDoc(RetrievedDoc.fromKnowledge(kb), hit.score(), "CHROMA", hit.score()));
                    }
                    if (!hits.isEmpty()) {
                        return new VectorSearch("CHROMA", hits);
                    }
                }
            } catch (Exception e) {
                log.warn("Chroma vector path failed, fallback to local cache: {}", e.getMessage());
            }
        }

        KnowledgeVectorCache.DetailedSearchResult result =
                knowledgeVectorCache.searchDetailed(query, null, topK);
        if ("VECTOR_LOW".equals(result.searchMode())) {
            result = knowledgeVectorCache.searchLikeDetailed(query, null, topK);
        }
        List<ScoredDoc> hits = result.hits().stream()
                .filter(hit -> hit.kb() != null && hit.kb().getId() != null)
                // VECTOR 源只保留通过阈值的候选（selected=true）；LIKE 源无相似度概念，原样保留
                .filter(hit -> !"VECTOR".equals(hit.source()) || hit.selected())
                .map(hit -> new ScoredDoc(RetrievedDoc.fromKnowledge(hit.kb()),
                        hit.similarity() == null ? 0.0 : hit.similarity(),
                        hit.source(), hit.similarity()))
                .toList();
        return new VectorSearch(result.searchMode(), hits);
    }

    /** 文档分块向量通道：查询向量为空或服务未注入时直接返回空（相当于该通道缺席，不影响其余通道） */
    private List<ScoredDoc> documentVectorSearch(float[] embedding, int topK) {
        if (documentChunkSearchService == null || embedding == null) {
            return List.of();
        }
        try {
            return documentChunkSearchService.vectorSearch(embedding, Math.max(1, topK)).stream()
                    .map(this::toScoredDoc)
                    .toList();
        } catch (Exception e) {
            log.warn("document chunk vector search failed: {}", e.getMessage());
            return List.of(); // 降级：单通道异常只丢该通道，不拖垮整体检索
        }
    }

    /** 文档分块 BM25 通道：受 app.rag.bm25-enabled 开关控制，异常时返回空列表 */
    private List<ScoredDoc> documentBm25Search(String query, int topK) {
        if (documentChunkSearchService == null) {
            return List.of();
        }
        try {
            return documentChunkSearchService.bm25Search(query, Math.max(1, topK)).stream()
                    .map(this::toScoredDoc)
                    .toList();
        } catch (Exception e) {
            log.warn("document chunk bm25 search failed: {}", e.getMessage());
            return List.of();
        }
    }

    /** 文档分块 LIKE 兜底通道：仅在向量与 BM25 两路都空时启用 */
    private List<ScoredDoc> documentLikeSearch(String query, int topK) {
        if (documentChunkSearchService == null) {
            return List.of();
        }
        try {
            return documentChunkSearchService.likeSearch(query, Math.max(1, topK)).stream()
                    .map(this::toScoredDoc)
                    .toList();
        } catch (Exception e) {
            log.warn("document chunk like search failed: {}", e.getMessage());
            return List.of();
        }
    }

    /** RetrievedDoc → ScoredDoc 适配：source 缺失时按 CHROMA 处理，vectorSimilarity 可能为 null（BM25/LIKE 无相似度） */
    private ScoredDoc toScoredDoc(RetrievedDoc doc) {
        String source = doc.getSource() == null ? "CHROMA" : doc.getSource();
        return new ScoredDoc(doc, doc.getScore(), source, doc.getVectorSimilarity());
    }

    /**
     * 非混合链路的文档召回兜底：BM25 开启时先 BM25，为空再补 LIKE（BM25 关闭则直接 LIKE），
     * 结果与知识条目按剩余名额合并。
     */
    private List<DiagnosisResult.Match> documentFallbackMatches(String query) {
        if (documentChunkSearchService == null) {
            return List.of();
        }
        List<ScoredDoc> docs = ragProperties.isBm25Enabled()
                ? documentBm25Search(query, ragProperties.getBm25TopK())
                : documentLikeSearch(query, ragProperties.getBm25TopK());
        if (docs.isEmpty() && ragProperties.isBm25Enabled()) {
            docs = documentLikeSearch(query, ragProperties.getBm25TopK());
        }
        return docs.stream().map(this::toMatch).toList();
    }

    /** 旧检索链路只返回知识条目；文档分块按剩余名额追加，保证原有排序语义不变 */
    private List<DiagnosisResult.Match> mergeLegacyMatches(List<DiagnosisResult.Match> knowledge,
                                                           List<DiagnosisResult.Match> documents) {
        List<DiagnosisResult.Match> merged = new ArrayList<>();
        if (knowledge != null) {
            merged.addAll(knowledge);
        }
        // 旧链路知识条目最多 3 条，文档按 finalTopK 剩余名额追加。
        // 之前用 max(3, merged.size())，知识条目刚好 3 条时会把文档全部挡掉，非 Hybrid 模式永远召回不到文档。
        int limit = Math.max(3, ragProperties.getFinalTopK());
        for (DiagnosisResult.Match doc : documents) {
            if (merged.size() >= limit) {
                break;
            }
            merged.add(doc);
        }
        return merged;
    }

    /**
     * 生成日志/对外可见的检索模式标签：CHROMA_VECTOR（纯向量）、HYBRID_CHROMA_RRF（Chroma+融合）、
     * HYBRID_VECTOR_ONLY（仅本地向量，无 BM25/文档命中）、HYBRID_RRF（多通道融合）、LIKE（纯模糊匹配）。
     */
    private String resolveMode(String vectorMode, List<ScoredDoc> knowledgeBm25Hits, boolean hasDocument) {
        if ("CHROMA".equals(vectorMode)) {
            return (knowledgeBm25Hits.isEmpty() && !hasDocument) ? "CHROMA_VECTOR" : "HYBRID_CHROMA_RRF";
        }
        if ("LIKE".equals(vectorMode) && knowledgeBm25Hits.isEmpty() && !hasDocument) {
            return "LIKE";
        }
        return (knowledgeBm25Hits.isEmpty() && !hasDocument) ? "HYBRID_VECTOR_ONLY" : "HYBRID_RRF";
    }

    /* ---------- 重排序 ---------- */

    /**
     * 对融合后的候选整体重排序：重排器未启用/候选为空时原样返回（即按 RRF 分排序）。
     * 重排器只输出 Match，这里用 docKey 反查回 ScoredDoc，因此调用方必须保证 Match 与 ScoredDoc 的 key 一致
     * （见 {@link #matchKey(DiagnosisResult.Match)}）。
     */
    private List<ScoredDoc> rerankDocs(String query, List<ScoredDoc> docs) {
        if (reranker == null || !reranker.enabled() || docs.isEmpty()) {
            return docs;
        }
        Map<String, ScoredDoc> byKey = new HashMap<>();
        List<DiagnosisResult.Match> matches = docs.stream().map(this::toMatch).toList();
        for (ScoredDoc doc : docs) {
            if (doc.doc() != null && doc.doc().getDocKey() != null) {
                byKey.putIfAbsent(doc.doc().getDocKey(), doc);
            }
        }
        return reranker.rerank(query, matches).stream()
                .map(match -> byKey.get(matchKey(match)))
                .filter(Objects::nonNull)
                .toList();
    }

    /** 候选唯一键：文档分块用 chunk:<chunkId>，知识条目用 kb:<knowledgeId>，融合与日志都靠它对齐 */
    private String matchKey(DiagnosisResult.Match match) {
        if (match == null) {
            return null;
        }
        if ("DOCUMENT_CHUNK".equals(match.getSourceType())) {
            return "chunk:" + match.getChunkId();
        }
        return "kb:" + match.getId();
    }

    /* ---------- 召回：知识条目 BM25（本地现算） ---------- */

    /**
     * 对全部已审核知识条目做本地 BM25 打分（无倒排索引，遍历内存数据现算）。
     * 公式：score = Σ idf × tf/(tf+1.2)，idf = ln(1+(n-df+0.5)/(df+0.5))，即 BM25 常用形式中 k1=1.2、
     * 忽略字段长度归一化（文本长度差异不大时影响有限，换取实现简单）。
     * 只保留分数 &gt; 0 的条目，降序取前 topK；vectorSimilarity 置 null（词面分不能当相似度阈值用）。
     */
    private List<ScoredDoc> bm25Search(String query, int topK) {
        List<KnowledgeBase> rows = knowledgeBaseRepository.browseApproved(null);
        if (rows.isEmpty()) return List.of();
        List<String> qTokens = tokens(query);
        if (qTokens.isEmpty()) return List.of();
        // ?? BM25?idf * tf/(tf+k)
        Map<String, Integer> df = new HashMap<>();
        List<List<String>> docs = new ArrayList<>();
        for (KnowledgeBase kb : rows) {
            List<String> t = tokens(bm25DocText(kb));
            docs.add(t);
            Set<String> seen = new HashSet<>(t);
            for (String tok : qTokens) if (seen.contains(tok)) df.put(tok, df.getOrDefault(tok,0)+1);
        }
        int n = Math.max(1, rows.size());
        List<ScoredDoc> scored = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            List<String> t = docs.get(i);
            if (t.isEmpty()) continue;
            Map<String,Integer> tf = new HashMap<>();
            for (String tok : t) tf.put(tok, tf.getOrDefault(tok,0)+1);
            double score = 0.0;
            for (String tok : qTokens) {
                int f = tf.getOrDefault(tok, 0);
                if (f == 0) continue;
                int dfi = df.getOrDefault(tok, 1);
                double idf = Math.log(1.0 + (n - dfi + 0.5) / (dfi + 0.5));
                score += idf * (f / (f + 1.2));
            }
            if (score > 0) {
                scored.add(new ScoredDoc(RetrievedDoc.fromKnowledge(rows.get(i)), score, "BM25", null));
            }
        }
        scored.sort((a,b)->Double.compare(b.score,a.score));
        return scored.stream().limit(Math.max(1, topK)).toList();
    }

    /* ---------- 融合：RRF ---------- */

    /**
     * 多路召回统一融合：按 docKey 去重后累加 RRF 分（k=60），支持通道权重。
     * RRF 分 = Σ weight × 1/(k+排名+1)：只用名次不用原始分数，规避 BM25 分与余弦相似度量纲不一致的问题；
     * k=60 是 RRF 论文推荐值，让第 1 名与第 20 名的差距保持平缓，避免某一路的头部结果独占榜首。
     * 排序确定性：分数相同再比向量相似度、最后比 docKey，避免 HashMap 迭代顺序影响名次。
     *
     * @param channels 各通道候选及其权重（文档通道默认 0.8，见 app.rag.document-channel-weight）
     * @param topK     融合后截断条数（app.rag.fusion-top-k，默认 30），必须大于等于 1
     */
    private List<ScoredDoc> rrfFuse(List<Channel> channels, int topK) {
        Map<String, ScoredDoc> byKey = new HashMap<>();
        Map<String, Double> rrf = new HashMap<>();
        Map<String, Double> bestVecSim = new HashMap<>();
        int k = 60;
        for (Channel channel : channels) {
            if (channel == null) {
                continue;
            }
            applyRrf(channel.hits(), channel.weight(), byKey, rrf, bestVecSim, k);
        }
        List<ScoredDoc> out = new ArrayList<>();
        for (Map.Entry<String, Double> e : rrf.entrySet()) {
            ScoredDoc base = byKey.get(e.getKey());
            if (base == null) continue;
            out.add(new ScoredDoc(base.doc(), e.getValue(), "RRF", bestVecSim.get(e.getKey())));
        }
        // 确定性排序：同分时依次比较向量相似度、docKey，避免 HashMap 迭代顺序决定名次
        out.sort((a, b) -> {
            int cmp = Double.compare(b.score, a.score);
            if (cmp != 0) {
                return cmp;
            }
            double av = a.vectorSimilarity == null ? -1.0 : a.vectorSimilarity;
            double bv = b.vectorSimilarity == null ? -1.0 : b.vectorSimilarity;
            cmp = Double.compare(bv, av);
            if (cmp != 0) {
                return cmp;
            }
            return docKeyOf(a).compareTo(docKeyOf(b));
        });
        return out.stream().limit(Math.max(1, topK)).toList();
    }

/** 取融合结果对应的文档唯一键（文档分块/知识库通用），空对象兜底空串以便排序比较。 */
    private String docKeyOf(ScoredDoc doc) {
        if (doc == null || doc.doc() == null || doc.doc().getDocKey() == null) {
            return "";
        }
        return doc.doc().getDocKey();
    }

    /**
     * 单通道 RRF 累加：第 i 名（0 起）贡献 weight/(k+i+1)；同一 docKey 在多个通道出现则分数相加。
     * 同时记录该 docKey 的最高向量相似度，作为同分排序与日志展示用（融合分本身不可解释为相似度）。
     * weight ≤ 0 的通道直接忽略，便于配置侧关掉某一路。
     */
    private void applyRrf(List<ScoredDoc> hits, double weight, Map<String, ScoredDoc> byKey,
                          Map<String, Double> rrf, Map<String, Double> bestVecSim, int k) {
        if (hits == null || weight <= 0) return;
        for (int i = 0; i < hits.size(); i++) {
            ScoredDoc d = hits.get(i);
            if (d.doc() == null || d.doc().getDocKey() == null) continue;
            String key = d.doc().getDocKey();
            byKey.putIfAbsent(key, d);
            rrf.put(key, rrf.getOrDefault(key, 0.0) + weight * (1.0 / (k + i + 1)));
            if (d.vectorSimilarity != null) {
                Double prev = bestVecSim.get(key);
                if (prev == null || d.vectorSimilarity > prev) {
                    bestVecSim.put(key, d.vectorSimilarity);
                }
            }
        }
    }

    /* ---------- 过滤：Top-K 截断与同文档多样性 ---------- */

    /**
     * 同一文档最多保留 N 个分块，避免一篇手册占满 Top-K；知识条目不限制。
     * topK 为最终返回条数上限（app.rag.final-top-k，默认 5）；
     * 单文档分块数上限取 app.rag.max-chunks-per-document（默认 3），超出即跳过该分块继续向后取。
     */
    private List<DiagnosisResult.Match> diversify(List<DiagnosisResult.Match> matches, int topK) {
        if (matches == null || matches.isEmpty()) {
            return matches;
        }
        int limit = Math.max(1, topK);
        int cap = Math.max(1, ragProperties.getMaxChunksPerDocument());
        Map<Long, Integer> perDocument = new HashMap<>();
        List<DiagnosisResult.Match> out = new ArrayList<>();
        for (DiagnosisResult.Match match : matches) {
            if (out.size() >= limit) {
                break;
            }
            if (match != null && "DOCUMENT_CHUNK".equals(match.getSourceType())
                    && match.getDocumentId() != null) {
                int used = perDocument.getOrDefault(match.getDocumentId(), 0);
                if (used >= cap) {
                    continue;
                }
                perDocument.put(match.getDocumentId(), used + 1);
            }
            out.add(match);
        }
        return out;
    }

/** 合并多路召回结果（忽略 null/空列表），保持通道先后顺序供后续融合/日志使用。 */
    @SafeVarargs
    private final List<ScoredDoc> concat(List<ScoredDoc>... lists) {
        List<ScoredDoc> out = new ArrayList<>();
        for (List<ScoredDoc> list : lists) {
            if (list != null && !list.isEmpty()) {
                out.addAll(list);
            }
        }
        return out;
    }

    /** 按最终 matches 的顺序取回对应的融合结果（保留 RRF 分用于日志） */
    private List<ScoredDoc> keepOrder(List<ScoredDoc> candidates, List<DiagnosisResult.Match> matches) {
        Map<String, ScoredDoc> byKey = new HashMap<>();
        for (ScoredDoc doc : candidates) {
            if (doc.doc() != null && doc.doc().getDocKey() != null) {
                byKey.putIfAbsent(doc.doc().getDocKey(), doc);
            }
        }
        List<ScoredDoc> out = new ArrayList<>();
        for (DiagnosisResult.Match match : matches) {
            ScoredDoc doc = byKey.get(matchKey(match));
            if (doc != null) {
                out.add(doc);
            }
        }
        return out;
    }

    /** 一路召回候选及其融合权重；紧凑构造器把 null 归一为空列表，融合循环无需再判空 */
    private record Channel(List<ScoredDoc> hits, double weight) {
        private Channel {
            hits = hits == null ? List.of() : hits;
        }
    }

    /**
     * ScoredDoc → 对外 Match：文档分块的 id 取 chunkId、知识条目取 knowledgeId，
     * 并按 sourceType 携带文档名/页码/章节等展示字段。
     * similarity 只写原始向量相似度，融合分不写入（见方法内英文注释）。
     */
    private DiagnosisResult.Match toMatch(ScoredDoc scored) {
        RetrievedDoc d = scored.doc();
        DiagnosisResult.Match m = new DiagnosisResult.Match();
        m.setId(d.isDocument() ? d.getChunkId() : d.getKnowledgeId());
        m.setTitle(d.getTitle());
        m.setQuestion(d.getQuestion());
        m.setAnswer(d.getAnswer());
        m.setCategoryId(d.getCategoryId());
        // Preserve original vector similarity for confidence display; RRF fused score is not cosine similarity.
        m.setSimilarity(scored.vectorSimilarity());
        if (d.isDocument()) {
            m.setSourceType("DOCUMENT_CHUNK");
            m.setChunkId(d.getChunkId());
            m.setDocumentId(d.getDocumentId());
            m.setDocumentName(d.getDocumentName());
            m.setPageNumber(d.getPageNumber());
            m.setSectionTitle(d.getSectionTitle());
        } else {
            m.setSourceType("KNOWLEDGE_BASE");
        }
        return m;
    }

    /**
     * Nudge retrieval toward the equipment the user is actually talking about.
     * Without this, "门把手松动" can be dominated by "水龙头把手松动" and the
     * downstream model keeps explaining why it is not a water problem.
     * Only prunes cross-domain hits when at least one in-domain hit exists.
     *
     * <p>中文要点：从查询与候选文本中识别设备品类（见 {@link #detectEquipment(String)}），
     * 只要存在同设备候选就丢弃跨设备候选；没有任何同设备候选时保留原顺序不动。
     */
    private List<DiagnosisResult.Match> alignEquipment(List<DiagnosisResult.Match> matches, String query) {
        if (matches == null || matches.size() < 2) return matches;
        String equipment = detectEquipment(query);
        if (equipment == null) return matches;
        List<String> categories = new ArrayList<>(matches.size());
        boolean hasSameEquipment = false;
        for (DiagnosisResult.Match m : matches) {
            String category = detectEquipment(matchText(m));
            categories.add(category);
            if (equipment.equals(category)) {
                hasSameEquipment = true;
            }
        }
        // 保留 Reranker 给出的顺序，只过滤跨设备候选；不再把同设备整体挪到 neutral 前
        if (!hasSameEquipment) return matches;
        List<DiagnosisResult.Match> out = new ArrayList<>(matches.size());
        for (int i = 0; i < matches.size(); i++) {
            String category = categories.get(i);
            if (equipment.equals(category) || category == null) {
                out.add(matches.get(i));
            }
        }
        return out;
    }

/** 拼接命中的检索文本（标题/问题/文档名/章节），供设备品类识别使用。 */
    private String matchText(DiagnosisResult.Match m) {
        if (m == null) return "";
        return safe(m.getTitle()) + " " + safe(m.getQuestion()) + " "
                + safe(m.getDocumentName()) + " " + safe(m.getSectionTitle());
    }

    /**
     * 关键词命中数最多的品类即为查询/文本所属设备，命中数相同取首现位置最靠前者；
     * 一个关键词都没命中时返回 null（调用方视为“不参与剪枝”）。
     */
    private String detectEquipment(String text) {
        if (text == null || text.isBlank()) return null;
        String t = text.toLowerCase(Locale.ROOT);
        String best = null;
        int bestHits = 0;
        int bestPos = Integer.MAX_VALUE;
        for (Map.Entry<String, List<String>> entry : EQUIPMENT_KEYWORDS.entrySet()) {
            int hits = 0;
            int firstPos = Integer.MAX_VALUE;
            for (String keyword : entry.getValue()) {
                int pos = t.indexOf(keyword.toLowerCase(Locale.ROOT));
                if (pos >= 0) {
                    hits++;
                    firstPos = Math.min(firstPos, pos);
                }
            }
            if (hits == 0) {
                continue;
            }
            // 命中数相同时看谁在问句里先出现：“空调漏水”应归空调，而不是归“水暖”的漏水
            if (hits > bestHits || (hits == bestHits && firstPos < bestPos)) {
                bestHits = hits;
                bestPos = firstPos;
                best = entry.getKey();
            }
        }
        return bestHits > 0 ? best : null;
    }

    private static final Map<String, List<String>> EQUIPMENT_KEYWORDS = createEquipmentKeywords();

/** 设备关键词表（按设备品类归组）：用于从查询和候选中识别设备，做跨设备命中过滤。 */
    private static Map<String, List<String>> createEquipmentKeywords() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        // 家电放前面：像“洗衣机门打不开”同时含“门打不开”，优先归到家电而不是门锁。
        map.put("家电", List.of("洗衣机", "冰箱", "微波炉", "电风扇", "吹风机", "电视"));
        map.put("门锁", List.of("门锁", "门把手", "锁舌", "门禁", "钥匙", "门打不开", "门关不上", "锁芯", "门吸"));
        map.put("水暖", List.of("水龙头", "花洒", "淋浴", "水管", "水锤", "阀门", "马桶", "下水道", "饮水机", "排水管", "漏水"));
        map.put("供电", List.of("停电", "断电", "插座", "插排", "跳闸", "电闸", "空开", "漏电", "电表"));
        map.put("空调", List.of("空调", "外机", "制冷", "制热", "冷气"));
        map.put("热水器", List.of("热水器", "洗澡水"));
        map.put("网络", List.of("路由器", "wifi", "断网", "网络"));
        map.put("家具", List.of("衣柜", "柜门", "抽屉", "床架", "书桌"));
        map.put("灯具", List.of("台灯", "灯管", "灯具", "照明"));
        return Collections.unmodifiableMap(map);
    }

/** 知识库条目的 BM25 文档文本：结构化字段展开文本 + 答案正文。 */
    private String bm25DocText(KnowledgeBase kb) {
        return documentBuilder.build(kb) + " " + safe(kb.getAnswer());
    }
/** null 安全的空串兜底。 */
    private String safe(String text) { return text == null ? "" : text; }

    /**
     * BM25 分词兜底（无中文分词器）：转小写并剔除中英文数字以外的字符后按空白切分；
     * 含中文且长度 &gt; 2 的词块额外产出 2-gram（同时保留原词块），让短查询也能部分命中长标题。
     */
    private List<String> tokens(String text) {
        if (text == null) return List.of();
        String cleaned = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\u4e00-\\u9fa5]+", " ");
        String[] parts = cleaned.trim().split("\\s+");
        List<String> out = new ArrayList<>();
        for (String p : parts) {
            if (p.isBlank()) continue;
            if (p.length() <= 2 || p.matches(".*[\\u4e00-\\u9fa5].*")) {
                // 简单 2-gram + 词块分词（中文无分词器场景兜底）
                if (p.matches(".*[\\u4e00-\\u9fa5].*") && p.length() > 2) {
                    for (int i = 0; i < p.length() - 1; i++) out.add(p.substring(i, i + 2));
                }
                out.add(p);
            } else {
                out.add(p);
            }
        }
        return out;
    }

    /* ---------- 结果日志：模式标记与 knowledge_retrieval_log ---------- */

    /** 旧链路的模式判定：有相似度即视为向量命中（VECTOR），否则是 LIKE 模糊命中，空结果记 EMPTY */
    private String detectMode(List<DiagnosisResult.Match> matches) {
        if (matches == null || matches.isEmpty()) return "EMPTY";
        boolean hasSim = matches.stream().anyMatch(m -> m.getSimilarity() != null);
        return hasSim ? "VECTOR" : "LIKE";
    }

    /** Match 列表 → 日志 JSON 结构：{id, score=原始相似度, source=阶段标签} */
    private List<Map<String, Object>> toHitMaps(List<DiagnosisResult.Match> matches, String source) {
        if (matches == null) return List.of();
        List<Map<String, Object>> list = new ArrayList<>();
        for (DiagnosisResult.Match m : matches) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", m.getId());
            map.put("score", m.getSimilarity());
            map.put("source", source);
            list.add(map);
        }
        return list;
    }

    /** ScoredDoc 列表 → 日志 JSON 结构：{id, docKey, sourceType, score=本阶段分数, source=通道} */
    private List<Map<String, Object>> toDocMaps(List<ScoredDoc> docs) {
        if (docs == null) return List.of();
        List<Map<String, Object>> list = new ArrayList<>();
        for (ScoredDoc d : docs) {
            RetrievedDoc doc = d.doc();
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", doc == null ? null : (doc.isDocument() ? doc.getChunkId() : doc.getKnowledgeId()));
            map.put("docKey", doc == null ? null : doc.getDocKey());
            map.put("sourceType", doc == null ? null : doc.getSourceType());
            map.put("score", d.score());
            map.put("source", d.source());
            list.add(map);
        }
        return list;
    }

    /**
     * 组装 knowledge_retrieval_log 一行（真正落库由 {@link #logSafe} 完成）。
     *
     * <p>bm25/vector/fused/reranked/finalHits：五个阶段的命中快照，序列化为 JSON 存入对应字段，便于回放对比；
     * confidence 融合榜首分数（RRF 分，非余弦相似度），为空表示本次没有融合候选；
     * latencyMs 本次检索耗时（毫秒）；error 为降级/异常原因，正常链路为 null。
     * 副作用：仅返回实体，不落库；hasReliableEvidence 由 finalHits 是否非空推导
     */
    private KnowledgeRetrievalLog buildLog(Long userId, String conversationId, Long diagnosisSessionId,
                                           String query, String mode, int topK,
                                           List<Map<String, Object>> bm25, List<Map<String, Object>> vector,
                                           List<Map<String, Object>> fused, List<Map<String, Object>> reranked,
                                           List<Map<String, Object>> finalHits,
                                           Double confidence, int latencyMs, String error) {
        KnowledgeRetrievalLog logRow = new KnowledgeRetrievalLog();
        logRow.setUserId(userId);
        logRow.setConversationId(conversationId);
        logRow.setDiagnosisSessionId(diagnosisSessionId);
        logRow.setQueryText(query);
        logRow.setSearchMode(mode);
        logRow.setTopK(topK);
        logRow.setBm25Hits(toJson(bm25));
        logRow.setVectorHits(toJson(vector));
        logRow.setFusedHits(toJson(fused));
        logRow.setRerankedHits(toJson(reranked));
        logRow.setFinalHits(toJson(finalHits));
        logRow.setConfidenceScore(confidence == null ? null : BigDecimal.valueOf(confidence));
        logRow.setHasReliableEvidence(finalHits != null && !finalHits.isEmpty());
        logRow.setLatencyMs(latencyMs);
        logRow.setErrorMessage(error);
        logRow.setGmtCreate(LocalDateTime.now());
        return logRow;
    }

    /** 落库检索日志；写失败只记 debug，绝不影响检索结果返回（日志是旁路） */
    private void logSafe(KnowledgeRetrievalLog row) {
        try {
            retrievalLogRepository.save(row);
        } catch (Exception e) {
            // 向量缺失/异常时回退 LIKE
            log.debug("retrieval log save skipped: {}", e.getMessage());
        }
    }

/** 测试响应里的 JSON 序列化兜底：失败返回 null，不影响主流程。 */
    private String toJson(Object o) {
        try { return objectMapper.writeValueAsString(o); } catch (Exception e) { return null; }
    }

/** 计算耗时毫秒数（非负 int），用于检索日志 latencyMs。 */
    private int elapsed(long start) { return (int) Math.max(0, System.currentTimeMillis() - start); }

    /** 旧链路详细命中 → 测试响应 Hit（selected 表示该候选是否通过阈值被真正选用） */
    private RetrievalTestResponse.Hit toResponseHit(KnowledgeVectorCache.DetailedHit h, boolean selected) {
        RetrievalTestResponse.Hit hit = new RetrievalTestResponse.Hit();
        hit.setKnowledgeId(h.kb() == null ? null : h.kb().getId());
        hit.setTitle(h.kb() == null ? null : h.kb().getTitle());
        hit.setQuestion(h.kb() == null ? null : h.kb().getQuestion());
        hit.setCategoryId(h.kb() == null ? null : h.kb().getCategoryId());
        hit.setSimilarity(h.similarity());
        hit.setPassedThreshold(h.passedThreshold());
        hit.setSelected(selected);
        hit.setSource(h.source());
        return hit;
    }

    /**
     * ScoredDoc 列表 → 测试响应 Hit：similarity 存原始向量相似度，rankScore 存本阶段分数
     * （BM25/RRF/重排名次分，量纲不同仅作展示）。
     */
    private List<RetrievalTestResponse.Hit> toResponseHitsFromDocs(List<ScoredDoc> docs) {
        if (docs == null) return List.of();
        List<RetrievalTestResponse.Hit> list = new ArrayList<>();
        for (ScoredDoc d : docs) {
            RetrievedDoc doc = d.doc();
            RetrievalTestResponse.Hit hit = new RetrievalTestResponse.Hit();
            hit.setKnowledgeId(doc == null ? null : doc.getKnowledgeId());
            hit.setTitle(doc == null ? null : doc.getTitle());
            hit.setQuestion(doc == null ? null : doc.getQuestion());
            hit.setCategoryId(doc == null ? null : doc.getCategoryId());
            hit.setSimilarity(d.vectorSimilarity());
            hit.setRankScore(d.score());
            // 只有向量源才有“过阈值”概念；BM25/RRF/LIKE 分数不参与相似度阈值，置 null
            hit.setPassedThreshold("VECTOR".equals(d.source()) ? Boolean.TRUE : null);
            hit.setSelected(true);
            hit.setSource(d.source());
            list.add(hit);
        }
        return list;
    }

    /* ---------- 索引同步：Chroma 向量库 ---------- */

    /**
     * 将全部已审核知识批量向量化并 upsert 到 Chroma，同时清理 Chroma 中已不存在于审核列表的残影。
     *
     * @return 结果 Map：enabled/totalApproved/synced/failed/staleRemoved/success/message，
     * message 为中文可读结论；Chroma 未启用、collection 不可用、upsert 失败都返回 success=false 并说明原因
     * 副作用：调用 embeddingService.embedBatch、写 Chroma、回写每条知识的 indexStatus（READY/FAILED）
     */
    public java.util.Map<String, Object> syncChromaIndex() {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        if (!chromaVectorStoreClient.enabled()) {
            result.put("enabled", false);
            result.put("synced", 0);
            result.put("message", "Chroma 未启用");
            return result;
        }
        List<KnowledgeBase> rows = knowledgeBaseRepository.browseApproved(null);
        if (!chromaVectorStoreClient.ensureCollection()) {
            markIndexStatus(rows, java.util.Set.of());
            result.put("enabled", true);
            result.put("totalApproved", rows.size());
            result.put("synced", 0);
            result.put("failed", rows.size());
            result.put("success", false);
            result.put("message", "Chroma collection 不可用，索引未同步");
            return result;
        }

        List<Long> ids = new ArrayList<>();
        List<float[]> embeddings = new ArrayList<>();
        List<java.util.Map<String, Object>> metas = new ArrayList<>();
        List<String> docs = new ArrayList<>();
        int failed = 0;
        if (!rows.isEmpty()) {
            List<String> texts = new ArrayList<>(rows.size());
            for (KnowledgeBase kb : rows) {
                texts.add(documentBuilder.build(kb));
            }
            List<java.util.Optional<float[]>> vectors;
            try {
                vectors = embeddingService.embedBatch(texts);
            } catch (Exception e) {
                log.warn("Chroma 批量向量化失败: {}", e.getMessage());
                vectors = List.of();
            }
            for (int i = 0; i < rows.size(); i++) {
                KnowledgeBase kb = rows.get(i);
                java.util.Optional<float[]> vector =
                        i < vectors.size() ? vectors.get(i) : java.util.Optional.empty();
                if (vector.isEmpty()) {
                    failed++;
                    continue;
                }
                ids.add(kb.getId());
                embeddings.add(vector.get());
                java.util.Map<String, Object> md = new java.util.LinkedHashMap<>();
                md.put("knowledgeId", kb.getId());
                md.put("categoryId", kb.getCategoryId());
                md.put("reviewStatus", kb.getReviewStatus());
                md.put("isCurrent", true);
                metas.add(md);
                docs.add(texts.get(i));
            }
        }

        boolean upserted = chromaVectorStoreClient.upsert(ids, embeddings, metas, docs);
        if (!upserted) {
            markIndexStatus(rows, java.util.Set.of());
            result.put("enabled", true);
            result.put("totalApproved", rows.size());
            result.put("synced", 0);
            result.put("failed", rows.size());
            result.put("success", false);
            result.put("message", "Chroma upsert 失败，保留现有索引以便回退");
            return result;
        }

        java.util.Set<String> approvedIds = rows.stream()
                .map(KnowledgeBase::getId)
                .filter(java.util.Objects::nonNull)
                .map(id -> "kb:" + id)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Optional<java.util.Set<String>> existingIds = chromaVectorStoreClient.existingIds();
        boolean cleanupOk = false;
        int staleCount = 0;
        if (existingIds.isPresent()) {
            List<String> staleIds = existingIds.get().stream()
                    .filter(id -> !approvedIds.contains(id))
                    .toList();
            staleCount = staleIds.size();
            cleanupOk = chromaVectorStoreClient.deleteIds(staleIds);
        }

        // 与知识库管理页保持一致：READY/FAILED（不再写 INDEXED）
        markIndexStatus(rows, new java.util.HashSet<>(ids));
        result.put("enabled", true);
        result.put("totalApproved", rows.size());
        result.put("synced", ids.size());
        result.put("failed", failed);
        result.put("staleRemoved", staleCount);
        result.put("success", failed == 0 && cleanupOk);
        if (existingIds.isEmpty()) {
            result.put("message", "向量已写入，但无法核对并清理旧索引");
        } else if (!cleanupOk) {
            result.put("message", "向量已写入，但旧索引清理失败");
        } else if (failed > 0) {
            result.put("message", "部分知识向量化失败；保留对应已存在向量，需重试同步");
        } else {
            result.put("message", "Chroma 索引同步完成");
        }
        return result;
    }

    /**
     * 回写每条知识的索引状态：本次同步成功=READY，否则=FAILED，并更新 indexModifiedAt。
     * 写库失败只告警，不阻断同步结果返回。
     */
    private void markIndexStatus(List<KnowledgeBase> rows, java.util.Set<Long> syncedIds) {
        if (rows == null || rows.isEmpty()) return;
        try {
            java.time.LocalDateTime now = java.time.LocalDateTime.now();
            for (KnowledgeBase kb : rows) {
                boolean synced = kb.getId() != null && syncedIds.contains(kb.getId());
                kb.setIndexStatus(synced ? "READY" : "FAILED");
                kb.setIndexModifiedAt(now);
            }
            knowledgeBaseRepository.saveAll(rows);
        } catch (Exception e) {
            log.warn("回写知识库索引状态失败: {}", e.getMessage());
        }
    }

    /**
     * 单条候选：doc 为统一文档模型；score 为本阶段分数（BM25 原始分 / 向量相似度 / RRF 融合分）；
     * source 标记产出通道（CHROMA / VECTOR / LIKE / BM25 / RRF）；
     * vectorSimilarity 为原始余弦相似度，BM25、RRF 阶段可能为 null。
     */
    private record ScoredDoc(RetrievedDoc doc, double score, String source, Double vectorSimilarity) {}

    /** 向量召回结果：mode 为 CHROMA 或本地缓存模式（VECTOR / LIKE / VECTOR_LOW） */
    private record VectorSearch(String mode, List<ScoredDoc> hits) {}
}
