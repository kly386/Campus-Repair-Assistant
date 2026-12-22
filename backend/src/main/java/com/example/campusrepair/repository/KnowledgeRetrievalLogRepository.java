package com.example.campusrepair.repository;

import com.example.campusrepair.entity.KnowledgeRetrievalLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Pageable;
import java.util.List;

/**
 * 知识检索日志数据访问
 *
 * <p>日志只增不改不删，提供按写入时间倒序的分页查询，
 * 供管理端检索调试页与最近若干条的耗时/命中统计使用。
 */
public interface KnowledgeRetrievalLogRepository extends JpaRepository<KnowledgeRetrievalLog, Long> {

    /** 按写入时间倒序分页取检索日志（管理端日志列表、最近 N 条性能统计用） */
    List<KnowledgeRetrievalLog> findAllByOrderByGmtCreateDesc(Pageable pageable);
}
