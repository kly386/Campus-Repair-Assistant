package com.example.campusrepair.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Chroma 向量库配置。未启用时系统使用现有内存向量缓存并降级 LIKE。
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.chroma")
public class ChromaProperties {
    private boolean enabled = false;
    private String baseUrl = "http://localhost:8000";
    private String collection = "campus_knowledge";
    /** 文档分块集合：与人工知识分库，避免元数据/维度语义混用 */
    private String documentCollection = "campus_document_chunks";
    private long timeoutMs = 5000;
    /** 期望向量维度（BAAI/bge-m3 为 1024），用于拦截历史错误维度的集合 */
    private int dimension = 1024;
}
