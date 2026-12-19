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
    /** 本地启发式重排序（标题权重 + 正文词覆盖 + 非正文分块降权），默认开启 */
    private boolean heuristicRerankEnabled = true;
    /** 文档分块通道在 RRF 融合中的权重；1.0 表示与知识条目同权 */
    private double documentChannelWeight = 0.8;
    /** 最终结果里同一文档最多保留几个分块，避免整篇手册占满 Top-K */
    private int maxChunksPerDocument = 3;
    private int vectorTopK = 20;
    private int bm25TopK = 20;
    private int fusionTopK = 30;
    private int finalTopK = 5;
}
