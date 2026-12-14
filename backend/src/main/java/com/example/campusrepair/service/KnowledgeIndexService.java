package com.example.campusrepair.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 知识索引重建服务（职责从检索中拆分）
 *
 * @Description 第一版仍使用内存向量索引；重建策略与原子替换由 KnowledgeVectorCache 保证。
 */
@Service
@RequiredArgsConstructor
public class KnowledgeIndexService {

    private final KnowledgeVectorCache knowledgeVectorCache;

    public void rebuild() {
        knowledgeVectorCache.refresh();
    }
}
