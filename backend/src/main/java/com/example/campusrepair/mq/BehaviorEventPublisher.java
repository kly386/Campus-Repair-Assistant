package com.example.campusrepair.mq;

import com.example.campusrepair.dto.BehaviorEventMessage;
import com.example.campusrepair.dto.TrackEventRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class BehaviorEventPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    @Value("${app.behavior.mq.enabled:false}")
    private boolean enabled;

    @Value("${app.behavior.kafka.topic:campus-behavior-event}")
    private String topic;

    public boolean publish(Long userId, TrackEventRequest request) {
        if (!enabled || userId == null || request == null) {
            return false;
        }
        BehaviorEventMessage message = new BehaviorEventMessage();
        message.setEventId(UUID.randomUUID().toString());
        message.setUserId(userId);
        message.setEventType(request.getEventType());
        message.setTargetType(request.getTargetType());
        message.setTargetId(request.getTargetId());
        message.setPage(request.getPage());
        message.setDurationMs(request.getDurationMs());
        message.setSessionId(request.getSessionId());
        message.setEventTime(System.currentTimeMillis());
        String key = String.valueOf(userId);
        try {
            kafkaTemplate.send(topic, key, objectMapper.writeValueAsString(message)).get(3, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            log.warn("[BEHAVIOR-MQ] 发送失败，降级为同步落库 reason={}", e.getMessage());
            return false;
        }
    }
}
