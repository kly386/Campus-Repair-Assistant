package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.AiCallerProperties;
import com.example.campusrepair.config.AiProperties;
import com.example.campusrepair.entity.AiUsageLog;
import com.example.campusrepair.repository.AiUsageLogRepository;
import com.example.campusrepair.security.SafeUrlValidator;
import com.example.campusrepair.service.AiClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * OpenAI 兼容 AiClient 实现
 *
 * @Description 支持两种模式：
 *              1) mock：本地确定性结果，便于无密钥答辩/联调；
 *              2) 真实调用：POST {base-url}/chat/completions，按 caller 选择模型/key/超时。
 *              智能报修分为 OCR、视觉事实、结构化三个阶段，均通过本类统一调用并落 ai_usage_log。
 * @Author 伍梦圆
 * @Date 2026-11-17
 * @Version 1.0
 */
@Service
public class OpenAiCompatibleAiClient implements AiClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleAiClient.class);

    private static final String DEFAULT_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1";
    private static final String DEFAULT_MODEL = "qwen-vl-plus";

    private static final int MAX_RATE_LIMIT_RETRIES = 1;
    private static final long DEFAULT_RATE_LIMIT_RETRY_MS = 1500L;
    private static final long MAX_RATE_LIMIT_RETRY_MS = 10000L;

    private final AiProperties properties;
    private final AiCallerProperties callerProperties;
    private final ObjectMapper objectMapper;
    private final RestTemplateBuilder restTemplateBuilder;
    private final AiUsageLogRepository usageLogRepository;

    @Value("${app.ai.base-url:" + DEFAULT_BASE_URL + "}")
    private String baseUrl;

    @Value("${app.ai.api-key:}")
    private String apiKey;

    @Value("${app.ai.model:" + DEFAULT_MODEL + "}")
    private String modelName;

    public OpenAiCompatibleAiClient(AiProperties properties,
                                    AiCallerProperties callerProperties,
                                    ObjectMapper objectMapper,
                                    RestTemplateBuilder restTemplateBuilder,
                                    AiUsageLogRepository usageLogRepository) {
        this.properties = properties;
        this.callerProperties = callerProperties;
        this.objectMapper = objectMapper;
        this.restTemplateBuilder = restTemplateBuilder;
        this.usageLogRepository = usageLogRepository;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        long start = System.currentTimeMillis();
        String caller = request.caller() == null ? "unknown" : request.caller();
        AiCallerProperties.CallerProfile profile = callerProperties.resolve(caller);
        String model = firstNonBlank(request.modelOverride(), profile.getModel(), modelName, properties.getModel(), DEFAULT_MODEL);
        String url = firstNonBlank(profile.getBaseUrl(), baseUrl, DEFAULT_BASE_URL);
        String key = firstNonBlank(profile.getApiKey(), apiKey);
        long timeout = firstPositive(profile.getTimeoutMs(), properties.getTimeoutMs(), 30000L);
        boolean mock = firstBoolean(profile.getMock(), !properties.realReady()) || key == null || key.isBlank();

        try {
            ChatResponse response;
            if (mock) {
                response = mockChat(request, model);
            } else {
                if (key == null || key.isBlank()) {
                    throw new IllegalStateException("AI API Key 未配置，请填写 AI_API_KEY 或对应 caller 的 key");
                }
                response = realChat(request, start, url, key, model, timeout);
            }
            logUsage(caller, response.model(), mock, true, response, start, null);
            return response;
        } catch (Exception e) {
            logUsage(caller, model, mock, false, null, start, e.getMessage());
            if (e instanceof IllegalStateException) {
                throw (IllegalStateException) e;
            }
            throw new IllegalStateException("AI 调用失败: " + shorten(e.getMessage(), 300), e);
        }
    }

    private ChatResponse realChat(ChatRequest request, long start, String url, String apiKey,
                                  String model, long timeout) throws Exception {
        url = SafeUrlValidator.validateConfiguredEndpoint(url).toString();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);

        Map<String, Object> body = new HashMap<>();
        body.put("model", model);
        body.put("temperature", 0.1);
        body.put("max_tokens", 4096);
        body.put("messages", buildMessages(request));

        RestTemplate restTemplate = restTemplateBuilder
                .setConnectTimeout(Duration.ofMillis(timeout))
                .setReadTimeout(Duration.ofMillis(timeout))
                .build();
        for (int attempt = 0; ; attempt++) {
            try {
                ResponseEntity<String> entity = restTemplate.postForEntity(url, new HttpEntity<>(body, headers), String.class);
                if (!entity.getStatusCode().is2xxSuccessful() || entity.getBody() == null) {
                    throw new IllegalStateException("AI HTTP 状态异常: " + entity.getStatusCode());
                }
                JsonNode root = objectMapper.readTree(entity.getBody());
                String content = root.path("choices").path(0).path("message").path("content").asText(null);
                if (content == null || content.isBlank()) {
                    throw new IllegalStateException("AI 返回内容为空");
                }
                JsonNode usage = root.path("usage");
                Integer promptTokens = toInteger(usage.get("prompt_tokens"));
                Integer completionTokens = toInteger(usage.get("completion_tokens"));
                String responseModel = firstNonBlank(root.path("model").asText(null), model);
                return new ChatResponse(content, promptTokens, completionTokens,
                        System.currentTimeMillis() - start, false, responseModel);
            } catch (HttpClientErrorException e) {
                if (e.getStatusCode().value() != 429) {
                    throw e;
                }
                String message = rateLimitMessage(e);
                if (attempt >= MAX_RATE_LIMIT_RETRIES) {
                    throw new IllegalStateException(message, e);
                }
                long delay = retryDelayMs(e);
                log.warn("AI 限流，{}ms 后重试一次（caller={}, model={}）：{}", delay, request.caller(), model, message);
                sleep(delay);
            }
        }
    }

    private long retryDelayMs(HttpClientErrorException e) {
        HttpHeaders headers = e.getResponseHeaders();
        String retryAfter = headers == null ? null : headers.getFirst("Retry-After");
        if (retryAfter != null && !retryAfter.isBlank()) {
            try {
                long seconds = Long.parseLong(retryAfter.trim());
                return Math.min(Math.max(seconds, 1L), MAX_RATE_LIMIT_RETRY_MS / 1000) * 1000L;
            } catch (NumberFormatException ignored) {
                return DEFAULT_RATE_LIMIT_RETRY_MS;
            }
        }
        return DEFAULT_RATE_LIMIT_RETRY_MS;
    }

    private String rateLimitMessage(HttpClientErrorException e) {
        String code = "";
        String providerMessage = "";
        try {
            String body = e.getResponseBodyAsString();
            if (body != null && !body.isBlank()) {
                JsonNode error = objectMapper.readTree(body).path("error");
                code = error.path("code").asText("");
                providerMessage = error.path("message").asText("");
            }
        } catch (Exception ignored) {
            return "AI 服务限流/额度不足，请稍后再试";
        }
        String message = switch (code) {
            case "1113" -> "AI 账户已欠费，请充值后重试";
            case "1302" -> "AI 请求过于频繁，请稍后再试";
            case "1305" -> "AI 服务繁忙，请稍后再试";
            case "1308", "1310" -> "AI 使用额度已达上限，请等待重置后再试";
            case "1311" -> "当前套餐未开放该模型，请更换模型或 Key";
            case "1315" -> "当前 API Key 类型不匹配，请使用标准 API Key";
            default -> "AI 服务限流/额度不足，请稍后再试";
        };
        if (!providerMessage.isBlank() && providerMessage.length() <= 120) {
            message = message + "：" + providerMessage;
        }
        return message;
    }

    private void sleep(long millis) throws InterruptedException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    private List<Map<String, Object>> buildMessages(ChatRequest request) {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(message("system", nullToEmpty(request.systemPrompt())));

        List<Object> userContent = new ArrayList<>();
        String text = nullToEmpty(request.userText());
        if (!text.isBlank()) {
            Map<String, Object> textPart = new HashMap<>();
            textPart.put("type", "text");
            textPart.put("text", text);
            userContent.add(textPart);
        }
        if (request.imageDataUris() != null) {
            for (String uri : request.imageDataUris()) {
                if (uri == null || uri.isBlank()) {
                    continue;
                }
                Map<String, Object> imagePart = new HashMap<>();
                imagePart.put("type", "image_url");
                imagePart.put("image_url", Map.of("url", uri));
                userContent.add(imagePart);
            }
        }
        messages.add(message("user", userContent));
        return messages;
    }

    private Map<String, Object> message(String role, Object content) {
        Map<String, Object> message = new HashMap<>();
        message.put("role", role);
        message.put("content", content);
        return message;
    }

    private ChatResponse mockChat(ChatRequest request, String model) {
        long start = System.currentTimeMillis();
        String caller = request.caller() == null ? "" : request.caller().toLowerCase(Locale.ROOT);
        String content;
        if (caller.contains("ocr")) {
            content = "{\"text\":\"\",\"confidence\":0,\"notes\":[\"OCR 处于模拟模式，未识别到文字\"],\"engine\":\"mock-ocr\",\"mock\":true}";
        } else if (caller.contains("image") || caller.contains("vision")) {
            content = "{\"repairRelated\":true,\"visibleText\":\"\",\"faultEvidence\":\"模拟图片描述：设备外观异常\",\"deviceType\":\"设备\",\"risk\":\"medium\",\"quality\":\"mock\",\"needManualConfirm\":true,\"confidence\":0.35,\"notes\":[\"视觉识别处于模拟模式\"],\"mock\":true}";
        } else {
            content = "{\"category\":\"其他报修\",\"title\":\"设备需要检修\",\"description\":\"模拟模式：根据文字描述生成的报修内容\",\"room\":\"\",\"emergency\":\"normal\",\"appointmentTime\":\"\",\"resolved\":false,\"needConfirm\":true,\"reason\":\"模型处于模拟模式，建议人工确认\"}";
        }
        try {
            Thread.sleep(80L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return new ChatResponse(content, estimateTokens(request.userText()), 120,
                System.currentTimeMillis() - start, true, model);
    }

    private void logUsage(String caller, String model, boolean mock, boolean success,
                          ChatResponse response, long start, String error) {
        try {
            AiUsageLog row = new AiUsageLog();
            row.setCaller(shorten(caller, 50));
            row.setModel(shorten(model == null ? DEFAULT_MODEL : model, 60));
            row.setIsMock(mock);
            row.setSuccess(success);
            row.setPromptTokens(response == null ? null : response.promptTokens());
            row.setCompletionTokens(response == null ? null : response.completionTokens());
            row.setCostMs((int) Math.min(System.currentTimeMillis() - start, Integer.MAX_VALUE));
            row.setErrorMessage(error == null ? null : shorten(error, 500));
            row.setGmtCreate(LocalDateTime.now());
            usageLogRepository.save(row);
        } catch (Exception e) {
            log.warn("AI 用量日志写入失败: {}", e.getMessage());
        }
    }

    private Integer toInteger(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return node.asInt();
    }

    private Integer estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return Math.max(1, text.length() / 2);
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private long firstPositive(Long... values) {
        if (values == null) {
            return 30000L;
        }
        for (Long value : values) {
            if (value != null && value > 0) {
                return value;
            }
        }
        return 30000L;
    }

    private boolean firstBoolean(Boolean... values) {
        if (values == null) {
            return false;
        }
        for (Boolean value : values) {
            if (value != null) {
                return value;
            }
        }
        return false;
    }

    private String shorten(String value, int max) {
        if (value == null) {
            return null;
        }
        String text = value.replace('\n', ' ').replace('\r', ' ');
        return text.length() <= max ? text : text.substring(0, max);
    }
}
