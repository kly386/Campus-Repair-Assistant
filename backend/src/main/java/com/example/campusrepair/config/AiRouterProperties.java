package com.example.campusrepair.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 模型路由配置：仅声明各能力使用的 provider，具体密钥沿用现有配置项。
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.ai.router")
public class AiRouterProperties {
    private String chatProvider = "zhipu";
    private String embeddingProvider = "siliconflow";
    private String visionProvider = "openai-compatible";
    private String rerankerProvider = "none";
}
