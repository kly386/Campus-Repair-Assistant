package com.example.campusrepair.service;

import com.example.campusrepair.config.RagProperties;
import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.dto.RetrievalTestRequest;
import com.example.campusrepair.dto.RetrievalTestResponse;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.KnowledgeRetrievalLog;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.KnowledgeRetrievalLogRepository;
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

    public List<DiagnosisResult.Match> search(String question) {
        return search(question, null, null, null);
    }

    public List<DiagnosisResult.Match> search(String question, Long userId, String conversationId, Long diagnosisSessionId) {
        long start = System.currentTimeMillis();
        String q = question == null ? "" : question.trim();
        if (q.isEmpty()) return List.of();
        if (!ragProperties.isHybridEnabled()) {
            List<DiagnosisResult.Match> matches = alignEquipment(knowledgeVectorCache.search(q), q);
            String mode = detectMode(matches);
            logSafe(buildLog(userId, conversationId, diagnosisSessionId, q, mode, 3,
                    List.of(), toHitMaps(matches, mode), toHitMaps(matches, mode), List.of(), toHitMaps(matches, "FINAL"),
                    null, elapsed(start), null));
            return matches;
        }

        try {
            VectorSearch vector = vectorSearch(q, Math.max(1, ragProperties.getVectorTopK()));
            List<ScoredDoc> vectorHits = vector.hits();
            List<ScoredDoc> bm25Hits = ragProperties.isBm25Enabled() ? bm25Search(q, ragProperties.getBm25TopK()) : List.of();
            List<ScoredDoc> fused = rrfFuse(vectorHits, bm25Hits, ragProperties.getFusionTopK());
            // Reranker 预留：当前无模型时按融合分排序
            List<ScoredDoc> finalHits = fused.stream().limit(Math.max(1, ragProperties.getFinalTopK())).toList();
            List<DiagnosisResult.Match> matches = finalHits.stream().map(this::toMatch).toList();
            List<DiagnosisResult.Match> reranked = (reranker != null && reranker.enabled()) ? reranker.rerank(q, matches) : matches;
            matches = alignEquipment(reranked, q);

            String mode = (bm25Hits.isEmpty() ? "HYBRID_VECTOR_ONLY" : "HYBRID_RRF");
            if ("LIKE".equals(vector.mode()) && bm25Hits.isEmpty()) mode = "LIKE";
            if ("CHROMA".equals(vector.mode())) {
                mode = bm25Hits.isEmpty() ? "CHROMA_VECTOR" : "HYBRID_CHROMA_RRF";
            }
            if ("VECTOR_LOW".equals(vector.mode()) && vectorHits.isEmpty() && bm25Hits.isEmpty()) {
                List<DiagnosisResult.Match> fallbackMatches = alignEquipment(knowledgeVectorCache.search(q), q);
                logSafe(buildLog(userId, conversationId, diagnosisSessionId, q, "LIKE", 3,
                        List.of(), toHitMaps(fallbackMatches, "LIKE"), toHitMaps(fallbackMatches, "LIKE"), List.of(),
                        toHitMaps(fallbackMatches, "LIKE"), null, elapsed(start), null));
                return fallbackMatches;
            }
            Double topScore = finalHits.isEmpty() ? null : finalHits.get(0).score;
            logSafe(buildLog(userId, conversationId, diagnosisSessionId, q, mode, ragProperties.getFinalTopK(),
                    toDocMaps(bm25Hits), toDocMaps(vectorHits), toDocMaps(fused), toHitMaps(reranked, "RERANK"), toDocMaps(finalHits),
                    topScore, elapsed(start), null));
            return matches;
        } catch (Exception e) {
            log.warn("Hybrid retrieval failed, fallback to legacy search: {}", e.getMessage());
            List<DiagnosisResult.Match> matches = alignEquipment(knowledgeVectorCache.search(q), q);
            String mode = detectMode(matches);
            logSafe(buildLog(userId, conversationId, diagnosisSessionId, q, "FALLBACK_LEGACY", 3,
                    List.of(), toHitMaps(matches, mode), toHitMaps(matches, mode), List.of(), toHitMaps(matches, "FINAL"),
                    null, elapsed(start), e.getMessage()));
            return matches;
        }
    }

    public RetrievalTestResponse test(RetrievalTestRequest request) {
        String q = request == null ? "" : request.getQuestion();
        int topK = request == null || request.getTopK() == null ? 5 : request.getTopK();
        Long categoryId = request == null ? null : request.getCategoryId();
        RetrievalTestResponse resp = new RetrievalTestResponse();
        resp.setEmbeddingModel(indexStatusService.embeddingModel());
        resp.setThreshold(indexStatusService.minSimilarity());
        int boundedTopK = Math.max(1, Math.min(topK, 20));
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

        VectorSearch vector = vectorSearch(q, boundedTopK);
        resp.setSearchMode(vector.mode());
        resp.setHits(toResponseHitsFromDocs(vector.hits()));

        try {
            List<ScoredDoc> bm25Hits = ragProperties.isBm25Enabled()
                    ? bm25Search(q, ragProperties.getBm25TopK()) : List.of();
            List<ScoredDoc> vectorHits = vector.hits();
            List<ScoredDoc> fused = rrfFuse(vectorHits, bm25Hits, ragProperties.getFusionTopK());
            List<ScoredDoc> finalHits = rerankDocs(q, fused.stream().limit(boundedTopK).toList());
            resp.setHits(toResponseHitsFromDocs(finalHits));
            resp.setBm25Hits(toResponseHitsFromDocs(bm25Hits));
            resp.setVectorHits(toResponseHitsFromDocs(vectorHits));
            resp.setFusedHits(toResponseHitsFromDocs(fused));
            resp.setSearchMode(vector.mode() + (bm25Hits.isEmpty() ? "+RRF" : "+BM25_RRF"));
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

    private VectorSearch vectorSearch(String query, int topK) {
        if (chromaVectorStoreClient != null && chromaVectorStoreClient.enabled()) {
            try {
                Optional<float[]> embedding = embeddingService.embed(query);
                if (embedding.isPresent()) {
                    List<com.example.campusrepair.service.rag.VectorStoreClient.QueryHit> chromaHits =
                            chromaVectorStoreClient.query(embedding.get(), topK);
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
                            if (kb == null || Boolean.TRUE.equals(kb.getIsDeleted())
                                    || !"APPROVED".equals(kb.getReviewStatus())
                                    || hit.score() < knowledgeVectorCache.minSimilarity()) {
                                continue;
                            }
                            hits.add(new ScoredDoc(kb, hit.score(), "CHROMA", hit.score()));
                        }
                        if (!hits.isEmpty()) {
                            return new VectorSearch("CHROMA", hits);
                        }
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
                .filter(hit -> !"VECTOR".equals(hit.source()) || hit.selected())
                .map(hit -> new ScoredDoc(hit.kb(), hit.similarity() == null ? 0.0 : hit.similarity(),
                        hit.source(), hit.similarity()))
                .toList();
        return new VectorSearch(result.searchMode(), hits);
    }

    private List<ScoredDoc> rerankDocs(String query, List<ScoredDoc> docs) {
        if (reranker == null || !reranker.enabled() || docs.isEmpty()) {
            return docs;
        }
        Map<Long, ScoredDoc> byId = new HashMap<>();
        List<DiagnosisResult.Match> matches = docs.stream().map(this::toMatch).toList();
        for (ScoredDoc doc : docs) {
            if (doc.kb().getId() != null) {
                byId.putIfAbsent(doc.kb().getId(), doc);
            }
        }
        return reranker.rerank(query, matches).stream()
                .map(match -> byId.get(match.getId()))
                .filter(Objects::nonNull)
                .toList();
    }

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
            if (score > 0) scored.add(new ScoredDoc(rows.get(i), score, "BM25", null));
        }
        scored.sort((a,b)->Double.compare(b.score,a.score));
        return scored.stream().limit(Math.max(1, topK)).toList();
    }

    private List<ScoredDoc> rrfFuse(List<ScoredDoc> vectorHits, List<ScoredDoc> bm25Hits, int topK) {
        Map<Long, ScoredDoc> byId = new HashMap<>();
        Map<Long, Double> rrf = new HashMap<>();
        Map<Long, Double> bestVecSim = new HashMap<>();
        int k = 60;
        applyRrf(vectorHits, byId, rrf, bestVecSim, k);
        applyRrf(bm25Hits, byId, rrf, bestVecSim, k);
        List<ScoredDoc> out = new ArrayList<>();
        for (Map.Entry<Long, Double> e : rrf.entrySet()) {
            ScoredDoc base = byId.get(e.getKey());
            if (base == null) continue;
            out.add(new ScoredDoc(base.kb, e.getValue(), "RRF", bestVecSim.get(e.getKey())));
        }
        out.sort((a,b)->Double.compare(b.score,a.score));
        return out.stream().limit(Math.max(1, topK)).toList();
    }

    private void applyRrf(List<ScoredDoc> hits, Map<Long, ScoredDoc> byId, Map<Long, Double> rrf,
                           Map<Long, Double> bestVecSim, int k) {
        for (int i = 0; i < hits.size(); i++) {
            ScoredDoc d = hits.get(i);
            if (d.kb == null || d.kb.getId() == null) continue;
            byId.putIfAbsent(d.kb.getId(), d);
            rrf.put(d.kb.getId(), rrf.getOrDefault(d.kb.getId(), 0.0) + 1.0 / (k + i + 1));
            if (d.vectorSimilarity != null) {
                Double prev = bestVecSim.get(d.kb.getId());
                if (prev == null || d.vectorSimilarity > prev) {
                    bestVecSim.put(d.kb.getId(), d.vectorSimilarity);
                }
            }
        }
    }

    private DiagnosisResult.Match toMatch(ScoredDoc d) {
        DiagnosisResult.Match m = new DiagnosisResult.Match();
        m.setId(d.kb.getId());
        m.setTitle(d.kb.getTitle());
        m.setQuestion(d.kb.getQuestion());
        m.setAnswer(d.kb.getAnswer());
        m.setCategoryId(d.kb.getCategoryId());
        // Preserve original vector similarity for confidence display; RRF fused score is not cosine similarity.
        m.setSimilarity(d.vectorSimilarity);
        return m;
    }

    /**
     * Nudge retrieval toward the equipment the user is actually talking about.
     * Without this, "门把手松动" can be dominated by "水龙头把手松动" and the
     * downstream model keeps explaining why it is not a water problem.
     * Only prunes cross-domain hits when at least one in-domain hit exists.
     */
    private List<DiagnosisResult.Match> alignEquipment(List<DiagnosisResult.Match> matches, String query) {
        if (matches == null || matches.size() < 2) return matches;
        String equipment = detectEquipment(query);
        if (equipment == null) return matches;
        List<DiagnosisResult.Match> same = new ArrayList<>();
        List<DiagnosisResult.Match> neutral = new ArrayList<>();
        for (DiagnosisResult.Match m : matches) {
            String category = detectEquipment(matchText(m));
            if (equipment.equals(category)) {
                same.add(m);
            } else if (category == null) {
                neutral.add(m);
            }
        }
        if (same.isEmpty()) return matches;
        List<DiagnosisResult.Match> out = new ArrayList<>(same);
        out.addAll(neutral);
        return out;
    }

    private String matchText(DiagnosisResult.Match m) {
        if (m == null) return "";
        return safe(m.getTitle()) + " " + safe(m.getQuestion());
    }

    private String detectEquipment(String text) {
        if (text == null || text.isBlank()) return null;
        String t = text.toLowerCase(Locale.ROOT);
        String best = null;
        int bestHits = 0;
        for (Map.Entry<String, List<String>> entry : EQUIPMENT_KEYWORDS.entrySet()) {
            int hits = 0;
            for (String keyword : entry.getValue()) {
                if (t.contains(keyword.toLowerCase(Locale.ROOT))) hits++;
            }
            if (hits > bestHits) {
                bestHits = hits;
                best = entry.getKey();
            }
        }
        return bestHits > 0 ? best : null;
    }

    private static final Map<String, List<String>> EQUIPMENT_KEYWORDS = createEquipmentKeywords();

    private static Map<String, List<String>> createEquipmentKeywords() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        // 家电放前面：像“洗衣机门打不开”同时含“门打不开”，优先归到家电而不是门锁。
        map.put("家电", List.of("洗衣机", "冰箱", "微波炉", "电风扇", "吹风机", "电视"));
        map.put("门锁", List.of("门锁", "门把手", "锁舌", "门禁", "钥匙", "门打不开", "门关不上", "锁芯", "门吸"));
        map.put("水暖", List.of("水龙头", "花洒", "淋浴", "水管", "水锤", "阀门", "马桶", "下水道", "饮水机", "排水管", "漏水"));
        map.put("供电", List.of("停电", "断电", "插座", "插排", "跳闸", "电闸", "空开", "漏电", "电表"));
        map.put("空调", List.of("空调", "外机", "制冷", "制热", "冷气"));
        map.put("热水器", List.of("热水器", "洗澡水", "水温"));
        map.put("网络", List.of("路由器", "wifi", "断网", "网络"));
        map.put("家具", List.of("衣柜", "柜门", "抽屉", "床架", "书桌"));
        map.put("灯具", List.of("台灯", "灯管", "灯具", "照明"));
        return Collections.unmodifiableMap(map);
    }

    private String bm25DocText(KnowledgeBase kb) {
        return documentBuilder.build(kb) + " " + safe(kb.getAnswer());
    }
    private String safe(String text) { return text == null ? "" : text; }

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

    private String detectMode(List<DiagnosisResult.Match> matches) {
        if (matches == null || matches.isEmpty()) return "EMPTY";
        boolean hasSim = matches.stream().anyMatch(m -> m.getSimilarity() != null);
        return hasSim ? "VECTOR" : "LIKE";
    }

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

    private List<Map<String, Object>> toDocMaps(List<ScoredDoc> docs) {
        if (docs == null) return List.of();
        List<Map<String, Object>> list = new ArrayList<>();
        for (ScoredDoc d : docs) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", d.kb == null ? null : d.kb.getId());
            map.put("score", d.score);
            map.put("source", d.source);
            list.add(map);
        }
        return list;
    }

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

    private void logSafe(KnowledgeRetrievalLog row) {
        try {
            retrievalLogRepository.save(row);
        } catch (Exception e) {
            // 向量缺失/异常时回退 LIKE
            log.debug("retrieval log save skipped: {}", e.getMessage());
        }
    }

    private String toJson(Object o) {
        try { return objectMapper.writeValueAsString(o); } catch (Exception e) { return null; }
    }

    private int elapsed(long start) { return (int) Math.max(0, System.currentTimeMillis() - start); }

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

    private List<RetrievalTestResponse.Hit> toResponseHitsFromDocs(List<ScoredDoc> docs) {
        if (docs == null) return List.of();
        List<RetrievalTestResponse.Hit> list = new ArrayList<>();
        for (ScoredDoc d : docs) {
            RetrievalTestResponse.Hit hit = new RetrievalTestResponse.Hit();
            hit.setKnowledgeId(d.kb() == null ? null : d.kb().getId());
            hit.setTitle(d.kb() == null ? null : d.kb().getTitle());
            hit.setQuestion(d.kb() == null ? null : d.kb().getQuestion());
            hit.setCategoryId(d.kb() == null ? null : d.kb().getCategoryId());
            hit.setSimilarity(d.vectorSimilarity());
            hit.setRankScore(d.score());
            hit.setPassedThreshold("VECTOR".equals(d.source()) ? Boolean.TRUE : null);
            hit.setSelected(true);
            hit.setSource(d.source());
            list.add(hit);
        }
        return list;
    }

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

    private record ScoredDoc(KnowledgeBase kb, double score, String source, Double vectorSimilarity) {}

    private record VectorSearch(String mode, List<ScoredDoc> hits) {}
}
