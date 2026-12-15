package com.example.campusrepair.repository;

import com.example.campusrepair.entity.FileObject;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 文件对象元数据访问仓库
 *
 * @Description FileObject JPA 数据访问层
 * @Author fastwind-1000
 * @Date 2026-10-27
 * @Version 1.0
 */
@Repository
public interface FileObjectRepository extends JpaRepository<FileObject, Long> {

    /**
     * 按工单 ID 查询附件列表（列表页场景：可容忍主从延迟，走从库）
     *
     * @param orderId 工单 ID
     * @return 附件列表
     */
    List<FileObject> findByOrderId(Long orderId);

    /**
     * 按 ID 集合批量查询（批量下载打包场景）
     *
     * @param ids 文件 ID 集合
     * @return 文件列表
     */
    List<FileObject> findByIdIn(List<Long> ids);

    /**
     * 按内容指纹查询已落库的文件（秒传判定）。
     * 只取有实际大小的记录：分片上传 init 阶段预落的行 file_size 为空，不能作为秒传源。
     *
     * @param md5 文件内容指纹（32 位十六进制）
     * @return 最早一条命中记录
     */
    Optional<FileObject> findFirstByMd5AndFileSizeIsNotNullOrderByIdAsc(String md5);

    /**
     * 统计除指定记录外，还有多少条元数据引用同一个物理对象（删除前的引用检查）。
     * 秒传/去重会让多条记录共享一个 objectKey，只有引用归零才能删物理文件。
     *
     * @param objectKey 对象键
     * @param id        本次要删除的记录 ID（排除自身）
     * @return 其他引用条数
     */
    long countByObjectKeyAndIdNot(String objectKey, Long id);
}
