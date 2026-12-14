package com.example.campusrepair.service.rag;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public interface VectorStoreClient {
    record QueryHit(Long knowledgeId, double score) {}

    boolean enabled();

    boolean ensureCollection();

    List<QueryHit> query(float[] embedding, int topK);

    boolean upsert(List<Long> ids, List<float[]> embeddings,
                   List<Map<String, Object>> metadatas, List<String> documents);

    Optional<Set<String>> existingIds();

    boolean deleteIds(Collection<String> ids);
}
