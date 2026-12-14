package com.example.campusrepair.repository;

import com.example.campusrepair.entity.KnowledgeRetrievalLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Pageable;
import java.util.List;

public interface KnowledgeRetrievalLogRepository extends JpaRepository<KnowledgeRetrievalLog, Long> {
    List<KnowledgeRetrievalLog> findAllByOrderByGmtCreateDesc(Pageable pageable);
}
