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

    /** 某知识条目的全部步骤按 step_order 升序（详情展示、诊断答案组装步骤用） */
    List<KnowledgeStep> findByKnowledgeIdOrderByStepOrderAsc(Long knowledgeId);

    /** 删除某知识条目的全部步骤（编辑时"先删后插"重建，须在事务内调用） */
    void deleteByKnowledgeId(Long knowledgeId);

    /** 批量取多条知识的步骤，先按知识 ID 再按步骤顺序排列 */
    List<KnowledgeStep> findByKnowledgeIdInOrderByKnowledgeIdAscStepOrderAsc(List<Long> knowledgeIds);
}
