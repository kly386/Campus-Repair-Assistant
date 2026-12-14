package com.example.campusrepair.repository;

import com.example.campusrepair.entity.RepairCategory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 故障类别数据访问仓库
 *
 * @Description 故障类别 CRUD 的 JPA 数据访问层；查询默认过滤已软删除记录（is_deleted=0）。
 * @Author 钟心茹
 * @Date 2026-12-01
 * @Version 1.0
 */
@Repository
public interface RepairCategoryRepository extends JpaRepository<RepairCategory, Long> {

    /** 全部未删除类别，按 ID 升序（与 init.sql 种子顺序一致） */
    List<RepairCategory> findByIsDeletedOrderByIdAsc(Integer isDeleted);

    /** 按名称查未删除类别（新增/修改时判重） */
    Optional<RepairCategory> findByNameAndIsDeleted(String name, Integer isDeleted);

    /** 按编码查未删除类别（编码非空时判重） */
    Optional<RepairCategory> findByCodeAndIsDeleted(String code, Integer isDeleted);
}
