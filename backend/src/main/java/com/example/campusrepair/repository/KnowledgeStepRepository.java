package com.example.campusrepair.repository;

import com.example.campusrepair.entity.KnowledgeStep;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 知识步骤数据访问
 *
 * @Description 按知识 ID 查询有序步骤；编辑时先删后插重建该知识的步骤。
 * @Author 闵娟
 * @Date 2026-12-01
 * @Version 1.0
 */
public interface KnowledgeStepRepository extends JpaRepository<KnowledgeStep, Long> {

    List<KnowledgeStep> findByKnowledgeIdOrderByStepOrderAsc(Long knowledgeId);

    void deleteByKnowledgeId(Long knowledgeId);

    List<KnowledgeStep> findByKnowledgeIdInOrderByKnowledgeIdAscStepOrderAsc(List<Long> knowledgeIds);
}
