package com.example.campusrepair.repository;

import com.example.campusrepair.entity.KbDocument;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface KbDocumentRepository extends JpaRepository<KbDocument, Long> {

    Optional<KbDocument> findFirstByFileHashAndCurrentVersionFlagTrue(String fileHash);

    List<KbDocument> findByFileHashOrderByIdDesc(String fileHash);

    List<KbDocument> findAllByOrderByIdDesc();

    List<KbDocument> findByDocumentStatusOrderByIdDesc(String documentStatus);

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
