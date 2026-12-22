package com.example.campusrepair.mq;

import com.example.campusrepair.cache.RedisCacheService;
import com.example.campusrepair.dto.BehaviorEventMessage;
import com.example.campusrepair.dto.TrackEventRequest;
import com.example.campusrepair.service.TrackService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.behavior.mq.enabled", havingValue = "true")
public class BehaviorEventConsumer {

    private final TrackService trackService;
    private final RedisCacheService cache;
    private final ObjectMapper objectMapper;
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Value("${app.behavior.kafka.dlq-topic:campus-behavior-event-dlq}")
    private String dlqTopic;

    @KafkaListener(
            topics = "${app.behavior.kafka.topic:campus-behavior-event}",
            groupId = "${app.behavior.kafka.consumer-group:campus-behavior-feature}",
            concurrency = "${app.behavior.kafka.concurrency:3}"
    )
    public void consume(String payload, Acknowledgment ack) {
        // 消费端：解析 -> Redis幂等去重 -> 业务处理/计数 -> 手动ack；异常进DLQ
        BehaviorEventMessage message;
        try {
            message = objectMapper.readValue(payload, BehaviorEventMessage.class);
        } catch (Exception e) {
            log.warn("[BEHAVIOR-MQ] 消息解析失败，转入 DLQ reason={}", e.getMessage());
            sendDlq("", payload);
            ack.acknowledge();
            return;
        }

        String eventId = message.getEventId() == null ? "" : message.getEventId();
        String dedupeKey = "mq:behavior:event:" + eventId;
        if (cache.available() && !cache.setIfAbsent(dedupeKey, "1", Duration.ofHours(24))) {
            ack.acknowledge();
            return;
        }

        try {
            TrackEventRequest request = new TrackEventRequest();
            request.setEventType(message.getEventType());
            request.setTargetType(message.getTargetType());
            request.setTargetId(message.getTargetId());
            request.setPage(message.getPage());
            request.setDurationMs(message.getDurationMs());
            request.setSessionId(message.getSessionId());
            trackService.report(message.getUserId(), request);

            String type = message.getEventType() == null ? "unknown" : message.getEventType();
            cache.hIncrement("feature:behavior:global", type, 1, Duration.ofDays(7));
            cache.hIncrement("feature:behavior:user:" + message.getUserId(), type, 1, Duration.ofDays(7));
            String page = message.getPage() == null ? "unknown" : message.getPage();
            cache.hIncrement("feature:behavior:page", page, 1, Duration.ofDays(7));
            ack.acknowledge();
        } catch (Exception e) {
            // 失败时清理去重key并入DLQ，避免坏消息卡住主队列
            log.error("[BEHAVIOR-MQ] 消费失败，转入 DLQ eventId={}", eventId, e);
            cache.delete(dedupeKey);
            sendDlq(eventId, payload);
            ack.acknowledge();
        }
    }

    private void sendDlq(String eventId, String payload) {
        try {
            kafkaTemplate.send(dlqTopic, eventId, payload);
        } catch (Exception e) {
            log.warn("[BEHAVIOR-MQ] DLQ 写入失败 eventId={} reason={}", eventId, e.getMessage());
        }
    }
}
