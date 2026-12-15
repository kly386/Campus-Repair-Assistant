package com.example.campusrepair.mq;

import com.example.campusrepair.entity.RepairOrder;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * 流计算事件发布器（可选旁路）
 *
 * @Description 将工单领域事件异步发布到 Kafka，供 Flink 流作业消费。
 *              默认 app.stream.enabled=false：不创建任何连接，所有方法空转，
 *              因此未部署 Kafka 时对现有系统零影响；发送失败仅记录 warn，绝不抛出。
 * @Author 课程作业（Flink 流计算）
 * @Date 2026-11-30
 * @Version 1.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StreamEventPublisher {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final ObjectMapper objectMapper;

    @Value("${app.stream.enabled:false}")  //总开关 为false表示使用默认假数据 未开启kafka
    private boolean enabled;

    @Value("${app.stream.kafka.bootstrap-servers:localhost:9092}") //kafka地址
    private String bootstrapServers;

    @Value("${app.stream.kafka.topic:campus-order-event}")  //埋点 topic
    private String topic;

    @Value("${app.stream.kafka.track-topic:campus-track-event}")
    private String trackTopic;

    private KafkaProducer<String, String> producer;


    //开关没开就不建任何连接直接返回
    @PostConstruct
    public void init() {
        if (!enabled) {
            log.info("[STREAM] 事件发布未开启（app.stream.enabled=false），跳过 Kafka 初始化");
            return;
        }
        try {
            Properties props = new Properties();
            props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
            props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
            props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
            // 可靠性参数：生产端可靠性：所有 ISR 确认 + 幂等发送（防重试产生重复/乱序）+ 无限重试
            props.put(ProducerConfig.ACKS_CONFIG, "all");
            props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
            props.put(ProducerConfig.RETRIES_CONFIG, Integer.MAX_VALUE);
            props.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5);
            props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 120000);
            props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 30000);
            props.put(ProducerConfig.LINGER_MS_CONFIG, 10);
            props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, "3000");
            producer = new KafkaProducer<>(props);
            log.info("[STREAM] 事件发布已开启，bootstrap={}, topic={}", bootstrapServers, topic);
        } catch (Exception e) {
            producer = null;
            log.warn("[STREAM] Kafka 初始化失败，事件发布降级为关闭: {}", e.getMessage());
        }
    }

    @PreDestroy
    public void destroy() {
        if (producer != null) {
            try {
                producer.flush();
                producer.close();
            } catch (Exception e) {
                log.warn("[STREAM] 关闭 Kafka 生产者异常: {}", e.getMessage());
            }
        }
    }

    public boolean isEnabled() {
        return enabled && producer != null;
    }

    /**
     * 同步发送原始消息：供 OutboxRelay / 死信投递使用，返回是否确认成功。
     * 使用同一 KafkaProducer（acks=all + 幂等），带超时等待 Broker 确认。
     */
    public boolean sendRaw(String targetTopic, String key, String payload) {
        if (!isEnabled() || targetTopic == null || targetTopic.isBlank() || payload == null) {
            return false;
        }
        try {
            producer.send(new ProducerRecord<>(targetTopic, key == null ? null : String.valueOf(key), payload))
                    .get(10, java.util.concurrent.TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            log.warn("[STREAM] 原始消息发送失败 topic={} key={} reason={}",
                    targetTopic, key, e.getMessage());
            return false;
        }
    }

    /** 工单创建事件 */
    public void publishSubmitted(RepairOrder order) {
        if (order == null) {
            return;
        }
        publish(buildEvent("ORDER_SUBMITTED", null, order.getStatus(), order));
    }

    /** 工单状态流转事件 */
    public void publishTransition(RepairOrder order, String fromStatus, String toStatus) {
        if (order == null) {
            return;
        }
        publish(buildEvent("STATUS_CHANGED", fromStatus, toStatus, order));
    }

    private Map<String, Object> buildEvent(String type, String fromStatus, String toStatus, RepairOrder order) {
        Map<String, Object> event = new LinkedHashMap<>(12);
        event.put("eventId", java.util.UUID.randomUUID().toString());
        event.put("eventType", type);
        event.put("orderId", order.getId());
        event.put("fromStatus", fromStatus);
        event.put("toStatus", toStatus);
        event.put("building", order.getBuilding());
        event.put("categoryId", order.getCategoryId());
        event.put("emergencyLevel", order.getEmergencyLevel());
        event.put("workerId", order.getWorkerId());
        event.put("studentId", order.getStudentId());
        event.put("eventTime", LocalDateTime.now().format(TIME_FMT));
        return event;
    }

    private void publish(Map<String, Object> event) {
        if (!enabled || producer == null) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(event);
            producer.send(new ProducerRecord<>(topic, String.valueOf(event.get("orderId")), json));
        } catch (Exception e) {
            log.warn("[STREAM] 事件发布失败(不影响业务) orderId={} reason={}",
                    event.get("orderId"), e.getMessage());
        }
    }

    /**
     * 发现埋点事件的方法
     * 埋点事件发布到独立 topic，供 Flink 实时聚合用户画像。
     *
     * <p>与工单事件（campus-order-event）分开走 campus-track-event，
     * 避免两类数据混进同一流水线；userId 作为 key 保证同一用户进同一分区。</p>
     */
    public void publishTrack(Long userId, String eventType, String targetType, Long targetId,
                             String page, Integer durationMs, String sessionId) {
        publishTrack(userId, java.util.UUID.randomUUID().toString(), eventType, targetType, targetId,
                page, durationMs, sessionId);
    }

    /**
     * 埋点事件发布（带稳定 eventId，供 Flink 消费端幂等去重）。
     * 同 userId 固定走同一分区，保证同一用户行为按顺序计算；发送结果通过回调记录确认/失败。
     */
    public void publishTrack(Long userId, String eventId, String eventType, String targetType, Long targetId,
                             String page, Integer durationMs, String sessionId) {
        if (!enabled || producer == null || userId == null) {
            return;
        }
        try {
            Map<String, Object> event = new LinkedHashMap<>(9);
            event.put("eventId", eventId);
            event.put("userId", userId);
            event.put("eventType", eventType);
            event.put("targetType", targetType);
            event.put("targetId", targetId);
            event.put("page", page);
            event.put("durationMs", durationMs == null ? 0 : durationMs);
            event.put("sessionId", sessionId);
            event.put("eventTime", LocalDateTime.now().format(TIME_FMT));
            String json = objectMapper.writeValueAsString(event);
            // 发到 campus-track-event，key=userId（分区键，保证同一用户的事件顺序）
            producer.send(new ProducerRecord<>(trackTopic, String.valueOf(userId), json), (metadata, exception) -> {
                if (exception == null) {
                    log.debug("[STREAM] 埋点已确认 topic={} partition={} offset={} eventId={}",
                            metadata.topic(), metadata.partition(), metadata.offset(), eventId);
                } else {
                    log.warn("[STREAM] 埋点发送失败(不影响业务) userId={} eventId={} reason={}",
                            userId, eventId, exception.getMessage());
                }
            });
        } catch (Exception e) {
            log.warn("[STREAM] 埋点发布失败(不影响业务) userId={} reason={}", userId, e.getMessage());
        }
    }
}
