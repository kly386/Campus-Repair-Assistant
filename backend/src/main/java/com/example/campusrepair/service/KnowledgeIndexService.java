package com.example.campusrepair.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 知识索引重建服务（职责从检索中拆分）
 *
 * @Description 第一版仍使用内存向量索引；重建策略与原子替换由 KnowledgeVectorCache 保证。
 *              处于事件链路中段：KnowledgeService 发 KnowledgeChangedEvent →
 *              KnowledgeIndexEventListener 在后台单线程串行调用本类 rebuild() →
 *              KnowledgeVectorCache.refresh() 全量重建并回写每条知识的 index_status。
 */
@Service
@RequiredArgsConstructor
public class KnowledgeIndexService {

    private final KnowledgeVectorCache knowledgeVectorCache;

    /**
     * 触发全量索引重建：读库 → 批量 Embedding → copy-on-write 原子替换缓存快照。
     * 副作用：回写 index_status（READY/FAILED）；由监听器后台串行调用，重建期间的
     * 新事件只会追加一轮补重建，不会并发覆盖快照。
     */
    public void rebuild() {
        knowledgeVectorCache.refresh();
    }
}
