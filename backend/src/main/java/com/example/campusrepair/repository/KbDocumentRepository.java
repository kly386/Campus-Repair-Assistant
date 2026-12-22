package com.example.campusrepair.repository;

import com.example.campusrepair.entity.KbDocument;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 知识库原始文档数据访问
 *
 * <p>覆盖三类场景：上传查重与版本血缘（按 file_hash 查全部版本）、
 * 管理端列表（按状态/类别过滤、按上传时间倒序），以及发布切换与状态变更
 * 所需的悲观锁查询（同一文件血缘串行化，避免版本切换互相覆盖）。
 */
public interface KbDocumentRepository extends JpaRepository<KbDocument, Long> {

    /** 按文件哈希取当前版本文档（当前版本 = current_version_flag 为 true），重复上传检测用 */
    Optional<KbDocument> findFirstByFileHashAndCurrentVersionFlagTrue(String fileHash);

    /** 同一文件血缘（file_hash 相同）的全部版本行，按 ID 倒序；版本历史展示与上传查重用 */
    List<KbDocument> findByFileHashOrderByIdDesc(String fileHash);

    /** 管理端文档列表：按上传时间倒序（文档无软删标记，停用通过 document_status=OFFLINE 表达） */
    List<KbDocument> findAllByOrderByIdDesc();

    /** 按文档状态过滤（UPLOADED/PARSING/CHUNKED/REVIEWING/INDEXING/PUBLISHED/REJECTED/FAILED/OFFLINE），按 ID 倒序 */
    List<KbDocument> findByDocumentStatusOrderByIdDesc(String documentStatus);

    /** 按故障类别过滤文档，按 ID 倒序（最近上传在前） */
    List<KbDocument> findByCategoryIdOrderByIdDesc(Long categoryId);

    /** 已发布且为当前版本的文档：文档分块检索的可见性入口 */
    List<KbDocument> findByDocumentStatusAndCurrentVersionFlagTrueOrderByIdDesc(String documentStatus);

    /** 锁定同一文件血缘（相同 file_hash）的全部版本行，用于版本发布切换串行化 */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM KbDocument d WHERE d.fileHash = :fileHash ORDER BY d.id ASC")
    List<KbDocument> findByFileHashForUpdate(@Param("fileHash") String fileHash);

    /** 锁定单个文档行（停用等状态变更与发布互斥） */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM KbDocument d WHERE d.id = :id")
    Optional<KbDocument> findByIdForUpdate(@Param("id") Long id);
}
