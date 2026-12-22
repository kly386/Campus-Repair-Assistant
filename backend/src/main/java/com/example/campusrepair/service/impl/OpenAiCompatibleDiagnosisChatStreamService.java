package com.example.campusrepair.service.impl;

import com.example.campusrepair.entity.AiUsageLog;
import com.example.campusrepair.repository.AiUsageLogRepository;
import com.example.campusrepair.service.AbortException;
import com.example.campusrepair.service.DiagnosisChatStreamService;
import com.example.campusrepair.security.SafeUrlValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 自助诊断流式对话实现（OpenAI 兼容 /chat/completions，Java 原生 HttpClient 读 SSE）
 *
 * @Description stream=true 逐行读 "data: {...}"，从 choices[0].delta.content 取增量。
 *              读每一行前与回调前都检查 aborted：命中即抛 AbortException，
 *              try-with-resources 关闭 InputStream 从而断开上游 SSE、立即停止扣费。
 *              对限流（HTTP 429 / code 1305）和连接超时做 2 次退避重试；
 *              其它失败直接向上抛，由引擎降级为知识库原文。已吐过 token 的流不重试。
 *
 * <p>链路位置：DiagnosisEngine（SSE /session/stream 与 /ws/diagnosis 两条入口共用）→
 *              DiagnosisChatStreamService 接口 → 本实现 → 上游 OpenAI 兼容模型；
 *              全仓库仅 DiagnosisEngine 调用本类，ai_conversation 聊天走 AiClient 非流式调用，不经此处。
 * @Author 闵娟
 * @Date 2026-11-24
 * @Version 1.1
 */
@Slf4j
@Service
public class OpenAiCompatibleDiagnosisChatStreamService implements DiagnosisChatStreamService {

    /** 限流最多重试 2 次（共 3 次请求） */
    private static final int MAX_RETRIES = 2;
    /** 退避间隔：1s、2s */
    private static final long[] RETRY_DELAYS_MS = {1000L, 2000L};

    private final String provider;
    private final String apiKey;
    private final String model;
    private final String baseUrl;
    private final AiUsageLogRepository usageLogRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient;

    /**
     * Spring 注入构造器：按 app.ai.router.chat-provider（zhipu/deepseek）挑选一套
     * key/model/base-url 配置，连接超时 5 秒；未配置的提供商走默认值。
     */
    @Autowired
    public OpenAiCompatibleDiagnosisChatStreamService(
            @Value("${app.ai.router.chat-provider:zhipu}") String provider,
            @Value("${zhipu.api-key:}") String zhipuApiKey,
            @Value("${zhipu.chat.model:glm-4-flashx-250414}") String zhipuModel,
            @Value("${zhipu.base-url:https://open.bigmodel.cn/api/paas/v4}") String zhipuBaseUrl,
            @Value("${deepseek.api-key:}") String deepSeekApiKey,
            @Value("${deepseek.chat.model:deepseek-flash}") String deepSeekModel,
            @Value("${deepseek.base-url:https://api.deepseek.com}") String deepSeekBaseUrl,
            AiUsageLogRepository usageLogRepository) {
        this(provider, zhipuApiKey, zhipuModel, zhipuBaseUrl, deepSeekApiKey, deepSeekModel,
                deepSeekBaseUrl, usageLogRepository, HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(5))
                        .build());
    }

/** 可注入 HttpClient 的构造器（测试/内部用）：按 provider 选择对应 key/model/baseUrl，未知 provider 直接抛错。 */
    OpenAiCompatibleDiagnosisChatStreamService(
            String provider, String zhipuApiKey, String zhipuModel, String zhipuBaseUrl,
            String deepSeekApiKey, String deepSeekModel, String deepSeekBaseUrl,
            AiUsageLogRepository usageLogRepository, HttpClient httpClient) {
        this.provider = provider == null ? "zhipu" : provider.trim().toLowerCase(Locale.ROOT);
        switch (this.provider) {
            case "zhipu" -> {
                this.apiKey = zhipuApiKey == null ? "" : zhipuApiKey.trim();
                this.model = zhipuModel;
                this.baseUrl = normalizeBaseUrl(zhipuBaseUrl);
            }
            case "deepseek" -> {
                this.apiKey = deepSeekApiKey == null ? "" : deepSeekApiKey.trim();
                this.model = deepSeekModel;
                this.baseUrl = normalizeBaseUrl(deepSeekBaseUrl);
            }
            default -> throw new IllegalArgumentException(
                    "Unsupported AI_CHAT_PROVIDER: " + this.provider);
        }
        this.usageLogRepository = usageLogRepository;
        this.httpClient = httpClient;
        log.info("自助诊断聊天提供商已配置：{}，模型：{}", providerDisplayName(), model);
    }

    /**
     * 流式对话一次：组装 stream=true 请求体，端点经 SafeUrlValidator 校验后发起 POST，
     * 按 1s/2s 退避最多重试 2 次（仅限流与连接超时可重试，且必须一个 token 都没吐过）。
     *
     * <p>异常语义：AbortException = 用户中止（直接上抛，不再重试）；
     * RateLimitException / HttpConnectTimeoutException = 重试耗尽后上抛；
     * 其余异常记 usage 日志后原样上抛，由 DiagnosisEngine 降级为知识库原文。
     * 每次尝试成功/失败/中止都会写一条 ai_usage_log（caller=diagnosis_chat_stream）。
     */
    @Override
    public void streamChat(String systemPrompt, String userPrompt,
                           Consumer<String> onToken, BooleanSupplier aborted) throws Exception {
        if (apiKey.isEmpty()) {
            throw new IllegalStateException(providerDisplayName() + " API key 未配置");
        }
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("model", model);
        requestBody.put("stream", true);
        requestBody.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)));
        if ("deepseek".equals(provider)) {
            // DeepSeek 默认开启思考模式，显式关闭以降低首字延迟与 token 消耗
            requestBody.put("thinking", Map.of("type", "disabled"));
        }
        String body = objectMapper.writeValueAsString(requestBody);

        URI endpoint = SafeUrlValidator.validateConfiguredEndpoint(baseUrl + "/chat/completions");
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .timeout(Duration.ofSeconds(90))
                .build();

        long start = System.currentTimeMillis();
        try {
            for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
                boolean[] emitted = {false}; // 是否已向下游吐过 token：吐过就不再重试，避免回答出现半截重复
                Consumer<String> guarded = token -> {
                    emitted[0] = true;
                    onToken.accept(token);
                };
                try {
                    streamOnce(request, guarded, aborted);
                    logUsage("diagnosis_chat_stream", true, System.currentTimeMillis() - start, null, false);
                    return;
                } catch (AbortException e) {
                    logUsage("diagnosis_chat_stream", false, System.currentTimeMillis() - start, "ABORTED", false);
                    throw e;
                } catch (RateLimitException e) {
                    if (emitted[0] || attempt == MAX_RETRIES) {
                        logUsage("diagnosis_chat_stream", false, System.currentTimeMillis() - start, e.getMessage(), false);
                        throw e;
                    }
                    long delay = RETRY_DELAYS_MS[attempt];
                    log.warn("{} 对话限流，{}ms 后重试（{}/{}）：{}",
                            providerDisplayName(), delay, attempt + 1, MAX_RETRIES, e.getMessage());
                    backoffAndCheckAbort(delay, aborted);
                } catch (HttpConnectTimeoutException e) {
                    if (emitted[0] || attempt == MAX_RETRIES) {
                        logUsage("diagnosis_chat_stream", false, System.currentTimeMillis() - start, e.getMessage(), false);
                        throw e;
                    }
                    long delay = RETRY_DELAYS_MS[attempt];
                    log.warn("{} 对话连接超时，{}ms 后重试（{}/{}）：{}",
                            providerDisplayName(), delay, attempt + 1, MAX_RETRIES, e.getMessage());
                    backoffAndCheckAbort(delay, aborted);
                }
            }
        } catch (AbortException | RateLimitException | HttpConnectTimeoutException e) {
            throw e;
        } catch (Exception e) {
            logUsage("diagnosis_chat_stream", false, System.currentTimeMillis() - start, e.getMessage(), false);
            throw e;
        }
    }

    /**
     * 单次请求：非 200 先读错误体（429 或含 1305 判定为限流），成功则逐行读 SSE，
     * 从 choices[0].delta.content 取增量交给 onToken。
     *
     * <p>读每行前、吐每个 token 前都检查 aborted，命中立即抛 AbortException，
     * try-with-resources 关闭 InputStream 从而断开上游连接、停止扣费。
     */
    private void streamOnce(HttpRequest request, Consumer<String> onToken,
                            BooleanSupplier aborted) throws Exception {
        HttpResponse<InputStream> response = httpClient.send(request,
                HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            String err;
            try (InputStream errStream = response.body()) {
                err = new String(errStream.readAllBytes(), StandardCharsets.UTF_8);
            }
            String snippet = err.length() > 500 ? err.substring(0, 500) : err;
            if (response.statusCode() == 429 || err.contains("1305")) {
                throw new RateLimitException(providerDisplayName() + " 对话 HTTP "
                        + response.statusCode() + "：" + snippet);
            }
            throw new IllegalStateException(providerDisplayName() + " 对话 HTTP "
                    + response.statusCode() + "：" + snippet);
        }

        try (InputStream input = response.body();
             BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // 上游还有更多 token 要吐之前先检查，越早断越省费用
                if (aborted.getAsBoolean()) {
                    throw new AbortException();
                }
                if (!line.startsWith("data:")) {
                    continue; // 忽略 SSE 注释行（: ping）与空行
                }
                String payload = line.substring(5).trim();
                if (payload.isEmpty() || "[DONE]".equals(payload)) {
                    continue;
                }
                try {
                    JsonNode root = objectMapper.readTree(payload);
                    JsonNode deltaNode = root.path("choices").path(0).path("delta");
                    String delta = deltaNode.path("content").asText("");
                    if (!delta.isEmpty()) {
                        if (aborted.getAsBoolean()) {
                            throw new AbortException();
                        }
                        onToken.accept(delta);
                    }
                } catch (java.io.IOException e) {
                    // 单行格式异常（心跳/错误帧）跳过，不让整条流挂掉
                    log.warn("智谱流式响应跳过异常帧: {}", payload.substring(0, Math.min(80, payload.length())));
                }
            }
        }
    }

    /** 分段睡眠，期间持续检查中止标记：用户点停止后立即放弃重试 */
    private void backoffAndCheckAbort(long millis, BooleanSupplier aborted) throws Exception {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (aborted.getAsBoolean()) {
                throw new AbortException();
            }
            Thread.sleep(Math.min(100L, deadline - System.currentTimeMillis()));
        }
    }

    /** 仅限流可重试；其它异常直接降级 */

/** 写一条 ai_usage_log 使用记录（成功/中止/失败均记），写库失败仅 warn 不覆盖主异常。 */
    private void logUsage(String caller, boolean success, long costMillis, String error, boolean mock) {
        try {
            AiUsageLog row = new AiUsageLog();
            row.setCaller(caller == null ? "unknown" : caller);
            row.setModel(model);
            row.setIsMock(mock);
            row.setSuccess(success);
            row.setPromptTokens(0);
            row.setCompletionTokens(0);
            row.setCostMs((int) Math.min(Math.max(costMillis, 0), Integer.MAX_VALUE));
            row.setErrorMessage(error == null ? null : (error.length() > 500 ? error.substring(0, 500) : error));
            row.setGmtCreate(LocalDateTime.now());
            usageLogRepository.save(row);
        } catch (Exception e) {
            log.warn("AI 流式返回非 JSON/SSE 行: {}", e.getMessage());
        }
    }

/** 提供商展示名：deepseek → DeepSeek，其余按智谱展示（用于日志与错误文案）。 */
    private String providerDisplayName() {
        return "deepseek".equals(provider) ? "DeepSeek" : "智谱";
    }

/** 校验并规范化 baseUrl：非空校验并去掉结尾多余斜杠，避免拼接 /chat/completions 出现双斜杠。 */
    private static String normalizeBaseUrl(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Chat provider base URL must not be empty");
        }
        String trimmed = value.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

/** 限流专用异常：仅此异常与连接超时会被上层重试。 */
    private static class RateLimitException extends Exception {
        RateLimitException(String message) {
            super(message);
        }
    }
}
