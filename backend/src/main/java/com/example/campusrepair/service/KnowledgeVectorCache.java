package com.example.campusrepair.service;

import com.example.campusrepair.dto.DiagnosisResult;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.util.CosineSimilarity;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 维修知识库内存向量缓存
 *
 * @Description 启动时全量读 knowledge_base（已上架 + 未删除），调硅基流动 Embedding
 *              把"关键词 + 标准问题"转成向量，全部载入内存 List。
 *              检索时对当前问题做 Embedding，内存算余弦相似度取 Top3 并过滤阈值；
 *              Embedding 异常（或缓存为空、向量检索无命中）降级为 MySQL keywords LIKE。
 *              不引入 Milvus/Chroma 等额外向量库。
 *              刷新策略（P0 修复）：先在本地构建新快照、全部成功后再原子替换，
 *              任何失败都清空缓存并标记 FAILED——宁可走 LIKE 降级，也绝不把可能
 *              含已下线/已删除条目的旧索引继续当正常诊断依据。
 * @Author 闵娟
 * @Date 2026-11-24
 * @Version 1.1
 */
@Slf4j
@Service
public class KnowledgeVectorCache {

    private static final int TOP_K = 3;

    /** LIKE 降级时的口语同义词：学生不会用"忽冷忽热"这种标准词 */
    private static final Map<String, List<String>> COLLOQUIAL_KEYWORDS;

    static {
        // 顺序有意义：先按症状命中，再按设备命中，避免"热水器"把"不加热"顶成 Top-1
        Map<String, List<String>> synonyms = new LinkedHashMap<>();
        synonyms.put("忽上忽下", List.of("忽冷忽热", "水温"));
        synonyms.put("忽高忽低", List.of("忽冷忽热", "水温"));
        synonyms.put("一会烫", List.of("忽冷忽热", "水温"));
        synonyms.put("一会儿烫", List.of("忽冷忽热", "水温"));
        synonyms.put("一会凉", List.of("忽冷忽热", "水温"));
        synonyms.put("一会儿凉", List.of("忽冷忽热", "水温"));
        synonyms.put("冷热", List.of("忽冷忽热"));
        synonyms.put("洗澡", List.of("热水器", "水温"));
        synonyms.put("淋浴", List.of("淋浴", "水温"));
        COLLOQUIAL_KEYWORDS = Collections.unmodifiableMap(synonyms);
    }

    /** 低于此相似度不进 Top3 */
    @Value("${rag.min-similarity:0.6}")
    private double minSimilarity;

    private final KnowledgeBaseRepository repository;
    private final EmbeddingService embeddingService;
    private final KnowledgeDocumentBuilder documentBuilder;

    /** copy-on-write：刷新时整体替换，检索线程只读，无需加锁 */
    private volatile List<VectorEntry> cache = List.of();

    /**
     * 索引运行状态快照（整体替换，不加锁）。
     * state：INIT=启动中 / READY=全部向量化 / PARTIAL=部分向量化失败 /
     *        EMPTY=无可上架知识 / FAILED=重建失败（检索已降级 LIKE）
     */
    private volatile IndexStatus status = new IndexStatus("INIT", 0, 0, 0, null, null);

/** 索引状态快照：state 见字段注释，totalRows/vectorized/failedRows 为向量化统计，lastError 为最近失败原因。 */
    public record IndexStatus(String state, int totalRows, int vectorized, int failedRows,
                              LocalDateTime refreshedAt, String lastError) {
    }

/** 缓存快照元素：已上架知识条目及其向量（检索时只读遍历）。 */
    private record VectorEntry(KnowledgeBase kb, float[] vector) {
    }

    public KnowledgeVectorCache(KnowledgeBaseRepository repository,
                                EmbeddingService embeddingService,
                                KnowledgeDocumentBuilder documentBuilder) {
        this.repository = repository;
        this.embeddingService = embeddingService;
        this.documentBuilder = documentBuilder;
    }

    /**
     * 启动即加载；任何失败只记状态并清空缓存，自动走 LIKE，不让启动失败
     *
     * 也是全量重建入口（@PostConstruct 启动加载与事件监听器重建共用同一方法）：
     * 先在本地构建新快照、全部成功后一次性原子替换 volatile cache（copy-on-write，
     * 检索线程无锁读）；成功后回写每条知识的 index_status（READY/FAILED）与 index_modified_at。
     * 失败分支一律清空旧缓存并标 FAILED——宁可降级 LIKE，也不让过期索引冒充最新结果。
     */
    @PostConstruct
    public void refresh() {
        List<KnowledgeBase> rows;
        try {
            rows = repository.browseApproved(null);
        } catch (Exception e) {
            // 数据库都读不出来：清空旧缓存（可能含已下线条目）+ 明确标记异常
            cache = List.of();
            status = new IndexStatus("FAILED", 0, 0, 0, LocalDateTime.now(),
                    "读取知识库失败: " + e.getMessage());
            log.warn("知识库缓存刷新失败（读库异常），检索将走 LIKE 降级：{}", e.getMessage());
            return;
        }
        if (rows.isEmpty()) {
            cache = List.of();
            status = new IndexStatus("EMPTY", 0, 0, 0, LocalDateTime.now(), null);
            log.info("知识库缓存刷新完成：0 条（检索将走 LIKE 降级）");
            return;
        }
        List<String> texts = rows.stream()
                .map(documentBuilder::build)
                .toList();
        List<VectorEntry> loaded = new ArrayList<>();
        String embedError = null;
        try {
            List<Optional<float[]>> vectors = embeddingService.embedBatch(texts);
            for (int i = 0; i < rows.size(); i++) {
                Optional<float[]> vector = i < vectors.size() ? vectors.get(i) : Optional.empty();
                if (vector.isPresent()) {
                    loaded.add(new VectorEntry(rows.get(i), vector.get()));
                }
            }
        } catch (Exception e) {
            embedError = e.getMessage();
        }
        if (loaded.isEmpty()) {
            // 向量化全挂（多半是 Embedding 服务不可用）：清空旧缓存，
            // 不能让可能过期的旧索引继续冒充最新结果
            cache = List.of();
            status = new IndexStatus("FAILED", rows.size(), 0, rows.size(), LocalDateTime.now(),
                    embedError == null ? "全部条目向量化失败" : embedError);
            log.warn("知识库缓存刷新失败（向量化全失败），检索将走 LIKE 降级：{}", embedError);
            return;
        }
        // 先构建完新快照，再一次性原子替换（copy-on-write）
        cache = List.copyOf(loaded);
        int failed = rows.size() - loaded.size();
        status = new IndexStatus(failed == 0 ? "READY" : "PARTIAL",
                rows.size(), loaded.size(), failed, LocalDateTime.now(), embedError);
        writeBackIndexStatus(rows, loaded);
        if (failed > 0) {
            log.warn("知识库缓存刷新完成：共 {} 条，{} 条已向量化，{} 条向量化失败（失败条目可能被 LIKE 兜底）: {}",
                    rows.size(), loaded.size(), failed, embedError);
        } else {
            log.info("知识库缓存刷新完成：共 {} 条，全部 {} 条已向量化", rows.size(), loaded.size());
        }
    }

    /** 当前缓存中的向量化条目数（管理端监控回显） */
    public int cachedSize() {
        return cache.size();
    }

    /** 当前索引状态快照（管理端回显用，字段见 IndexStatus） */
    public IndexStatus status() {
        return status;
    }

    /** 检索相似度阈值，来自配置 rag.min-similarity（默认 0.6，低于此不进 Top3） */
    public double minSimilarity() {
        return minSimilarity;
    }

    /** 当前 Embedding 模型名（来自 EmbeddingService，换模型后需全量重建才口径一致） */
    public String embeddingModel() {
        return embeddingService.modelName();
    }

    /**
     * 检索 Top3：向量余弦优先，异常/无命中降级 LIKE。
     * 返回仅含通过 minSimilarity 阈值的条目；similarity=null 表示 LIKE 降级无真实评分。
     */
    public List<DiagnosisResult.Match> search(String question) {
        return search(question, null, TOP_K).stream()
                .filter(DetailedHit::selected)
                .limit(TOP_K)
                .map(h -> toMatch(h.kb(), h.similarity()))
                .toList();
    }

    /** 单条候选明细：similarity=null 表示 LIKE 降级无真实评分；selected 表示是否过阈值并入选 */
    public record DetailedHit(KnowledgeBase kb, Double similarity, Boolean passedThreshold,
                              boolean selected, String source) {
    }

    /** 检索结果：searchMode ∈ VECTOR / VECTOR_LOW / LIKE / EMPTY，hits 按相似度降序 */
    public record DetailedSearchResult(String searchMode, List<DetailedHit> hits) {
    }

    /**
     * 管理端检索测试：返回真实 TopK 候选、相似度、阈值通过情况与选中情况。
     * LIKE 降级时 similarity 为 null，不伪造评分。
     */
    public DetailedSearchResult searchDetailed(String question, Long categoryId, int topK) {
        String q = question == null ? "" : question.trim();
        int k = Math.max(1, Math.min(topK, 20));
        if (q.isEmpty()) {
            return new DetailedSearchResult("EMPTY", List.of());
        }
        List<VectorEntry> snapshot = cache;
        if (!snapshot.isEmpty()) {
            Optional<float[]> queryVector = embeddingService.embed(q);
            if (queryVector.isPresent()) {
                List<Scored> scored = new ArrayList<>();
                for (VectorEntry entry : snapshot) {
                    if (categoryId != null && !categoryId.equals(entry.kb().getCategoryId())) {
                        continue;
                    }
                    double similarity = CosineSimilarity.of(queryVector.get(), entry.vector());
                    scored.add(new Scored(entry.kb(), similarity));
                }
                scored.sort(Comparator.comparingDouble(Scored::similarity).reversed());
                List<DetailedHit> top = new ArrayList<>();
                int selectedCount = 0;
                for (int i = 0; i < scored.size() && top.size() < k; i++) {
                    Scored s = scored.get(i);
                    boolean passed = s.similarity() >= minSimilarity;
                    boolean selected = passed && selectedCount < k;
                    if (selected) selectedCount++;
                    top.add(new DetailedHit(s.kb(), s.similarity(), passed, selected, "VECTOR"));
                }
                // 若向量有命中但都未过阈值，仍返回真实候选；searchMode 标记 VECTOR_LOW
                boolean anySelected = top.stream().anyMatch(DetailedHit::selected);
                return new DetailedSearchResult(anySelected ? "VECTOR" : "VECTOR_LOW", top);
            }
        }
        // LIKE 降级：无真实相似度
        List<KnowledgeBase> likeRows = likeSearchRows(q, categoryId, k);
        List<DetailedHit> hits = new ArrayList<>();
        for (int i = 0; i < likeRows.size(); i++) {
            hits.add(new DetailedHit(likeRows.get(i), null, null, true, "LIKE"));
        }
        return new DetailedSearchResult("LIKE", hits);
    }

    /** 强制 LIKE 降级检索（管理端对照测试用）：不碰向量缓存，similarity 恒为 null，不伪造评分 */
    public DetailedSearchResult searchLikeDetailed(String question, Long categoryId, int topK) {
        String q = question == null ? "" : question.trim();
        int k = Math.max(1, Math.min(topK, 20));
        List<DetailedHit> hits = likeSearchRows(q, categoryId, k).stream()
                .map(kb -> new DetailedHit(kb, null, null, true, "LIKE"))
                .toList();
        return new DetailedSearchResult("LIKE", hits);
    }

    /**
     * 公共 search(String) 的实现：委托 searchDetailed 取候选，
     * VECTOR_LOW（有向量候选但全部未过阈值）时按原行为降级 LIKE，否则返回向量命中。
     */
    private List<DetailedHit> search(String question, Long categoryId, int topK) {
        DetailedSearchResult r = searchDetailed(question, categoryId, topK);
        if ("VECTOR_LOW".equals(r.searchMode())) {
            // 与原行为一致：向量无过阈值命中时降级 LIKE
            List<KnowledgeBase> likeRows = likeSearchRows(question == null ? "" : question.trim(), categoryId, topK);
            List<DetailedHit> hits = new ArrayList<>();
            for (KnowledgeBase kb : likeRows) {
                hits.add(new DetailedHit(kb, null, null, true, "LIKE"));
            }
            return hits;
        }
        return r.hits();
    }

/** 检索评分中间结果：知识条目 + 与查询向量的余弦相似度。 */
    private record Scored(KnowledgeBase kb, double similarity) {
    }

    /** MySQL keywords LIKE 降级：原文 → 口语同义词 → 种子关键词反查 */
    private List<DiagnosisResult.Match> likeSearch(String q) {
        return likeSearchRows(q, null, TOP_K).stream()
                .map(kb -> toMatch(kb, null))
                .toList();
    }

    /** LIKE 三级兜底：原文直接匹配 → 口语同义词展开（COLLOQUIAL_KEYWORDS）→ 条目关键词反查；保序去重取 topK */
    private List<KnowledgeBase> likeSearchRows(String q, Long categoryId, int topK) {
        List<KnowledgeBase> direct = searchApprovedRows(q, categoryId);
        if (!direct.isEmpty()) {
            return direct.stream().limit(topK).toList();
        }
        String lower = q.toLowerCase();
        Map<Long, KnowledgeBase> found = new LinkedHashMap<>();
        COLLOQUIAL_KEYWORDS.forEach((phrase, keywords) -> {
            if (lower.contains(phrase)) {
                for (String keyword : keywords) {
                    for (KnowledgeBase kb : searchApprovedRows(keyword, categoryId)) {
                        found.putIfAbsent(kb.getId(), kb);
                    }
                }
            }
        });
        if (!found.isEmpty()) {
            return found.values().stream().limit(topK).toList();
        }
        return keywordReverseSearchRows(q, categoryId, topK);
    }

    /** 用条目自己的关键词反查问题文本，命中数多的排前面（短句兜底） */
    private List<DiagnosisResult.Match> keywordReverseSearch(String q) {
        return keywordReverseSearchRows(q, null, TOP_K).stream()
                .map(kb -> toMatch(kb, null))
                .toList();
    }

    /** 关键词条目反查问题文本：命中数多者优先，同分按 helpful 高者靠前，截取 topK */
    private List<KnowledgeBase> keywordReverseSearchRows(String q, Long categoryId, int topK) {
        String lower = q.toLowerCase();
        return repository.browseApproved(categoryId).stream()
                .map(kb -> Map.entry(kb, countKeywordHits(kb, lower)))
                .filter(entry -> entry.getValue() > 0)
                .sorted(Comparator
                        .<Map.Entry<KnowledgeBase, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(entry -> entry.getKey().getHelpful() == null
                                ? 0L : entry.getKey().getHelpful().longValue(), Comparator.reverseOrder()))
                .limit(topK)
                .map(Map.Entry::getKey)
                .toList();
    }

    /** 统计问题文本命中的关键词数：同义词命中记 2 分（口语表达权重更高），普通字段命中记 1 分 */
    private int countKeywordHits(KnowledgeBase kb, String lowerQuestion) {
        int hits = 0;
        hits += countHitsInField(kb.getKeyword(), lowerQuestion);
        hits += countHitsInField(kb.getEquipmentType(), lowerQuestion);
        hits += countHitsInField(kb.getFaultType(), lowerQuestion);
        hits += countHitsInField(kb.getSymptom(), lowerQuestion);
        for (String synonym : readJsonList(kb.getSynonyms())) {
            String normalized = synonym.trim().toLowerCase();
            if (normalized.length() >= 2 && lowerQuestion.contains(normalized)) {
                hits += 2; // 口语同义表达命中权重略高
            }
        }
        return hits;
    }

/** 统计单个字段（按 ,，、空白 切词）在问题文本中命中的长度≥2 词数。 */
    private int countHitsInField(String field, String lowerQuestion) {
        if (field == null || field.isBlank()) {
            return 0;
        }
        int hits = 0;
        for (String token : field.split("[,，、\\s]+")) {
            String normalized = token.trim().toLowerCase();
            if (normalized.length() >= 2 && lowerQuestion.contains(normalized)) {
                hits++;
            }
        }
        return hits;
    }

/** 原文 LIKE 检索知识库条目并转 Match（不查文档分块），供测试/对照场景使用。 */
    private List<DiagnosisResult.Match> searchMatches(String query) {
        return searchApprovedRows(query, null).stream()
                .map(kb -> toMatch(kb, null))
                .toList();
    }

/** 调仓库按原文搜索已上架知识，并按类别过滤（categoryId 为空不过滤）。 */
    private List<KnowledgeBase> searchApprovedRows(String query, Long categoryId) {
        return repository.searchApproved(query).stream()
                .filter(kb -> categoryId == null || categoryId.equals(kb.getCategoryId()))
                .toList();
    }

/** 解析 JSON 字符串数组（同义词列）；空值/格式异常统一返回空列表。 */
    private List<String> readJsonList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> list = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readValue(json, new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
            return list == null ? List.of() : list;
        } catch (Exception ignored) {
            return List.of();
        }
    }

/** KnowledgeBase 转检索命中 Match（LIKE 降级 similarity 传 null，不伪造评分）。 */
    private DiagnosisResult.Match toMatch(KnowledgeBase kb, Double similarity) {
        DiagnosisResult.Match match = new DiagnosisResult.Match();
        match.setId(kb.getId());
        match.setTitle(kb.getTitle());
        match.setQuestion(kb.getQuestion());
        match.setAnswer(kb.getAnswer());
        match.setHelpful(kb.getHelpful() == null ? 0L : kb.getHelpful().longValue());
        match.setCategoryId(kb.getCategoryId());
        match.setSimilarity(similarity);
        return match;
    }

/** null 转空串工具，供文本处理复用。 */
    private String safe(String text) {
        return text == null ? "" : text;
    }
    /**
     * 把本轮向量化结果回写到每条知识的 index_status（READY/FAILED）与 index_modified_at，
     * 供管理端逐条核对索引健康度。回写失败仅告警——缓存快照已建好，不影响检索。
     */
    private void writeBackIndexStatus(List<KnowledgeBase> rows, List<VectorEntry> loaded) {
        try {
            java.time.LocalDateTime now = java.time.LocalDateTime.now();
            java.util.Set<Long> vectorizedIds = new java.util.HashSet<>();
            for (VectorEntry e : loaded) {
                if (e.kb() != null && e.kb().getId() != null) vectorizedIds.add(e.kb().getId());
            }
            List<KnowledgeBase> toSave = new ArrayList<>();
            for (KnowledgeBase kb : rows) {
                if (kb == null || kb.getId() == null) continue;
                String next = vectorizedIds.contains(kb.getId()) ? "READY" : "FAILED";
                // only update when changed to avoid noisy writes? still cheap for ~100 rows
                kb.setIndexStatus(next);
                kb.setIndexModifiedAt(now);
                toSave.add(kb);
            }
            if (!toSave.isEmpty()) {
                repository.saveAll(toSave);
            }
        } catch (Exception ex) {
            log.warn("回写知识库索引状态失败: {}", ex.getMessage());
        }
    }

}
