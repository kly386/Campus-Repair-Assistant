package com.example.campusrepair.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 知识索引状态查询服务
 */
@Service
@RequiredArgsConstructor
public class KnowledgeIndexStatusService {

    private final KnowledgeVectorCache knowledgeVectorCache;

    public KnowledgeVectorCache.IndexStatus status() {
        return knowledgeVectorCache.status();
    }

    public int cachedSize() {
        return knowledgeVectorCache.cachedSize();
    }

    public double minSimilarity() {
        return knowledgeVectorCache.minSimilarity();
    }

    public String embeddingModel() {
        return knowledgeVectorCache.embeddingModel();
    }
}
