package com.example.campusrepair.service;

import com.example.campusrepair.service.rag.RetrievedDoc;

import java.util.List;

/**
 * 文档分块检索（V1 文档解析链路第 7 步）。
 *
 * <p>与知识条目分属不同数据模型，但输出统一的 {@link RetrievedDoc}，供上层与知识通道一起做 RRF 融合。
 * 三条通道：Chroma 向量、BM25、LIKE 兜底。
 *
 * <p>可见性以 MySQL 为准：Chroma 只提供 chunkId，命中后必须回查
 * {@code kb_document_chunk}，且文档必须 PUBLISHED + 当前版本，分块必须 ACTIVE + APPROVED。
 * 即使向量清理失败留下残影，也不会被召回。
 *
 * <p>调用方（KnowledgeRetrievalService）把本接口返回统一映射为候选参与 RRF 融合，
 * 因此各方法只负责“召回 + 可见性过滤 + 按分数降序截断 topK”，不做相似度阈值判断。
 */
public interface DocumentChunkSearchService {

    /**
     * 向量通道是否可用（CHROMA_ENABLED）。
     *
     * @return true 表示 Chroma 客户端已启用且存在；false 时上层跳过文档向量召回
     */
    boolean vectorChannelAvailable();

    /**
     * Chroma 向量召回：命中 chunkId 后回查 MySQL 过滤可见性。
     *
     * @param embedding 查询向量；为空时返回空列表
     * @param topK      候选数（内部至少按 1 处理）
     * @return 按相似度降序的分块文档；集合不可用、查询失败或全部被可见性过滤时返回空列表
     * （source=CHROMA，score 与 vectorSimilarity 同为 Chroma 相似度）
     */
    List<RetrievedDoc> vectorSearch(float[] embedding, int topK);

    /**
     * BM25 召回：只对可见分块打分。
     *
     * @param query 查询句
     * @param topK  候选数（至少 1）
     * @return 分数 &gt; 0 的分块按 BM25 分降序截断；source=BM25，vectorSimilarity 为 null
     */
    List<RetrievedDoc> bm25Search(String query, int topK);

    /**
     * LIKE 兜底：Chroma 不可用或 BM25 关闭时使用。
     *
     * @param query 查询句
     * @param topK  候选数（至少 1）
     * @return 整句包含命中记 2.0，否则按命中的去重词元数计分且至少命中 2 个词元，降序截断；source=LIKE
     */
    List<RetrievedDoc> likeSearch(String query, int topK);
}
