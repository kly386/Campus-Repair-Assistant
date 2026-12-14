package com.example.campusrepair.service.rag;

import com.example.campusrepair.config.ChromaProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Chroma 向量库适配器（可选）。应用默认关闭；不可用时调用方应降级。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChromaVectorStoreClient implements VectorStoreClient {
    private final ChromaProperties properties;
    private final RestTemplateBuilder restTemplateBuilder;
    private volatile boolean collectionReady;
    private volatile String collectionId;
    private volatile Integer collectionDimension;
    private volatile String lastError;

    public boolean enabled() {
        return properties.isEnabled();
    }

    public boolean healthy() {
        if (!enabled()) return false;
        try {
            RestTemplate rt = restTemplateBuilder
                    .setConnectTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .setReadTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                    .build();
            String base = properties.getBaseUrl();
            if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            ResponseEntity<String> resp = rt.getForEntity(base + "/api/v1/heartbeat", String.class);
            return resp.getStatusCode().is2xxSuccessful();
        } catch (Exception e) {
            log.warn("Chroma health check failed: {}", e.getMessage());
            return false;
        }
    }

    public boolean ensureCollection() {
        if (!enabled()) return false;
        RestTemplate rt = restTemplate();
        String url = collectionUrl();
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> collection = rt.getForObject(url, Map.class);
            return setCollectionReady(collection);
        } catch (HttpClientErrorException.NotFound e) {
            return createCollection(rt, url);
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().value() == 400
                    && e.getResponseBodyAsString().contains("InvalidCollection")) {
                return createCollection(rt, url);
            }
            return unavailable("collection 检查失败: " + e.getMessage());
        } catch (Exception e) {
            return unavailable("collection 检查失败: " + e.getMessage());
        }
    }

    private boolean createCollection(RestTemplate rt, String collectionUrl) {
        Map<String, Object> body = Map.of(
                "name", properties.getCollection(),
                "metadata", Map.of("hnsw:space", "cosine"));
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> created = rt.postForObject(
                    baseUrl() + "/api/v1/collections", body, Map.class);
            return setCollectionReady(created);
        } catch (HttpClientErrorException.Conflict alreadyExists) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> existing = rt.getForObject(collectionUrl, Map.class);
                return setCollectionReady(existing);
            } catch (Exception lookupError) {
                return unavailable("集合创建冲突后重新查询失败: " + lookupError.getMessage());
            }
        } catch (Exception createError) {
            return unavailable("集合初始化失败: " + createError.getMessage());
        }
    }

    private boolean isCosineCollection(Map<String, Object> collection) {
        Object metadataObject = collection == null ? null : collection.get("metadata");
        if (!(metadataObject instanceof Map<?, ?> metadata)) return false;
        return "cosine".equalsIgnoreCase(String.valueOf(metadata.get("hnsw:space")));
    }

    private boolean setCollectionReady(Map<String, Object> collection) {
        Object id = collection == null ? null : collection.get("id");
        collectionId = id == null ? null : String.valueOf(id);
        if (collectionId == null) {
            return unavailable("集合响应缺少 id");
        }
        if (!isCosineCollection(collection)) {
            collectionReady = false;
            collectionId = null;
            collectionDimension = null;
            lastError = "集合必须使用 cosine 距离";
            log.warn("Configured Chroma collection must use cosine distance: {}",
                    properties.getCollection());
            return false;
        }
        Object dimensionValue = collection.get("dimension");
        Integer actualDimension = dimensionValue instanceof Number number
                ? number.intValue() : null;
        int expectedDimension = properties.getDimension();
        if (actualDimension != null && actualDimension > 0 && expectedDimension > 0
                && actualDimension != expectedDimension) {
            collectionReady = false;
            collectionId = null;
            collectionDimension = actualDimension;
            lastError = "集合维度 " + actualDimension + " 与配置 " + expectedDimension
                    + " 不一致，请删除或迁移该集合";
            log.warn("Chroma collection dimension mismatch: collection={} actual={} expected={}",
                    properties.getCollection(), actualDimension, expectedDimension);
            return false;
        }
        collectionDimension = actualDimension;
        collectionReady = true;
        lastError = null;
        return true;
    }

    private boolean unavailable(String message) {
        collectionReady = false;
        collectionId = null;
        collectionDimension = null;
        lastError = message;
        log.warn("Chroma collection unavailable: {}", message);
        return false;
    }

    private boolean validEmbeddingDimension(int actualDimension) {
        int expectedDimension = properties.getDimension();
        if (expectedDimension > 0 && actualDimension != expectedDimension) {
            lastError = "向量维度不匹配：配置 " + expectedDimension + "，实际 " + actualDimension;
            log.warn("Chroma {}: {}", properties.getCollection(), lastError);
            return false;
        }
        Integer collectionDim = collectionDimension;
        if (collectionDim != null && collectionDim > 0 && actualDimension != collectionDim) {
            lastError = "向量维度与集合不一致：集合 " + collectionDim + "，实际 " + actualDimension;
            log.warn("Chroma {}: {}", properties.getCollection(), lastError);
            return false;
        }
        return true;
    }

    public Map<String, Object> describe() {
        Map<String, Object> info = new java.util.LinkedHashMap<>();
        info.put("enabled", enabled());
        info.put("baseUrl", properties.getBaseUrl());
        info.put("collection", properties.getCollection());
        info.put("collectionId", collectionId);
        info.put("collectionReady", collectionReady);
        info.put("configuredDimension", properties.getDimension());
        info.put("collectionDimension", collectionDimension);
        info.put("lastError", lastError);
        return info;
    }

    /**
     * 查询相似文档，返回 knowledgeId -> cosine similarity。失败时返回空列表供调用方回退。
     */
    public List<VectorStoreClient.QueryHit> query(float[] embedding, int topK) {
        if (!enabled() || !collectionReady || embedding == null || embedding.length == 0) {
            return java.util.List.of();
        }
        if (!validEmbeddingDimension(embedding.length)) {
            return java.util.List.of();
        }
        try {
            RestTemplate rt = restTemplate();
            // Chroma v1 uses the collection UUID for query/get/upsert/delete routes.
            String url = collectionResourceUrl() + "/query";
            java.util.Map<String, Object> body = new java.util.HashMap<>();
            body.put("query_embeddings", java.util.List.of(toList(embedding)));
            body.put("n_results", Math.max(1, topK));
            body.put("include", java.util.List.of("metadatas", "distances"));
            @SuppressWarnings("unchecked")
            java.util.Map<String, Object> resp = rt.postForObject(url, body, java.util.Map.class);
            return parseHits(resp);
        } catch (Exception e) {
            log.warn("Chroma query failed, fallback to local: {}", e.getMessage());
            return java.util.List.of();
        }
    }

    public boolean upsert(List<Long> ids, List<float[]> embeddings,
                          List<Map<String, Object>> metadatas, List<String> documents) {
        if (!enabled() || !collectionReady) return false;
        if (ids == null || ids.isEmpty()) return true;
        if (embeddings == null || metadatas == null || documents == null
                || ids.size() != embeddings.size()
                || ids.size() != metadatas.size()
                || ids.size() != documents.size()) {
            throw new IllegalArgumentException("Chroma upsert inputs must have matching sizes");
        }
        for (float[] embedding : embeddings) {
            if (embedding == null || !validEmbeddingDimension(embedding.length)) {
                return false;
            }
        }
        try {
            RestTemplate rt = restTemplate();
            Map<String, Object> body = new java.util.HashMap<>();
            body.put("ids", ids.stream().map(id -> "kb:" + id).toList());
            body.put("embeddings", embeddings.stream().map(this::toList).toList());
            body.put("metadatas", metadatas);
            body.put("documents", documents);
            rt.postForEntity(collectionResourceUrl() + "/upsert", body, String.class);
            return true;
        } catch (Exception e) {
            log.warn("Chroma upsert failed: {}", e.getMessage());
            return false;
        }
    }

    public Optional<Set<String>> existingIds() {
        if (!enabled() || !collectionReady) return Optional.empty();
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
                if (page.size() < limit) break;
                offset += page.size();
            }
            return Optional.of(ids);
        } catch (Exception e) {
            log.warn("Chroma index listing failed: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public boolean deleteIds(Collection<String> ids) {
        if (!enabled() || !collectionReady) return false;
        if (ids == null || ids.isEmpty()) return true;
        try {
            restTemplate().postForEntity(
                    collectionResourceUrl() + "/delete", Map.of("ids", new ArrayList<>(ids)), String.class);
            return true;
        } catch (Exception e) {
            log.warn("Chroma stale-index cleanup failed: {}", e.getMessage());
            return false;
        }
    }

    private java.util.List<Float> toList(float[] arr) {
        java.util.List<Float> list = new java.util.ArrayList<>(arr.length);
        for (float v : arr) list.add(v);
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
        String collection = UriUtils.encodePathSegment(properties.getCollection(), StandardCharsets.UTF_8);
        return baseUrl() + "/api/v1/collections/" + collection;
    }

    private String collectionResourceUrl() {
        if (!collectionReady || collectionId == null) {
            throw new IllegalStateException("Chroma collection is not ready");
        }
        return baseUrl() + "/api/v1/collections/" + collectionId;
    }

    @SuppressWarnings("unchecked")
    private List<VectorStoreClient.QueryHit> parseHits(Map<String, Object> resp) {
        if (resp == null) return java.util.List.of();
        Object idsObj = resp.get("ids");
        Object distancesObj = resp.get("distances");
        if (!(idsObj instanceof java.util.List<?> idsList) || idsList.isEmpty()) return java.util.List.of();
        Object firstIds = idsList.get(0);
        if (!(firstIds instanceof java.util.List<?> ids)) return java.util.List.of();
        java.util.List<?> distances = (distancesObj instanceof java.util.List<?> dl && !dl.isEmpty() && dl.get(0) instanceof java.util.List<?> d0) ? d0 : java.util.List.of();
        List<VectorStoreClient.QueryHit> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            String idStr = String.valueOf(ids.get(i));
            Long kbId = parseKnowledgeId(idStr);
            if (kbId == null) continue;
            double distance = (i < distances.size() && distances.get(i) instanceof Number n)
                    ? n.doubleValue() : 1.0;
            double score = Math.max(-1.0, Math.min(1.0, 1.0 - distance));
            out.add(new VectorStoreClient.QueryHit(kbId, score));
        }
        return out;
    }

    private Long parseKnowledgeId(String idStr) {
        if (idStr == null) return null;
        String s = idStr.trim();
        if (s.startsWith("kb:")) s = s.substring(3);
        try { return Long.parseLong(s); } catch (Exception e) { return null; }
    }

}
