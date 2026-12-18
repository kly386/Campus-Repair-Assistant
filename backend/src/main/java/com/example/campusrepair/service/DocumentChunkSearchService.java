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
 */
public interface DocumentChunkSearchService {

    /** 向量通道是否可用（CHROMA_ENABLED） */
    boolean vectorChannelAvailable();

    /**
     * Chroma 向量召回：命中 chunkId 后回查 MySQL 过滤可见性。
     *
     * @param embedding 查询向量；为空时返回空列表
     * @param topK      候选数
     */
    List<RetrievedDoc> vectorSearch(float[] embedding, int topK);

    /** BM25 召回：只对可见分块打分 */
    List<RetrievedDoc> bm25Search(String query, int topK);

    /** LIKE 兜底：Chroma 不可用或 BM25 关闭时使用 */
    List<RetrievedDoc> likeSearch(String query, int topK);
}
