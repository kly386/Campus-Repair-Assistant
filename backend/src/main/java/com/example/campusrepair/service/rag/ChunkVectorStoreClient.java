package com.example.campusrepair.service.rag;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 文档分块向量索引（独立集合，ID 形如 kbdoc:{chunkId}:{modelVersion}）。
 *
 * <p>与 {@link VectorStoreClient} 分开：知识条目 ID 为 kb:{id}，分块 ID 携带模型版本，
 * 两者元数据与生命周期不同，不能混用同一集合。
 */
public interface ChunkVectorStoreClient {

    /**
     * 单条检索命中：向量 ID、对应分块 ID、余弦相似度（score = 1 - distance，已夹到 [-1,1]）。
     */
    record QueryHit(String vectorId, Long chunkId, double score) {
    }

    /** 通道是否启用（CHROMA_ENABLED） */
    boolean enabled();

    /** 确保集合存在且为 cosine 距离，返回是否可用 */
    boolean ensureCollection();

    /** 按给定向量 ID 幂等 upsert（同 ID 覆盖，不产生重复向量） */
    boolean upsert(List<String> ids, List<float[]> embeddings,
                   List<Map<String, Object>> metadatas, List<String> documents);

    /** 相似检索，返回 chunkId 与余弦相似度；失败返回空列表 */
    List<QueryHit> query(float[] embedding, int topK);

    /** 列出集合内所有向量 ID；不可用时返回 empty */
    Optional<Set<String>> existingIds();

    /** 删除指定向量 ID；失败返回 false（调用方只记日志，不绕过 MySQL 可见性过滤） */
    boolean deleteIds(Collection<String> ids);
}
