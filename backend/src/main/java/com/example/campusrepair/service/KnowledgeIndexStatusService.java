package com.example.campusrepair.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 知识索引状态查询服务
 *
 * @Description 管理端索引监控的只读门面，数据源是 KnowledgeVectorCache 的 IndexStatus
 *              快照（state/totalRows/vectorized/failedRows/refreshedAt/lastError）。
 *              本类不触发任何刷新，仅供接口层轮询回显索引健康度；
 *              实际状态由 refresh()（启动 @PostConstruct 与事件监听器）更新。
 */
@Service
@RequiredArgsConstructor
public class KnowledgeIndexStatusService {

    private final KnowledgeVectorCache knowledgeVectorCache;

    /** 当前索引状态快照：INIT=启动中 / READY=全部向量化 / PARTIAL=部分失败 / EMPTY=无数据 / FAILED=重建失败 */
    public KnowledgeVectorCache.IndexStatus status() {
        return knowledgeVectorCache.status();
    }

    /** 已向量化并进入内存缓存的条目数 */
    public int cachedSize() {
        return knowledgeVectorCache.cachedSize();
    }

    /** 检索相似度阈值（配置 rag.min-similarity，默认 0.6，低于此不进 Top3） */
    public double minSimilarity() {
        return knowledgeVectorCache.minSimilarity();
    }

    /** 当前 Embedding 模型名（来自 EmbeddingService，用于管理端核对索引口径） */
    public String embeddingModel() {
        return knowledgeVectorCache.embeddingModel();
    }
}
