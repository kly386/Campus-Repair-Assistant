package com.example.campusrepair.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * SiliconFlow Embedding 可靠性配置。
 *
 * <p>保留已有 {@code siliconflow.api-key / base-url / embedding.model} 配置键，
 * 新增超时、重试次数与退避上限配置。
 */
@Data
@Component
@ConfigurationProperties(prefix = "siliconflow.embedding")
public class SiliconFlowEmbeddingProperties {

    /** HTTP 连接超时（毫秒） */
    private int connectTimeoutMs = 3000;

    /** HTTP 读取超时（毫秒） */
    private int readTimeoutMs = 15000;

    /** 最大重试次数（不含首次请求） */
    private int maxRetries = 3;

    /** 初始退避（毫秒） */
    private long initialBackoffMs = 250L;

    /** 退避上限（毫秒） */
    private long maxBackoffMs = 2000L;
}
