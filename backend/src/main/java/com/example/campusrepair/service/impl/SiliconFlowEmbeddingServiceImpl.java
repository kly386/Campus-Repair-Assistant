package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.SiliconFlowEmbeddingProperties;
import com.example.campusrepair.entity.AiUsageLog;
import com.example.campusrepair.repository.AiUsageLogRepository;
import com.example.campusrepair.service.EmbeddingService;
import com.example.campusrepair.security.SafeUrlValidator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * SiliconFlow Embedding 实现（OpenAI 兼容 /embeddings）。
 *
 * <p>带连接/读取超时与有限重试：网络超时、429、部分 5xx 可重试，其余 4xx/协议错误立即失败。
 * 旧接口保持失败返回 empty 的检索降级语义；详细接口返回与输入严格对齐的逐项结果。</p>
 */
@Slf4j
@Service
public class SiliconFlowEmbeddingServiceImpl implements EmbeddingService {

    private static final Set<Integer> RETRYABLE_5XX = Set.of(500, 502, 503, 504);

    private final String apiKey;
    private final String model;
    private final String baseUrl;
    private final SiliconFlowEmbeddingProperties properties;
    private final RestClient restClient;
    private final AiUsageLogRepository usageLogRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    public SiliconFlowEmbeddingServiceImpl(
            @Value("${siliconflow.api-key:}") String apiKey,
            @Value("${siliconflow.embedding.model:BAAI/bge-m3}") String model,
            @Value("${siliconflow.base-url:https://api.siliconflow.cn/v1}") String baseUrl,
            SiliconFlowEmbeddingProperties properties,
            AiUsageLogRepository usageLogRepository) {
        this(apiKey, model, baseUrl, properties, defaultRequestFactory(properties), usageLogRepository);
    }

    /** 兼容旧测试/手工构造的构造器，使用默认超时与重试配置。 */
    public SiliconFlowEmbeddingServiceImpl(String apiKey, String model, String baseUrl,
                                           AiUsageLogRepository usageLogRepository) {
        this(apiKey, model, baseUrl, new SiliconFlowEmbeddingProperties(),
                defaultRequestFactory(new SiliconFlowEmbeddingProperties()), usageLogRepository);
    }

    public SiliconFlowEmbeddingServiceImpl(String apiKey, String model, String baseUrl,
                                           SiliconFlowEmbeddingProperties properties,
                                           ClientHttpRequestFactory requestFactory,
                                           AiUsageLogRepository usageLogRepository) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model;
        this.baseUrl = baseUrl == null ? "" : baseUrl;
        this.properties = properties == null ? new SiliconFlowEmbeddingProperties() : properties;
        this.usageLogRepository = usageLogRepository;
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory == null
                        ? defaultRequestFactory(this.properties) : requestFactory)
                .build();
    }

    private static ClientHttpRequestFactory defaultRequestFactory(SiliconFlowEmbeddingProperties properties) {
        SiliconFlowEmbeddingProperties safe = properties == null
                ? new SiliconFlowEmbeddingProperties() : properties;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.max(1, safe.getConnectTimeoutMs()));
        factory.setReadTimeout(Math.max(1, safe.getReadTimeoutMs()));
        return factory;
    }

    @Override
    public Optional<float[]> embed(String text) {
        ItemResult result = embedDetailed(text);
        return result.success() ? Optional.of(result.vector()) : Optional.empty();
    }

    @Override
    public List<Optional<float[]>> embedBatch(List<String> texts) {
        BatchResult result = embedBatchDetailed(texts);
        List<Optional<float[]>> vectors = new ArrayList<>(result.size());
        for (ItemResult item : result.items()) {
            vectors.add(item.success() ? Optional.of(item.vector()) : Optional.empty());
        }
        return vectors;
    }

    @Override
    public ItemResult embedDetailed(String text) {
        if (text == null || text.isBlank()) {
            return ItemResult.failed(0, Failure.permanent(null, "EMPTY_INPUT", "embedding input is empty"));
        }
        if (apiKey.isEmpty()) {
            return ItemResult.failed(0, Failure.permanent(null, "API_KEY_MISSING", "siliconflow.api-key 未配置"));
        }
        long start = System.currentTimeMillis();
        BatchResult batch = invokeWithRetry(List.of(text));
        ItemResult item = batch.itemAt(0).orElseGet(() -> ItemResult.failed(0,
                Failure.permanent(null, "INVALID_RESPONSE", "embedding response missing item")));
        if (item.success()) {
            logUsage("embedding_single", true, System.currentTimeMillis() - start, null);
        } else {
            Failure failure = item.failure() == null
                    ? Failure.permanent(null, "UNKNOWN", "embedding failed") : item.failure();
            log.warn("向量化失败 caller=embedding_single retryable={} code={} message={}",
                    failure.retryable(), failure.code(), failure.message());
            logUsage("embedding_single", false, System.currentTimeMillis() - start, failure.message());
        }
        return item;
    }

    @Override
    public BatchResult embedBatchDetailed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return BatchResult.empty();
        }
        if (apiKey.isEmpty()) {
            return BatchResult.allFailed(texts.size(),
                    Failure.permanent(null, "API_KEY_MISSING", "siliconflow.api-key 未配置"));
        }
        long start = System.currentTimeMillis();
        BatchResult result = invokeWithRetry(texts);
        if (result.allSuccess()) {
            logUsage("embedding_batch", true, System.currentTimeMillis() - start, null);
        } else {
            log.warn("批量向量化存在失败项 failed={}/{} detail={}",
                    result.failureCount(), result.size(), result.summary());
            logUsage("embedding_batch", false, System.currentTimeMillis() - start, result.summary());
        }
        return result;
    }

    @Override
    public String modelName() {
        return model;
    }

    // -------------------------------------------------------------- HTTP + 重试

    private BatchResult invokeWithRetry(List<String> texts) {
        int maxRetries = Math.max(0, properties.getMaxRetries());
        for (int attempt = 0; ; attempt++) {
            try {
                JsonNode data = callHttp(texts);
                return parseData(texts.size(), data);
            } catch (Exception e) {
                Failure failure = classify(e);
                if (failure.retryable() && attempt < maxRetries) {
                    log.debug("Embedding 第 {} 次请求失败，准备重试: code={} message={}",
                            attempt + 1, failure.code(), failure.message());
                    if (!sleepBackoff(attempt)) {
                        return BatchResult.allFailed(texts.size(),
                                Failure.permanent(null, "INTERRUPTED", "embedding retry interrupted"));
                    }
                    continue;
                }
                return BatchResult.allFailed(texts.size(), failure);
            }
        }
    }

    private JsonNode callHttp(List<String> texts) throws Exception {
        String endpoint = SafeUrlValidator.validateConfiguredEndpoint(baseUrl + "/embeddings").toString();
        String body = restClient.post()
                .uri(endpoint)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("model", model, "input", texts))
                .retrieve()
                .body(String.class);
        if (body == null || body.isBlank()) {
            throw new ProtocolException("embedding response body is empty");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (JsonProcessingException e) {
            throw new ProtocolException("embedding response is not valid JSON");
        }
        JsonNode data = root.path("data");
        if (!data.isArray() || data.isEmpty()) {
            throw new ProtocolException("embedding response data invalid");
        }
        return data;
    }

    /**
     * 按响应中的 index 字段把向量放回输入下标；缺失/重复/非法项逐项记失败，绝不错位。
     */
    private BatchResult parseData(int inputCount, JsonNode data) {
        List<ItemResult> items = new ArrayList<>(inputCount);
        for (int i = 0; i < inputCount; i++) {
            items.add(null);
        }
        Set<Integer> seen = new HashSet<>();
        for (JsonNode node : data) {
            JsonNode indexNode = node.path("index");
            if (!indexNode.isIntegralNumber()) {
                continue;
            }
            int index = indexNode.asInt();
            if (index < 0 || index >= inputCount || !seen.add(index)) {
                continue;
            }
            float[] vector = parseVector(node);
            if (vector != null) {
                items.set(index, ItemResult.ok(index, vector));
            }
        }
        for (int i = 0; i < inputCount; i++) {
            if (items.get(i) == null) {
                items.set(i, ItemResult.failed(i, Failure.permanent(null, "MISSING_ITEM",
                        "embedding response missing item at index " + i)));
            }
        }
        return new BatchResult(items);
    }

    private float[] parseVector(JsonNode item) {
        JsonNode vectorNode = item.path("embedding");
        if (!vectorNode.isArray() || vectorNode.isEmpty()) {
            return null;
        }
        float[] vector = new float[vectorNode.size()];
        for (int i = 0; i < vector.length; i++) {
            JsonNode value = vectorNode.get(i);
            if (!value.isNumber() || !Double.isFinite(value.asDouble())) {
                return null;
            }
            vector[i] = (float) value.asDouble();
        }
        return vector;
    }

    private Failure classify(Exception e) {
        RestClientResponseException responseException = findCause(e, RestClientResponseException.class);
        if (responseException != null) {
            int status = responseException.getStatusCode().value();
            String message = "HTTP " + status + " " + safeMessage(responseException.getMessage());
            boolean retryable = status == 429 || status == 408 || RETRYABLE_5XX.contains(status);
            return failure(retryable, status, "HTTP_" + status, message);
        }
        ProtocolException protocolException = findCause(e, ProtocolException.class);
        if (protocolException != null) {
            return Failure.permanent(null, "INVALID_RESPONSE", safeMessage(protocolException.getMessage()));
        }
        SocketTimeoutException socketTimeout = findCause(e, SocketTimeoutException.class);
        if (socketTimeout != null) {
            String message = safeMessage(socketTimeout.getMessage());
            boolean connectTimeout = message.toLowerCase(Locale.ROOT).contains("connect");
            return Failure.retryable(null,
                    connectTimeout ? "CONNECT_TIMEOUT" : "READ_TIMEOUT", message);
        }
        ConnectException connectException = findCause(e, ConnectException.class);
        if (connectException != null) {
            return Failure.retryable(null, "CONNECT_ERROR", safeMessage(connectException.getMessage()));
        }
        IOException ioException = findCause(e, IOException.class);
        if (ioException != null) {
            return Failure.retryable(null, "NETWORK_ERROR", safeMessage(ioException.getMessage()));
        }
        return Failure.permanent(null, "UNKNOWN_ERROR", safeMessage(e.getMessage()));
    }

    private <T extends Throwable> T findCause(Throwable throwable, Class<T> type) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth++ < 16) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            Throwable next = current.getCause();
            if (next == current) {
                break;
            }
            current = next;
        }
        return null;
    }

    private Failure failure(boolean retryable, Integer status, String code, String message) {
        return retryable
                ? Failure.retryable(status, code, message)
                : Failure.permanent(status, code, message);
    }

    private String safeMessage(String message) {
        return message == null ? "no message" : message;
    }

    /**
     * 指数退避 + 上限；返回 false 表示线程被中断。
     */
    private boolean sleepBackoff(int attempt) {
        long initial = Math.max(0L, properties.getInitialBackoffMs());
        long max = Math.max(initial, properties.getMaxBackoffMs());
        long delay = initial;
        for (int i = 0; i < attempt && delay < max; i++) {
            delay = delay > max / 2 ? max : delay * 2;
        }
        delay = Math.min(delay, max);
        if (delay <= 0) {
            return true;
        }
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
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

    private static final class ProtocolException extends RuntimeException {
        ProtocolException(String message) {
            super(message);
        }
    }
}
