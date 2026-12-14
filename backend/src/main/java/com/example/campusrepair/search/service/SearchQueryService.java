package com.example.campusrepair.search.service;

import com.example.campusrepair.search.client.EsClient;
import com.example.campusrepair.search.config.SearchProperties;
import com.example.campusrepair.search.model.DeepPageResult;
import com.example.campusrepair.search.model.SearchDocument;
import com.example.campusrepair.search.model.SearchHit;
import com.example.campusrepair.search.model.SearchPage;
import com.example.campusrepair.search.model.SuggestItem;
import com.example.campusrepair.search.util.HighlightUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 搜索查询服务：全文、联想、高亮、语义、错别字、深分页。
 *
 * <p>查询 DSL 全部集中在本类，答辩时可以从这里追到每一条 ES 请求：</p>
 * <ul>
 *   <li>{@link #search}：普通分页/游标分页，全文 + 高亮 + 错别字纠正；</li>
 *   <li>{@link #suggest}：completion + search_as_you_type 双通道联想；</li>
 *   <li>{@link #semanticSearch}：dense_vector kNN；</li>
 *   <li>{@link #deepPage}：from 与 search_after 的 410 万偏移对比。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchQueryService {

    private static final Set<String> DOC_TYPES = Set.of("ALL", "ORDER", "KNOWLEDGE");
    private static final Set<String> MODES = Set.of("FULLTEXT", "FUZZY", "SEMANTIC", "AUTO");

    private final EsClient esClient;
    private final SearchProperties properties;
    private final SearchLexicon lexicon;
    private final SemanticVectorService semanticVectorService;
    private final ObjectMapper objectMapper;

    /* =====================================================================
     * 1. 普通搜索：全文 / 错别字 / 自动
     * ===================================================================== */

    public SearchPage search(String query, String docType, String mode, int page, int size,
                             boolean highlight, String cursor, String pitId) {
        String q = query == null ? "" : query.trim();
        String type = normalizeDocType(docType);
        String searchMode = normalizeMode(mode);
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, size));

        if (!properties.isEnabled()) {
            return emptyPage(safePage, safeSize, "\u641c\u7d22\u6a21\u5757\u5df2\u5173\u95ed");
        }
        if (!StringUtils.hasText(q)) {
            return emptyPage(safePage, safeSize, "\u8bf7\u8f93\u5165\u641c\u7d22\u8bcd");
        }

        SearchLexicon.Correction correction = lexicon.correct(q);
        boolean typo = correction.changed();
        String effectiveQuery = ("FUZZY".equals(searchMode) || "AUTO".equals(searchMode)) && typo
                ? correction.corrected() : q;

        if ("SEMANTIC".equals(searchMode)) {
            return semanticSearch(q, effectiveQuery, type, safePage, safeSize, highlight, typo);
        }

        Map<String, Object> body = buildLexicalBody(effectiveQuery, type, searchMode,
                safePage, safeSize, highlight, cursor, pitId);
        JsonNode response;
        try {
            response = esClient.post(searchEndpoint(pitId), body);
        } catch (Exception e) {
            // ES 不可用时不让整个搜索页 500，前端可以展示“稍后重试”而不是报错弹窗。
            log.warn("ES 全文检索失败：{}", e.getMessage());
            return SearchPage.builder()
                    .total(0).page(safePage).size(safeSize).tookMs(0)
                    .mode(searchMode).correctedQuery(correction.corrected()).typoCorrected(typo)
                    .items(List.of())
                    .note("搜索服务暂不可用，请检查 Elasticsearch 是否启动后重试")
                    .build();
        }
        SearchPage pageResult = parsePage(response, safePage, safeSize, searchMode,
                correction.corrected(), typo, highlight);

        // AUTO 模式先走词典纠错；纠错后仍无结果时，再自动补一次 ES fuzzy，
        // 这样词典没收录的错别字也能召回，而不是直接告诉用户“无结果”。
        if ("AUTO".equals(searchMode) && pageResult.getTotal() == 0) {
            try {
                Map<String, Object> fuzzyBody = buildLexicalBody(effectiveQuery, type, "FUZZY",
                        safePage, safeSize, highlight, cursor, pitId);
                JsonNode fuzzyResponse = esClient.post(searchEndpoint(pitId), fuzzyBody);
                SearchPage fuzzyPage = parsePage(fuzzyResponse, safePage, safeSize, "FUZZY",
                        correction.corrected(), typo, highlight);
                fuzzyPage.setNote("未命中精确结果，已自动启用模糊匹配");
                return fuzzyPage;
            } catch (Exception e) {
                log.debug("AUTO 模糊兜底失败：{}", e.getMessage());
            }
        }
        return pageResult;
    }

    /* =====================================================================
     * 2. 联想提示：completion + search_as_you_type
     * ===================================================================== */

    public List<SuggestItem> suggest(String query, int limit) {
        String q = query == null ? "" : query.trim();
        int safeLimit = Math.min(20, Math.max(1, limit));
        if (!properties.isEnabled() || q.isBlank()) {
            return List.of();
        }
        SearchLexicon.Correction correction = lexicon.correct(q);
        String effective = correction.changed() ? correction.corrected() : q;

        List<SuggestItem> result = new ArrayList<>();
        if (correction.changed()) {
            result.add(SuggestItem.builder()
                    .text(correction.corrected())
                    .type("CORRECTION")
                    .score(100.0)
                    .build());
        }

        // 2.1 completion suggester：适合标题前缀，带 fuzzy 容错
        try {
            Map<String, Object> completion = Map.of(
                    "_source", List.of("title", "docType", "businessId"),
                    "suggest", Map.of("title_suggest", Map.of(
                            "prefix", effective,
                            "completion", Map.of(
                                    "field", "suggest",
                                    "size", safeLimit,
                                    "skip_duplicates", true,
                                    "fuzzy", Map.of("fuzziness", "AUTO")
                            )
                    ))
            );
            JsonNode response = esClient.post("/" + properties.getIndex() + "/_search", completion);
            for (JsonNode option : response.path("suggest").path("title_suggest").path(0).path("options")) {
                String text = option.path("text").asText("");
                String docType = option.path("_source").path("docType").asText(null);
                addSuggest(result, text, "COMPLETION", docType,
                        option.path("_source").path("businessId").asLong(0),
                        option.path("_score").asDouble(0));
            }
        } catch (Exception e) {
            log.debug("completion 联想失败，继续尝试 search_as_you_type：{}", e.getMessage());
        }

        // 2.2 search_as_you_type：输入 "热" 也能命中 "热水器不加热"
        try {
            Map<String, Object> body = Map.of(
                    "size", safeLimit,
                    "_source", List.of("title", "docType", "businessId"),
                    "query", Map.of("bool", Map.of(
                            "filter", List.of(Map.of("term", Map.of("deleted", false))),
                            "must", List.of(Map.of("multi_match", Map.of(
                                    "query", effective,
                                    "type", "bool_prefix",
                                    "fields", List.of("title.sayt", "title.sayt._2gram", "title.sayt._3gram")
                            )))
                    ))
            );
            JsonNode response = esClient.post("/" + properties.getIndex() + "/_search", body);
            for (JsonNode hit : response.path("hits").path("hits")) {
                addSuggest(result, hit.path("_source").path("title").asText(""),
                        "TITLE", hit.path("_source").path("docType").asText(null),
                        hit.path("_source").path("businessId").asLong(0),
                        hit.path("_score").asDouble(0));
            }
        } catch (Exception e) {
            log.debug("search_as_you_type 联想失败：{}", e.getMessage());
        }

        return result.stream().limit(safeLimit).toList();
    }

    /* =====================================================================
     * 3. 语义搜索：ES kNN
     * ===================================================================== */

    private SearchPage semanticSearch(String originalQuery, String effectiveQuery, String type,
                                      int page, int size, boolean highlight, boolean typo) {
        SemanticVectorService.VectorResult queryVector = semanticVectorService.embedQuery(effectiveQuery);
        List<Object> filters = baseFilters(type);
        filters.add(Map.of("term", Map.of("vectorModel", queryVector.model())));

        Map<String, Object> knn = new LinkedHashMap<>();
        knn.put("field", "semanticVector");
        knn.put("query_vector", queryVector.vector());
        knn.put("k", Math.max(size * 3, 50));
        knn.put("num_candidates", Math.max(size * 10, 200));
        knn.put("filter", Map.of("bool", Map.of("filter", filters)));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", size);
        body.put("track_total_hits", true);
        body.put("_source", sourceFilter());
        body.put("knn", knn);
        if (highlight) {
            body.put("highlight", highlightSpec());
        }

        try {
            JsonNode response = esClient.post("/" + properties.getIndex() + "/_search", body);
            SearchPage pageResult = parsePage(response, 1, size, "SEMANTIC_VECTOR",
                    effectiveQuery, typo, highlight);
            if (pageResult.getTotal() > 0) {
                return pageResult;
            }
        } catch (Exception e) {
            log.warn("ES 向量检索失败，降级为同义词扩展：{}", e.getMessage());
        }

        // 无向量命中（例如历史数据还没重建索引）时，用领域同义词召回保底。
        try {
            Map<String, Object> fallback = buildLexicalBody(
                    String.join(" ", lexicon.expand(effectiveQuery)), type, "FULLTEXT",
                    1, size, highlight, null, null);
            JsonNode response = esClient.post("/" + properties.getIndex() + "/_search", fallback);
            SearchPage pageResult = parsePage(response, 1, size, "SEMANTIC_FALLBACK",
                    effectiveQuery, typo, highlight);
            pageResult.setNote("\u5f53\u524d\u6570\u636e\u672a\u5efa\u5411\u91cf\u6216\u5411\u91cf\u6a21\u578b\u4e0d\u5339\u914d\uff0c\u5df2\u81ea\u52a8\u964d\u7ea7\u4e3a\u9886\u57df\u540c\u4e49\u8bcd\u68c0\u7d22");
            return pageResult;
        } catch (Exception e) {
            log.warn("ES 同义词降级检索也失败：{}", e.getMessage());
            return SearchPage.builder()
                    .total(0).page(1).size(size).tookMs(0)
                    .mode("SEMANTIC_FALLBACK").correctedQuery(effectiveQuery).typoCorrected(typo)
                    .items(List.of())
                    .note("搜索服务暂不可用，请检查 Elasticsearch 是否启动后重试")
                    .build();
        }
    }

    /* =====================================================================
     * 4. 千万级深分页：from vs search_after
     * ===================================================================== */

    public DeepPageResult deepPage(String query, long offset, int size, String mode, boolean usePit) {
        String q = StringUtils.hasText(query) ? query.trim() : "\u6f0f\u6c34";
        long safeOffset = Math.max(0, offset);
        int safeSize = Math.min(100, Math.max(1, size));
        String safeMode = "FROM".equalsIgnoreCase(mode) ? "FROM" : "SEARCH_AFTER";
        long start = System.nanoTime();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("track_total_hits", true);
        body.put("size", safeSize);
        body.put("_source", List.of("seq", "docType", "title", "content"));
        body.put("query", Map.of("match", Map.of("title", q)));
        body.put("sort", List.of(Map.of("seq", Map.of("order", "asc"))));
        body.put("highlight", highlightSpec());

        String endpoint = "/" + properties.getBenchIndex() + "/_search";
        String pitId = null;
        if ("FROM".equals(safeMode)) {
            body.put("from", safeOffset);
        } else {
            if (safeOffset > 0) {
                // 跳过前 offset 条，最后一条被跳过的 seq 是 offset-1，因此从 offset 开始取。
                body.put("search_after", List.of(safeOffset - 1));
            }
            if (usePit) {
                pitId = openPit();
                if (pitId != null) {
                    body.put("pit", Map.of("id", pitId, "keep_alive", "2m"));
                    endpoint = "/_search";
                }
            }
        }

        try {
            JsonNode response;
            try {
                response = esClient.post(endpoint, body);
            } catch (Exception e) {
                // PIT 会自动追加 _shard_doc 排序，而这里为了演示 offset→游标，
                // 只传了 seq 一个 search_after 值；长度不匹配时自动退回普通索引查询，
                // 保证“深分页对比”按钮不会因为 PIT 版本差异直接失败。
                if (pitId == null) {
                    throw e;
                }
                log.debug("PIT 深分页失败，退回普通 search_after：{}", e.getMessage());
                closePit(pitId);
                pitId = null;
                body.remove("pit");
                endpoint = "/" + properties.getBenchIndex() + "/_search";
                response = esClient.post(endpoint, body);
            }
            long wallMs = (System.nanoTime() - start) / 1_000_000;
            List<SearchHit> items = parseHits(response, true);
            String note = "FROM".equals(safeMode)
                    ? "from=" + safeOffset + "：ES 需要先取出并丢弃前 " + safeOffset + " 条，偏移越大越慢"
                    : "search_after=" + (safeOffset > 0 ? safeOffset - 1 : "start")
                    + "：按 seq 游标直接定位，跳过多少条都不增加成本";
            return DeepPageResult.builder()
                    .mode(safeMode)
                    .offset(safeOffset)
                    .size(safeSize)
                    .total(response.path("hits").path("total").path("value").asLong(0))
                    .tookMs(response.path("took").asLong(0))
                    .wallMs(wallMs)
                    .index(properties.getBenchIndex())
                    .pitId(pitId)
                    .items(items)
                    .note(note)
                    .build();
        } finally {
            if (pitId != null) {
                closePit(pitId);
            }
        }
    }

    /* =====================================================================
     * 查询 DSL 构造
     * ===================================================================== */

    private Map<String, Object> buildLexicalBody(String query, String type, String mode,
                                                 int page, int size, boolean highlight,
                                                 String cursor, String pitId) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (cursor == null || cursor.isBlank()) {
            body.put("from", (page - 1) * size);
        }
        body.put("size", size);
        body.put("track_total_hits", true);
        body.put("_source", sourceFilter());
        body.put("query", lexicalQuery(query, type, mode));
        body.put("sort", List.of(
                Map.of("_score", Map.of("order", "desc")),
                Map.of("createdAtMillis", Map.of("order", "desc", "missing", "_last")),
                Map.of("id", Map.of("order", "asc"))
        ));
        List<Object> searchAfter = decodeCursor(cursor);
        if (!searchAfter.isEmpty()) {
            body.put("search_after", searchAfter);
        }
        if (highlight) {
            body.put("highlight", highlightSpec());
        }
        if (pitId != null && !pitId.isBlank()) {
            body.put("pit", Map.of("id", pitId, "keep_alive", "2m"));
        }
        return body;
    }

    private Map<String, Object> lexicalQuery(String query, String type, String mode) {
        List<Object> filters = baseFilters(type);
        List<Object> must = new ArrayList<>();
        List<Object> should = new ArrayList<>();

        boolean fuzzy = "FUZZY".equals(mode);
        Map<String, Object> multiMatch = new LinkedHashMap<>();
        multiMatch.put("query", query);
        multiMatch.put("fields", List.of("title^5", "title.autocomplete^3", "keywords^3", "content"));
        multiMatch.put("type", "best_fields");
        multiMatch.put("operator", "or");
        multiMatch.put("minimum_should_match", "60%");
        if (fuzzy) {
            multiMatch.put("fuzziness", "AUTO");
            multiMatch.put("prefix_length", 1);
            multiMatch.put("max_expansions", 50);
        }
        must.add(Map.of("multi_match", multiMatch));

        // 完整短语命中给更高权重：标题短语 > 内容短语
        should.add(Map.of("match_phrase", Map.of("title", Map.of("query", query, "boost", 8))));
        should.add(Map.of("match_phrase", Map.of("content", Map.of("query", query, "boost", 2))));
        should.add(Map.of("term", Map.of("title.keyword", Map.of("value", query, "boost", 10))));

        Map<String, Object> bool = new LinkedHashMap<>();
        bool.put("filter", filters);
        bool.put("must", must);
        bool.put("should", should);
        bool.put("minimum_should_match", 0);
        return Map.of("bool", bool);
    }

    private List<Object> baseFilters(String type) {
        List<Object> filters = new ArrayList<>();
        filters.add(Map.of("term", Map.of("deleted", false)));
        if (type != null && !"ALL".equals(type)) {
            filters.add(Map.of("term", Map.of("docType", type)));
        }
        return filters;
    }

    private Map<String, Object> highlightSpec() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("title", Map.of("number_of_fragments", 0));
        fields.put("content", Map.of("fragment_size", 140, "number_of_fragments", 1));
        fields.put("keywords", Map.of("number_of_fragments", 0));
        return Map.of(
                "pre_tags", List.of(HighlightUtils.PRE_TAG),
                "post_tags", List.of(HighlightUtils.POST_TAG),
                "fields", fields
        );
    }

    private Map<String, Object> sourceFilter() {
        return Map.of("excludes", List.of("semanticVector", "suggest", "vectorModel"));
    }

    /* =====================================================================
     * 响应解析
     * ===================================================================== */

    private SearchPage parsePage(JsonNode response, int page, int size, String mode,
                                 String correctedQuery, boolean typo, boolean highlight) {
        List<SearchHit> items = parseHits(response, highlight);
        String nextCursor = null;
        JsonNode hits = response.path("hits").path("hits");
        if (!hits.isEmpty()) {
            JsonNode sort = hits.get(hits.size() - 1).path("sort");
            if (sort.isArray() && !sort.isEmpty()) {
                nextCursor = encodeCursor(sort);
            }
        }
        return SearchPage.builder()
                .total(response.path("hits").path("total").path("value").asLong(0))
                .page(page)
                .size(size)
                .tookMs(response.path("took").asLong(0))
                .mode(mode)
                .correctedQuery(correctedQuery)
                .typoCorrected(typo)
                .items(items)
                .nextCursor(nextCursor)
                .build();
    }

    private List<SearchHit> parseHits(JsonNode response, boolean highlight) {
        List<SearchHit> result = new ArrayList<>();
        for (JsonNode hit : response.path("hits").path("hits")) {
            SearchDocument doc;
            try {
                doc = objectMapper.convertValue(hit.path("_source"), SearchDocument.class);
            } catch (Exception e) {
                doc = SearchDocument.builder().build();
            }
            Map<String, List<String>> highlights = parseHighlights(hit.path("highlight"));
            String plainTitle = doc.getTitle() == null ? "" : doc.getTitle();
            String plainContent = doc.getContent() == null ? "" : doc.getContent();
            Long businessId = doc.getBusinessId() != null ? doc.getBusinessId() : doc.getSeq();
            SearchHit.SearchHitBuilder builder = SearchHit.builder()
                    .id(doc.getId() != null ? doc.getId() : hit.path("_id").asText(null))
                    .docType(doc.getDocType())
                    .businessId(businessId)
                    .seq(doc.getSeq())
                    .title(plainTitle)
                    .titleHtml(highlight && highlights.containsKey("title")
                            ? highlights.get("title").get(0)
                            : HtmlUtils.htmlEscape(plainTitle))
                    .content(truncate(plainContent, 220))
                    .contentHtml(highlight && highlights.containsKey("content")
                            ? highlights.get("content").get(0)
                            : HtmlUtils.htmlEscape(truncate(plainContent, 220)))
                    .keywords(doc.getKeywords())
                    .category(doc.getCategory())
                    .status(doc.getStatus())
                    .building(doc.getBuilding())
                    .room(doc.getRoom())
                    .orderNo(doc.getOrderNo())
                    .createdAt(doc.getCreatedAt())
                    .score(hit.path("_score").asDouble(0))
                    .highlights(highlights)
                    .route(routeOf(doc));
            result.add(builder.build());
        }
        return result;
    }

    private Map<String, List<String>> parseHighlights(JsonNode highlightNode) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (highlightNode == null || !highlightNode.isObject()) {
            return result;
        }
        highlightNode.fields().forEachRemaining(entry -> {
            List<String> fragments = new ArrayList<>();
            for (JsonNode fragment : entry.getValue()) {
                fragments.add(HighlightUtils.toSafeHtml(fragment.asText()));
            }
            result.put(entry.getKey(), fragments);
        });
        return result;
    }

    private String routeOf(SearchDocument doc) {
        if ("ORDER".equals(doc.getDocType()) && doc.getBusinessId() != null) {
            return "/orders?orderId=" + doc.getBusinessId();
        }
        if ("KNOWLEDGE".equals(doc.getDocType()) && doc.getBusinessId() != null) {
            return "/diagnosis?knowledgeId=" + doc.getBusinessId();
        }
        return null;
    }

    /* =====================================================================
     * 游标 / PIT / 小工具
     * ===================================================================== */

    private String encodeCursor(JsonNode sortValues) {
        try {
            String json = objectMapper.writeValueAsString(sortValues);
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(json.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private List<Object> decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return List.of();
        }
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(cursor);
            JsonNode node = objectMapper.readTree(bytes);
            return objectMapper.convertValue(node, List.class);
        } catch (Exception e) {
            log.debug("非法搜索游标，忽略：{}", e.getMessage());
            return List.of();
        }
    }

    private String openPit() {
        try {
            JsonNode response = esClient.post("/" + properties.getBenchIndex() + "/_pit",
                    Map.of("keep_alive", "2m"), null);
            return response.path("id").asText(null);
        } catch (Exception e) {
            log.debug("创建 PIT 失败，本次不使用快照：{}", e.getMessage());
            return null;
        }
    }

    private void closePit(String pitId) {
        try {
            esClient.delete("/_pit", Map.of("id", pitId));
        } catch (Exception ignored) {
            // 快照过期会自动清理，这里不打断主流程。
        }
    }

    private String searchEndpoint(String pitId) {
        return pitId != null && !pitId.isBlank()
                ? "/_search"
                : "/" + properties.getIndex() + "/_search";
    }

    private String normalizeDocType(String docType) {
        String value = docType == null ? "ALL" : docType.trim().toUpperCase(Locale.ROOT);
        return DOC_TYPES.contains(value) ? value : "ALL";
    }

    private String normalizeMode(String mode) {
        String value = mode == null ? "FULLTEXT" : mode.trim().toUpperCase(Locale.ROOT);
        return MODES.contains(value) ? value : "FULLTEXT";
    }

    private SearchPage emptyPage(int page, int size, String note) {
        return SearchPage.builder()
                .total(0).page(page).size(size).tookMs(0)
                .mode("FULLTEXT").correctedQuery("").typoCorrected(false)
                .items(List.of()).note(note).build();
    }

    private void addSuggest(List<SuggestItem> result, String text, String type,
                            String docType, long businessId, double score) {
        if (text == null || text.isBlank()) {
            return;
        }
        boolean exists = result.stream().anyMatch(item -> text.equals(item.getText()));
        if (!exists) {
            result.add(SuggestItem.builder()
                    .text(text)
                    .type(type)
                    .docType(docType)
                    .businessId(businessId == 0 ? null : businessId)
                    .score(score)
                    .build());
        }
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        String clean = text.replace('\n', ' ').replace('\r', ' ').trim();
        return clean.length() <= max ? clean : clean.substring(0, max) + "…";
    }
}
