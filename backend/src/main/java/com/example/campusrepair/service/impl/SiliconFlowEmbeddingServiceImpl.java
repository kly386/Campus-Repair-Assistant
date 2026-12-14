package com.example.campusrepair.service.impl;

import com.example.campusrepair.entity.AiUsageLog;
import com.example.campusrepair.repository.AiUsageLogRepository;
import com.example.campusrepair.service.EmbeddingService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * SiliconFlow Embedding 实现（OpenAI 兼容 /embeddings）。
 * 失败时返回 empty，由上层降级为 LIKE/关键词检索。
 */
@Slf4j
@Service
public class SiliconFlowEmbeddingServiceImpl implements EmbeddingService {

    private final String apiKey;
    private final String model;
    private final String baseUrl;
    private final RestClient restClient;
    private final AiUsageLogRepository usageLogRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public SiliconFlowEmbeddingServiceImpl(
            @Value("${siliconflow.api-key:}") String apiKey,
            @Value("${siliconflow.embedding.model:BAAI/bge-m3}") String model,
            @Value("${siliconflow.base-url:https://api.siliconflow.cn/v1}") String baseUrl,
            AiUsageLogRepository usageLogRepository) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model;
        this.baseUrl = baseUrl;
        this.usageLogRepository = usageLogRepository;
        this.restClient = RestClient.create();
    }

    @Override
    public Optional<float[]> embed(String text) {
        if (apiKey.isEmpty() || text == null || text.isBlank()) {
            return Optional.empty();
        }
        long start = System.currentTimeMillis();
        try {
            JsonNode data = call(List.of(text));
            logUsage("embedding_single", true, System.currentTimeMillis() - start, null);
            return parse(data.path(0));
        } catch (Exception e) {
            log.warn("向量化失败，本次降级为关键词检索: {}", e.getMessage());
            logUsage("embedding_single", false, System.currentTimeMillis() - start, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public List<Optional<float[]>> embedBatch(List<String> texts) {
        if (apiKey.isEmpty() || texts == null || texts.isEmpty()) {
            return texts == null ? List.of() : texts.stream().map(t -> Optional.<float[]>empty()).toList();
        }
        long start = System.currentTimeMillis();
        try {
            JsonNode data = call(texts);
            List<Optional<float[]>> result = new ArrayList<>();
            for (int i = 0; i < texts.size(); i++) {
                result.add(i < data.size() ? parse(data.path(i)) : Optional.empty());
            }
            logUsage("embedding_batch", true, System.currentTimeMillis() - start, null);
            return result;
        } catch (Exception e) {
            log.warn("批量向量化失败，本次全部降级为关键词检索: {}", e.getMessage());
            logUsage("embedding_batch", false, System.currentTimeMillis() - start, e.getMessage());
            return texts.stream().map(t -> Optional.<float[]>empty()).toList();
        }
    }

    @Override
    public String modelName() {
        return model;
    }

    /** 调 /embeddings，返回 data 数组节点；bge-m3 不传 dimensions。 */
    private JsonNode call(List<String> texts) throws Exception {
        String body = restClient.post()
                .uri(baseUrl + "/embeddings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("model", model, "input", texts))
                .retrieve()
                .body(String.class);
        JsonNode root = objectMapper.readTree(body);
        JsonNode data = root.path("data");
        if (!data.isArray() || data.isEmpty()) {
            throw new IllegalStateException("embedding response invalid: " + body);
        }
        return data;
    }

    /** 从 data[i] 取 embedding 数组转 float[] */
    private Optional<float[]> parse(JsonNode item) {
        JsonNode vectorNode = item.path("embedding");
        if (!vectorNode.isArray() || vectorNode.isEmpty()) {
            return Optional.empty();
        }
        float[] vector = new float[vectorNode.size()];
        for (int i = 0; i < vector.length; i++) {
            vector[i] = (float) vectorNode.get(i).asDouble();
        }
        return Optional.of(vector);
    }

    private void logUsage(String caller, boolean success, long costMillis, String error) {
        try {
            AiUsageLog row = new AiUsageLog();
            row.setCaller(caller == null ? "unknown" : caller);
            row.setModel(model);
            row.setIsMock(false);
            row.setSuccess(success);
            row.setPromptTokens(0);
            row.setCompletionTokens(0);
            row.setCostMs((int) Math.min(Math.max(costMillis, 0), Integer.MAX_VALUE));
            row.setErrorMessage(error == null ? null : (error.length() > 500 ? error.substring(0, 500) : error));
            row.setGmtCreate(LocalDateTime.now());
            usageLogRepository.save(row);
        } catch (Exception e) {
            log.warn("AI 用量落库失败（不影响主流程）: {}", e.getMessage());
        }
    }
}
