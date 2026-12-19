package com.example.campusrepair.mq;

import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.NotificationRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

/**
 * 评价事件消费处理：
 * 1) 幂等去重（mq_consume_log 唯一 message_id）
 * 2) 写维修师傅 EVALUATION 通知
 * 3) 评分 >= 4 且维修结论非空时生成 PENDING 知识候选（审核仍由管理端知识审核页完成）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvaluationEventProcessor {

    private static final int KNOWLEDGE_FEEDBACK_MIN_SCORE = 4;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final NotificationRepository notificationRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;

    @Transactional
    public boolean process(String topic, String payload) throws Exception {
        JsonNode node = objectMapper.readTree(payload);
        Long orderId = longValue(node, "orderId");
        if (orderId == null) {
            throw new IllegalArgumentException("评价事件缺少 orderId");
        }
        String messageId = textValue(node, "eventId");
        if (!StringUtils.hasText(messageId)) {
            messageId = "EVALUATION_SUBMITTED:" + orderId;
        }
        // 用 `mq_consume_log` 的 `message_id` 唯一键做幂等（`47-53`）。
        int inserted = jdbcTemplate.update(
                "INSERT IGNORE INTO mq_consume_log(message_id, topic, status) VALUES (?, ?, 'DONE')",
                messageId, topic);
        if (inserted == 0) {
            log.info("[MQ] 评价事件重复消费，幂等跳过 messageId={}", messageId);
            return true;
        }

        createNotification(node, orderId, messageId);
        createKnowledgeCandidate(node, orderId);
        log.info("[MQ] 评价事件处理完成 messageId={} orderId={}", messageId, orderId);
        return true;
    }

    private void createNotification(JsonNode node, Long orderId, String messageId) {
        Long workerId = longValue(node, "workerId");
        if (workerId == null) {
            return;
        }
        Integer score = intValue(node, "score");
        String comment = textValue(node, "comment");
        String orderNo = textValue(node, "orderNo");
        StringBuilder content = new StringBuilder("工单 ")
                .append(orderNo == null ? "#" + orderId : orderNo)
                .append(" 获得 ")
                .append(score == null ? "-" : score)
                .append(" 星评价");
        if (StringUtils.hasText(comment)) {
            content.append("：").append(comment);
        }
        LocalDateTime now = LocalDateTime.now();
        Notification notification = new Notification();
        notification.setUserId(workerId);
        notification.setOrderId(orderId);
        notification.setType("EVALUATION");
        notification.setTitle("收到学生评价");
        notification.setContent(truncate(content.toString(), 500));
        notification.setIsRead(false);
        notification.setGmtCreate(now);
        notification.setGmtModified(now);
        notificationRepository.save(notification);
        log.info("[MQ] 评价通知已生成 messageId={} workerId={}", messageId, workerId);
    }

    private void createKnowledgeCandidate(JsonNode node, Long orderId) {
        Integer score = intValue(node, "score");
        String result = textValue(node, "result");
        if (score == null || score < KNOWLEDGE_FEEDBACK_MIN_SCORE || !StringUtils.hasText(result)) {
            return;
        }
        if (knowledgeBaseRepository.existsBySourceOrderId(orderId)) {
            log.info("[MQ] 工单 {} 已存在知识候选，跳过重复生成", orderId);
            return;
        }
        String title = textValue(node, "title");
        String description = textValue(node, "description");
        String orderNo = textValue(node, "orderNo");
        Long categoryId = longValue(node, "categoryId");
        LocalDateTime now = LocalDateTime.now();

        KnowledgeBase candidate = new KnowledgeBase();
        candidate.setTitle(truncate(StringUtils.hasText(title) ? title.trim()
                : "工单 " + (StringUtils.hasText(orderNo) ? orderNo : orderId) + " 维修经验", 100));
        candidate.setKeyword(truncate(StringUtils.hasText(title) ? title.trim() : "历史工单维修经验", 100));
        candidate.setQuestion(truncate(StringUtils.hasText(description) ? description.trim()
                : candidate.getTitle(), 255));
        candidate.setAnswer(result.trim());
        candidate.setCategoryId(categoryId);
        candidate.setSource("ORDER");
        candidate.setSourceOrderId(orderId);
        candidate.setHelpful(0);
        candidate.setReviewStatus("PENDING");
        candidate.setIsDeleted(false);
        candidate.setContentVersion(1);
        candidate.setIndexStatus("PENDING");
        candidate.setGmtCreate(now);
        candidate.setGmtModified(now);
        knowledgeBaseRepository.save(candidate);
        log.info("[MQ] 工单 {} 评价达标，生成知识候选，等待管理端审核", orderId);
    }

    private String textValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text;
    }

    private Long longValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        if (value.isNumber()) {
            return value.asLong();
        }
        try {
            return Long.parseLong(value.asText().trim());
        } catch (Exception e) {
            return null;
        }
    }

    private Integer intValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || value.isMissingNode()) {
            return null;
        }
        if (value.isNumber()) {
            return value.asInt();
        }
        try {
            return Integer.parseInt(value.asText().trim());
        } catch (Exception e) {
            return null;
        }
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
