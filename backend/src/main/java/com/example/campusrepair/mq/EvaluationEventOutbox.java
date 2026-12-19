package com.example.campusrepair.mq;

import com.example.campusrepair.entity.MqOutbox;
import com.example.campusrepair.entity.OrderEvaluation;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.repository.MqOutboxRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 评价事件 Outbox 服务。
 *
 * <p>在评价提交事务内写入 mq_outbox，保证评价记录与待发送事件原子提交；
 * 如果本地库尚未建表，启动时自动建表失败则降级为同步处理，不影响评价功能。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EvaluationEventOutbox {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final MqOutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    @Value("${app.mq.evaluation.topic:campus-evaluation-event}")
    private String evaluationTopic;

    private volatile boolean available;

    @PostConstruct
    public void init() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `mq_outbox` (
                        `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
                        `message_id` VARCHAR(64) NOT NULL,
                        `topic` VARCHAR(100) NOT NULL,
                        `message_key` VARCHAR(100) NOT NULL,
                        `payload` LONGTEXT NOT NULL,
                        `status` VARCHAR(20) NOT NULL DEFAULT 'PENDING',
                        `retry_count` INT NOT NULL DEFAULT 0,
                        `next_retry_at` DATETIME DEFAULT NULL,
                        `last_error` VARCHAR(500) DEFAULT NULL,
                        `gmt_create` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        `gmt_modified` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                        PRIMARY KEY (`id`),
                        UNIQUE KEY `uk_mq_outbox_message` (`message_id`),
                        KEY `idx_mq_outbox_status_retry` (`status`, `next_retry_at`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='本地消息表(Outbox)'
                    """);
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `mq_consume_log` (
                        `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
                        `message_id` VARCHAR(64) NOT NULL,
                        `topic` VARCHAR(100) DEFAULT NULL,
                        `status` VARCHAR(20) NOT NULL DEFAULT 'DONE',
                        `gmt_create` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                        PRIMARY KEY (`id`),
                        UNIQUE KEY `uk_mq_consume_message` (`message_id`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消费幂等去重日志'
                    """);
            available = true;
            log.info("[MQ] 评价事件 Outbox/消费去重表已就绪，topic={}", evaluationTopic);
        } catch (Exception e) {
            available = false;
            log.warn("[MQ] Outbox 表初始化失败，评价事件降级为同步处理: {}", e.getMessage());
        }
    }

    public boolean isAvailable() {
        return available;
    }

    /**
     * 写入评价提交事件（与评价保存在同一事务）。
     * 同一工单使用固定 messageId，重复调用不会产生重复消息。
     */
    public boolean enqueue(RepairOrder order, OrderEvaluation evaluation, LocalDateTime now) {
        if (!available || order == null || evaluation == null) {
            return false;
        }
        //同一工单永远同一条消息
        String messageId = "EVALUATION_SUBMITTED:" + order.getId();
        if (outboxRepository.existsByMessageId(messageId)) {
            return true;
        }
        //评价、工单、师傅、评分、维修结论等字段
        try {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("eventId", messageId);
            event.put("eventType", "EVALUATION_SUBMITTED");
            event.put("orderId", order.getId());
            event.put("orderNo", order.getOrderNo());
            event.put("evaluationId", evaluation.getId());
            event.put("studentId", evaluation.getStudentId());
            event.put("workerId", evaluation.getWorkerId());
            event.put("score", evaluation.getScore());
            event.put("comment", evaluation.getComment());
            event.put("title", order.getTitle());
            event.put("description", order.getDescription());
            event.put("result", order.getResult());
            event.put("categoryId", order.getCategoryId());
            event.put("eventTime", now == null ? LocalDateTime.now().format(TIME_FMT) : now.format(TIME_FMT));

            MqOutbox outbox = new MqOutbox();
            outbox.setMessageId(messageId);
            outbox.setTopic(evaluationTopic);
            outbox.setMessageKey(String.valueOf(order.getId()));
            outbox.setPayload(objectMapper.writeValueAsString(event));
            outbox.setStatus("PENDING");
            outbox.setRetryCount(0);
            outbox.setGmtCreate(now == null ? LocalDateTime.now() : now);
            outbox.setGmtModified(outbox.getGmtCreate());
            outboxRepository.save(outbox);
            log.info("[MQ] 评价事件已写入 Outbox messageId={} orderId={}", messageId, order.getId());
            return true;
        } catch (Exception e) {
            log.warn("[MQ] 评价事件写入 Outbox 失败，降级同步处理 orderId={} reason={}",
                    order.getId(), e.getMessage());
            return false;
        }
    }
}
