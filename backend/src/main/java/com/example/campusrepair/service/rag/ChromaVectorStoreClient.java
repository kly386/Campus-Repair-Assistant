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

/** 是否启用知识库向量通道（CHROMA_ENABLED 配置）。 */
    public boolean enabled() {
        return properties.isEnabled();
    }

/** 探活 Chroma /api/v1/heartbeat，异常统一返回 false。 */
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

/** 确保知识库集合存在且配置正确（cosine、维度一致），失败标记不可用并返回 false。 */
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

/** 创建知识库集合（cosine）；404/InvalidCollection 时建，409 冲突回查，失败标不可用。 */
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

/** 集合 metadata 是否声明 hnsw:space=cosine（距离语义与相似度换算依赖它）。 */
    private boolean isCosineCollection(Map<String, Object> collection) {
        Object metadataObject = collection == null ? null : collection.get("metadata");
        if (!(metadataObject instanceof Map<?, ?> metadata)) return false;
        return "cosine".equalsIgnoreCase(String.valueOf(metadata.get("hnsw:space")));
    }

/** 校验集合 id/cosine/维度后缓存 collectionReady，不满足时标记不可用并记录 lastError。 */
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

/** 统一不可用处理：清空集合缓存、记录 lastError 并返回 false。 */
    private boolean unavailable(String message) {
        collectionReady = false;
        collectionId = null;
        collectionDimension = null;
        lastError = message;
        log.warn("Chroma collection unavailable: {}", message);
        return false;
    }

/** 校验向量维度与配置/集合维度一致，不一致时记录 lastError 返回 false。 */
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

/** 返回 Chroma 配置与就绪状态快照（管理端 RAG 状态展示用）。 */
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

/** float[] 转 List<Float> 供 JSON 请求体使用。 */
    private java.util.List<Float> toList(float[] arr) {
        java.util.List<Float> list = new java.util.ArrayList<>(arr.length);
        for (float v : arr) list.add(v);
        return list;
    }

/** 按配置超时构建 RestTemplate。 */
    private RestTemplate restTemplate() {
        return restTemplateBuilder
                .setConnectTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                .setReadTimeout(Duration.ofMillis(properties.getTimeoutMs()))
                .build();
    }

/** 配置地址去掉末尾斜杠。 */
    private String baseUrl() {
        String base = properties.getBaseUrl();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

/** 按 URL 编码后的集合名拼接集合路由。 */
    private String collectionUrl() {
        String collection = UriUtils.encodePathSegment(properties.getCollection(), StandardCharsets.UTF_8);
        return baseUrl() + "/api/v1/collections/" + collection;
    }

/** 按集合 UUID 拼资源路由，集合未就绪抛错。 */
    private String collectionResourceUrl() {
        if (!collectionReady || collectionId == null) {
            throw new IllegalStateException("Chroma collection is not ready");
        }
        return baseUrl() + "/api/v1/collections/" + collectionId;
    }

/** 解析 Chroma 查询响应：ids -> knowledgeId，distance -> score=1-distance 并夹到 [-1,1]。 */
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

/** 解析向量 ID（去掉 kb: 前缀）为知识库主键，非法返回 null。 */
    private Long parseKnowledgeId(String idStr) {
        if (idStr == null) return null;
        String s = idStr.trim();
        if (s.startsWith("kb:")) s = s.substring(3);
        try { return Long.parseLong(s); } catch (Exception e) { return null; }
    }

}
