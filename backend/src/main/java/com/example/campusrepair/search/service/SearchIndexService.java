package com.example.campusrepair.search.service;

import com.example.campusrepair.search.client.EsClient;
import com.example.campusrepair.search.config.SearchProperties;
import com.example.campusrepair.search.model.SearchDocument;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * ES 索引生命周期与文档写入。
 *
 * <p>索引设计要点：</p>
 * <ul>
 *   <li>自定义中文分析器：standard + cjk_width + cjk_bigram，解决中文按单字切分后召回差的问题；</li>
 *   <li>title.sayt 使用 search_as_you_type，支撑输入前缀联想；</li>
 *   <li>suggest 使用 completion 字段，支撑下拉联想（带 fuzzy）；</li>
 *   <li>semanticVector 使用 dense_vector(1024, cosine)，支撑 kNN 语义搜索；</li>
 *   <li>max_result_window 调大，用于对比 from 深分页与 search_after 的性能差异。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchIndexService {

    private final EsClient esClient;
    private final SearchProperties properties;
    private final ObjectMapper objectMapper;

    /** 业务索引是否已确认存在；避免 CDC 早于启动初始化写入时被 ES 动态 mapping 自动建索引。 */
    private volatile boolean businessIndexReady = false;

    @PostConstruct
    public void ensureIndexesOnStartup() {
        if (!properties.isEnabled()) {
            log.info("搜索模块已关闭（app.search.enabled=false），跳过索引初始化");
            return;
        }
        try {
            ensureBusinessIndex();
            ensureBenchIndex();
        } catch (Exception e) {
            // ES 没启动不能拖垮主业务；管理端页面会显示不可用，启动后可点“重建索引”。
            log.warn("ES 索引初始化失败（不影响主业务，可稍后重试）：{}", e.getMessage());
        }
    }

    public synchronized void ensureBusinessIndex() {
        if (esClient.exists("/" + properties.getIndex())) {
            businessIndexReady = true;
            return;
        }
        esClient.put("/" + properties.getIndex(), businessMapping());
        businessIndexReady = true;
        log.info("已创建业务搜索索引：{}", properties.getIndex());
    }

    /** 双写/CDC 第一次写入前兜底建索引，避免 ES 用动态 mapping 自动创建错字段。 */
    private void ensureBusinessIndexForWrite() {
        if (businessIndexReady) {
            return;
        }
        synchronized (this) {
            if (!businessIndexReady) {
                ensureBusinessIndex();
            }
        }
    }

    public synchronized void ensureBenchIndex() {
        if (esClient.exists("/" + properties.getBenchIndex())) {
            return;
        }
        esClient.put("/" + properties.getBenchIndex(), benchMapping());
        log.info("已创建深分页压测索引：{}", properties.getBenchIndex());
    }

    public synchronized void recreateBusinessIndex() {
        if (esClient.exists("/" + properties.getIndex())) {
            esClient.delete("/" + properties.getIndex());
        }
        businessIndexReady = false;
        esClient.put("/" + properties.getIndex(), businessMapping());
        businessIndexReady = true;
    }

    public synchronized void recreateBenchIndex() {
        if (esClient.exists("/" + properties.getBenchIndex())) {
            esClient.delete("/" + properties.getBenchIndex());
        }
        esClient.put("/" + properties.getBenchIndex(), benchMapping());
    }

    public void deleteBenchIndex() {
        if (esClient.exists("/" + properties.getBenchIndex())) {
            esClient.delete("/" + properties.getBenchIndex());
        }
    }

    public void indexDocument(SearchDocument document) {
        if (!properties.isEnabled() || document == null || document.getId() == null) {
            return;
        }
        ensureBusinessIndexForWrite();
        esClient.put("/" + properties.getIndex() + "/_doc/" + document.getId(), document);
    }

    public void deleteDocument(String id) {
        if (!properties.isEnabled() || id == null) {
            return;
        }
        try {
            esClient.delete("/" + properties.getIndex() + "/_doc/" + id);
        } catch (Exception e) {
            log.debug("删除 ES 文档失败（可能本来就不存在）：{}", id);
        }
    }

    /** 批量写入，返回写入条数；单批建议 500~2000 条。 */
    public int bulkIndex(List<SearchDocument> documents) {
        if (!properties.isEnabled() || documents == null || documents.isEmpty()) {
            return 0;
        }
        ensureBusinessIndexForWrite();
        StringBuilder ndjson = new StringBuilder(documents.size() * 512);
        for (SearchDocument document : documents) {
            ndjson.append("{\"index\":{\"_index\":\"")
                    .append(properties.getIndex())
                    .append("\",\"_id\":\"")
                    .append(escapeJson(document.getId()))
                    .append("\"}}\n");
            try {
                ndjson.append(objectMapper.writeValueAsString(document)).append('\n');
            } catch (Exception e) {
                throw new IllegalStateException("搜索文档序列化失败", e);
            }
        }
        return bulkRaw(ndjson.toString(), documents.size());
    }

    /**
     * 直接写入已经拼好的 NDJSON（压测数据 1000 万条，逐条转对象太慢）。
     *
     * @param ndjson  _bulk 请求体
     * @param expected 预期写入条数
     * @return 实际提交条数
     */
    public int bulkRaw(String ndjson, int expected) {
        if (!properties.isEnabled() || ndjson == null || ndjson.isBlank()) {
            return 0;
        }
        JsonNode response = esClient.bulk(ndjson);
        if (response.path("errors").asBoolean(false)) {
            JsonNode firstError = response.path("items").path(0).path("index").path("error");
            throw new IllegalStateException("ES 批量写入存在失败项：" + firstError);
        }
        return expected;
    }

    public long count(String index) {
        if (!properties.isEnabled()) {
            return 0;
        }
        JsonNode response = esClient.get("/" + index + "/_count");
        return response.path("count").asLong(0);
    }

    public JsonNode stats(String index) {
        return esClient.get("/" + index + "/_stats/docs,store");
    }

    public void refresh(String index) {
        if (properties.isEnabled()) {
            // _refresh 不能带 body；传 Map.of() 会被 ES 8 判为“不支持带请求体”。
            esClient.post("/" + index + "/_refresh");
        }
    }

    /** 业务索引 mapping：工单与知识库共用。 */
    private Map<String, Object> businessMapping() {
        int dims = properties.getSemantic().getDims();
        return Map.of(
                "settings", Map.of(
                        "number_of_shards", 1,
                        "number_of_replicas", 0,
                        "max_result_window", 20_000_000,
                        "refresh_interval", "1s",
                        "analysis", Map.of(
                                "filter", Map.of(
                                        "edge_filter", Map.of(
                                                "type", "edge_ngram",
                                                "min_gram", 1,
                                                "max_gram", 30
                                        )
                                ),
                                "analyzer", Map.of(
                                        "zh_index", Map.of(
                                                "type", "custom",
                                                "tokenizer", "standard",
                                                "filter", List.of("cjk_width", "lowercase", "cjk_bigram")
                                        ),
                                        "zh_search", Map.of(
                                                "type", "custom",
                                                "tokenizer", "standard",
                                                "filter", List.of("cjk_width", "lowercase", "cjk_bigram")
                                        ),
                                        "completion_analyzer", Map.of(
                                                "type", "custom",
                                                "tokenizer", "keyword",
                                                "filter", List.of("lowercase")
                                        ),
                                        "autocomplete_index", Map.of(
                                                "type", "custom",
                                                "tokenizer", "keyword",
                                                "filter", List.of("lowercase", "edge_filter")
                                        ),
                                        "autocomplete_search", Map.of(
                                                "type", "custom",
                                                "tokenizer", "keyword",
                                                "filter", List.of("lowercase")
                                        )
                                )
                        )
                ),
                "mappings", Map.of(
                        "dynamic", "false",
                        "properties", Map.ofEntries(
                                Map.entry("id", Map.of("type", "keyword")),
                                Map.entry("docType", Map.of("type", "keyword")),
                                Map.entry("businessId", Map.of("type", "long")),
                                Map.entry("seq", Map.of("type", "long")),
                                Map.entry("title", Map.of(
                                        "type", "text",
                                        "analyzer", "zh_index",
                                        "search_analyzer", "zh_search",
                                        "fields", Map.of(
                                                "keyword", Map.of("type", "keyword", "ignore_above", 256),
                                                "sayt", Map.of(
                                                        "type", "search_as_you_type",
                                                        "analyzer", "zh_index",
                                                        "search_analyzer", "zh_search"
                                                ),
                                                "autocomplete", Map.of(
                                                        "type", "text",
                                                        "analyzer", "autocomplete_index",
                                                        "search_analyzer", "autocomplete_search"
                                                )
                                        )
                                )),
                                Map.entry("content", Map.of(
                                        "type", "text",
                                        "analyzer", "zh_index",
                                        "search_analyzer", "zh_search"
                                )),
                                Map.entry("keywords", Map.of(
                                        "type", "text",
                                        "analyzer", "zh_index",
                                        "search_analyzer", "zh_search"
                                )),
                                Map.entry("category", Map.of("type", "keyword")),
                                Map.entry("status", Map.of("type", "keyword")),
                                Map.entry("building", Map.of("type", "keyword")),
                                Map.entry("room", Map.of("type", "keyword")),
                                Map.entry("orderNo", Map.of("type", "keyword")),
                                Map.entry("ownerId", Map.of("type", "long")),
                                Map.entry("createdAt", Map.of(
                                        "type", "date",
                                        "format", "yyyy-MM-dd HH:mm:ss||strict_date_optional_time"
                                )),
                                Map.entry("createdAtMillis", Map.of("type", "long")),
                                Map.entry("semanticVector", Map.of(
                                        "type", "dense_vector",
                                        "dims", dims,
                                        "index", true,
                                        "similarity", "cosine"
                                )),
                                Map.entry("vectorModel", Map.of("type", "keyword")),
                                Map.entry("deleted", Map.of("type", "boolean")),
                                Map.entry("suggest", Map.of(
                                        "type", "completion",
                                        "analyzer", "completion_analyzer",
                                        "search_analyzer", "completion_analyzer",
                                        "preserve_separators", true,
                                        "preserve_position_increments", true,
                                        "max_input_length", 100
                                ))
                        )
                )
        );
    }

    /** 1000 万压测索引：字段尽量少，不写向量，避免磁盘和内存爆炸。 */
    private Map<String, Object> benchMapping() {
        return Map.of(
                "settings", Map.of(
                        "number_of_shards", 2,
                        "number_of_replicas", 0,
                        "max_result_window", 20_000_000,
                        "refresh_interval", "-1",
                        "translog.durability", "async",
                        "translog.sync_interval", "30s",
                        "analysis", Map.of(
                                "analyzer", Map.of(
                                        "zh_index", Map.of(
                                                "type", "custom",
                                                "tokenizer", "standard",
                                                "filter", List.of("cjk_width", "lowercase", "cjk_bigram")
                                        )
                                )
                        )
                ),
                "mappings", Map.of(
                        "dynamic", "false",
                        "properties", Map.of(
                                "seq", Map.of("type", "long"),
                                "docType", Map.of("type", "keyword"),
                                "title", Map.of("type", "text", "analyzer", "zh_index"),
                                "content", Map.of("type", "text", "analyzer", "zh_index")
                        )
                )
        );
    }

    private String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
