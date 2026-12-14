package com.example.campusrepair.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * RAG 检索配置（默认保持现有行为）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.rag")
public class RagProperties {
    /** 是否启用混合检索编排（BM25+向量+融合）。false 时沿用现有检索链路。 */
    private boolean hybridEnabled = false;
    private boolean bm25Enabled = false;
    private boolean rerankerEnabled = false;
    private int vectorTopK = 20;
    private int bm25TopK = 20;
    private int fusionTopK = 30;
    private int finalTopK = 5;
}
