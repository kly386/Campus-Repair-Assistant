package com.example.campusrepair.repository;

import com.example.campusrepair.entity.KbDocumentChunk;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 文档分块数据访问
 *
 * <p>按文档 ID / 版本读取有序分块（文档详情展示、发布切换、向量化遍历），
 * 并按 分块状态 + 审核状态 组合筛选（检索可见性判断、审核队列）。
 * 分块与文档之间是逻辑外键，不建 JPA 关联映射，跨表归属校验由查询条件完成。
 */
public interface KbDocumentChunkRepository extends JpaRepository<KbDocumentChunk, Long> {

    /** 某文档的全部分块按序号升序（文档详情页展示、全量遍历处理） */
    List<KbDocumentChunk> findByDocumentIdOrderByChunkIndexAsc(Long documentId);

    /** 某文档指定版本的分块按序号升序（发布切换、索引阶段按版本读取分块） */
    List<KbDocumentChunk> findByDocumentIdAndDocumentVersionOrderByChunkIndexAsc(Long documentId, Integer documentVersion);

    /** 按文档 + 分块状态（ACTIVE/INACTIVE/DELETED）筛选，如只取启用分块 */
    List<KbDocumentChunk> findByDocumentIdAndChunkStatusOrderByChunkIndexAsc(Long documentId, String chunkStatus);

    /** 某文档中排除指定状态（常见为排除 DELETED）的分块，按序号升序 */
    List<KbDocumentChunk> findByDocumentIdAndDocumentVersionAndChunkStatusNotOrderByChunkIndexAsc(
            Long documentId, Integer documentVersion, String chunkStatus);

    /** 按主键取分块并同时校验归属文档（越权防护：防止用别的文档的 chunkId 越权操作） */
    Optional<KbDocumentChunk> findByIdAndDocumentId(Long id, Long documentId);

    /** 批量按 ID 取分块并校验它们同属给定文档（归属校验，防止跨文档误操作） */
    List<KbDocumentChunk> findByIdInAndDocumentId(Collection<Long> ids, Long documentId);

    /** 批量文档集合中加载可见分块（ACTIVE + APPROVED），BM25 / LIKE 检索的候选池 */
    List<KbDocumentChunk> findByDocumentIdInAndChunkStatusAndReviewStatus(
            Collection<Long> documentIds, String chunkStatus, String reviewStatus);

    /** Chroma 召回后按 chunkId 回查分块并强制过滤（ACTIVE + APPROVED），防止已下线内容泄漏进结果 */
    List<KbDocumentChunk> findByIdInAndChunkStatusAndReviewStatus(
            Collection<Long> ids, String chunkStatus, String reviewStatus);
}
