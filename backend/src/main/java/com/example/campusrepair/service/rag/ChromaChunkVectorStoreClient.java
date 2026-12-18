package com.example.campusrepair.service.rag;

import com.example.campusrepair.config.ChromaProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Chroma 文档分块向量适配器。
 *
 * <p>使用单独集合（默认 campus_document_chunks），ID 由调用方生成
 * （kbdoc:{chunkId}:{modelVersion}），本类不做前缀改写，保证换模型版本时旧向量可定位清理。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChromaChunkVectorStoreClient implements ChunkVectorStoreClient {

    private static final String ID_PREFIX = "kbdoc:";

    private final ChromaProperties properties;
    private final RestTemplateBuilder restTemplateBuilder;

    private volatile boolean collectionReady;
    private volatile String collectionId;
    private volatile Integer collectionDimension;

    @Override
    public boolean enabled() {
        return properties.isEnabled();
    }

    @Override
    public boolean ensureCollection() {
        if (!enabled()) {
            return false;
        }
        RestTemplate rt = restTemplate();
        String url = collectionUrl();
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> collection = rt.getForObject(url, Map.class);
            return markReady(collection);
        } catch (HttpClientErrorException.NotFound e) {
            return createCollection(rt, url);
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().value() == 400
                    && e.getResponseBodyAsString().contains("InvalidCollection")) {
                return createCollection(rt, url);
            }
            return markUnavailable("分块集合检查失败: " + e.getMessage());
        } catch (Exception e) {
            return markUnavailable("分块集合检查失败: " + e.getMessage());
        }
    }

    private boolean createCollection(RestTemplate rt, String url) {
        Map<String, Object> body = Map.of(
                "name", properties.getDocumentCollection(),
                "metadata", Map.of("hnsw:space", "cosine"));
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> created = rt.postForObject(baseUrl() + "/api/v1/collections", body, Map.class);
            return markReady(created);
        } catch (HttpClientErrorException.Conflict exists) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> existing = rt.getForObject(url, Map.class);
                return markReady(existing);
            } catch (Exception lookupError) {
                return markUnavailable("分块集合冲突后查询失败: " + lookupError.getMessage());
            }
        } catch (Exception e) {
            return markUnavailable("分块集合初始化失败: " + e.getMessage());
        }
    }

    private boolean markReady(Map<String, Object> collection) {
        Object id = collection == null ? null : collection.get("id");
        collectionId = id == null ? null : String.valueOf(id);
        if (collectionId == null) {
            return markUnavailable("分块集合响应缺少 id");
        }
        Object metadataObject = collection.get("metadata");
        boolean cosine = metadataObject instanceof Map<?, ?> metadata
                && "cosine".equalsIgnoreCase(String.valueOf(metadata.get("hnsw:space")));
        if (!cosine) {
            return markUnavailable("分块集合必须使用 cosine 距离");
        }
        Object dimensionValue = collection.get("dimension");
        Integer actualDimension = dimensionValue instanceof Number number ? number.intValue() : null;
        int expected = properties.getDimension();
        if (actualDimension != null && actualDimension > 0 && expected > 0 && actualDimension != expected) {
            return markUnavailable("分块集合维度 " + actualDimension + " 与配置 " + expected + " 不一致");
        }
        collectionDimension = actualDimension;
        collectionReady = true;
        return true;
    }

    private boolean markUnavailable(String message) {
        collectionReady = false;
        collectionId = null;
        collectionDimension = null;
        log.warn("Chroma chunk collection unavailable: {}", message);
        return false;
    }

    @Override
    public boolean upsert(List<String> ids, List<float[]> embeddings,
                          List<Map<String, Object>> metadatas, List<String> documents) {
        if (!enabled() || !collectionReady) {
            return false;
        }
        if (ids == null || ids.isEmpty()) {
            return true;
        }
        if (embeddings == null || metadatas == null || documents == null
                || ids.size() != embeddings.size()
                || ids.size() != metadatas.size()
                || ids.size() != documents.size()) {
            throw new IllegalArgumentException("Chroma chunk upsert 参数长度不一致");
        }
        for (float[] embedding : embeddings) {
            if (!validDimension(embedding)) {
                return false;
            }
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ids", ids);
            body.put("embeddings", embeddings.stream().map(this::toList).toList());
            body.put("metadatas", metadatas);
            body.put("documents", documents);
            restTemplate().postForEntity(collectionResourceUrl() + "/upsert", body, String.class);
            return true;
        } catch (Exception e) {
            log.warn("Chroma chunk upsert failed: {}", e.getMessage());
            return false;
        }
    }

    @Override
    public List<QueryHit> query(float[] embedding, int topK) {
        if (!enabled() || !collectionReady || embedding == null || embedding.length == 0
                || !validDimension(embedding)) {
            return List.of();
        }
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("query_embeddings", List.of(toList(embedding)));
            body.put("n_results", Math.max(1, topK));
            body.put("include", List.of("metadatas", "distances"));
            @SuppressWarnings("unchecked")
            Map<String, Object> resp = restTemplate().postForObject(
                    collectionResourceUrl() + "/query", body, Map.class);
            return parseHits(resp);
        } catch (Exception e) {
            log.warn("Chroma chunk query failed: {}", e.getMessage());
            return List.of();
        }
    }

    @Override
    public Optional<Set<String>> existingIds() {
        if (!enabled() || !collectionReady) {
            return Optional.empty();
        }
        try {
            RestTemplate rt = restTemplate();
            Set<String> ids = new LinkedHashSet<>();
            int offset = 0;
            int limit = 1000;
            while (true) {
                Map<String, Object> body = Map.of("limit", limit, "offset", offset,
                        "include", List.of("metadatas"));
                @SuppressWarnings("unchecked")
                Map<String, Object> response = rt.postForObject(
                        collectionResourceUrl() + "/get", body, Map.class);
                List<?> page = response == null || !(response.get("ids") instanceof List<?> values)
                        ? List.of() : values;
                page.stream().map(String::valueOf).forEach(ids::add);
                if (page.size() < limit) {
                    break;
                }
                offset += page.size();
            }
            return Optional.of(ids);
        } catch (Exception e) {
            log.warn("Chroma chunk id listing failed: {}", e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public boolean deleteIds(Collection<String> ids) {
        if (!enabled() || !collectionReady) {
            return false;
        }
        if (ids == null || ids.isEmpty()) {
            return true;
        }
        try {
            restTemplate().postForEntity(collectionResourceUrl() + "/delete",
                    Map.of("ids", new ArrayList<>(ids)), String.class);
            return true;
        } catch (Exception e) {
            // 清理失败不能影响可见性：检索侧仍以 MySQL 状态为准
            log.warn("Chroma chunk cleanup failed: {}", e.getMessage());
            return false;
        }
    }

    // -------------------------------------------------------------- 内部实现

    private boolean validDimension(float[] embedding) {
        if (embedding == null || embedding.length == 0) {
            return false;
        }
        int expected = properties.getDimension();
        if (expected > 0 && embedding.length != expected) {
            log.warn("分块向量维度不匹配：配置 {} 实际 {}", expected, embedding.length);
            return false;
        }
        Integer collectionDim = collectionDimension;
        return collectionDim == null || collectionDim <= 0 || embedding.length == collectionDim;
    }

    @SuppressWarnings("unchecked")
    private List<QueryHit> parseHits(Map<String, Object> resp) {
        if (resp == null || !(resp.get("ids") instanceof List<?> idsList) || idsList.isEmpty()) {
            return List.of();
        }
        if (!(idsList.get(0) instanceof List<?> ids)) {
            return List.of();
        }
        List<?> distances = resp.get("distances") instanceof List<?> dl
                && !dl.isEmpty() && dl.get(0) instanceof List<?> d0 ? d0 : List.of();
        List<?> metadatas = resp.get("metadatas") instanceof List<?> ml
                && !ml.isEmpty() && ml.get(0) instanceof List<?> m0 ? m0 : List.of();
        List<QueryHit> hits = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            String vectorId = String.valueOf(ids.get(i));
            Long chunkId = parseChunkId(vectorId, i < metadatas.size() ? metadatas.get(i) : null);
            if (chunkId == null) {
                continue;
            }
            double distance = i < distances.size() && distances.get(i) instanceof Number n
                    ? n.doubleValue() : 1.0;
            double score = Math.max(-1.0, Math.min(1.0, 1.0 - distance));
            hits.add(new QueryHit(vectorId, chunkId, score));
        }
        return hits;
    }

    private Long parseChunkId(String vectorId, Object metadata) {
        if (metadata instanceof Map<?, ?> map && map.get("chunkId") instanceof Number number) {
            return number.longValue();
        }
        if (vectorId == null || !vectorId.startsWith(ID_PREFIX)) {
            return null;
        }
        String[] parts = vectorId.split(":");
        if (parts.length < 2) {
            return null;
        }
        try {
            return Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private List<Float> toList(float[] arr) {
        List<Float> list = new ArrayList<>(arr.length);
        for (float v : arr) {
            list.add(v);
        }
        return list;
    }

    private RestTemplate restTemplate() {
        return restTemplateBuilder
                .setConnectTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                .setReadTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                .build();
    }

    private String baseUrl() {
        String base = properties.getBaseUrl();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    private String collectionUrl() {
        String collection = UriUtils.encodePathSegment(properties.getDocumentCollection(), StandardCharsets.UTF_8);
        return baseUrl() + "/api/v1/collections/" + collection;
    }

    private String collectionResourceUrl() {
        if (!collectionReady || collectionId == null) {
            throw new IllegalStateException("Chroma chunk collection is not ready");
        }
        return baseUrl() + "/api/v1/collections/" + collectionId;
    }
}
