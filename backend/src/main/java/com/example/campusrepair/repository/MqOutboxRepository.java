package com.example.campusrepair.repository;

import com.example.campusrepair.entity.MqOutbox;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 本地消息表数据访问。 */
public interface MqOutboxRepository extends JpaRepository<MqOutbox, Long> {

    Optional<MqOutbox> findByMessageId(String messageId);

    boolean existsByMessageId(String messageId);

    /** 取待投递消息：PENDING 且已到重试时间（next_retry_at 为空表示立即投递）。 */
    @Query("""
            SELECT m FROM MqOutbox m
            WHERE m.status = 'PENDING'
              AND (m.nextRetryAt IS NULL OR m.nextRetryAt <= :now)
            ORDER BY m.id ASC
            """)
    List<MqOutbox> findPendingDue(@Param("now") LocalDateTime now);
}
