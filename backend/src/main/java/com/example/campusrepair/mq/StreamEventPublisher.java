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

    @Value("${app.stream.enabled:false}")
    private boolean enabled;

    @Value("${app.stream.kafka.bootstrap-servers:localhost:9092}")
    private String bootstrapServers;

    @Value("${app.stream.kafka.topic:campus-order-event}")
    private String topic;

    private KafkaProducer<String, String> producer;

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
            props.put(ProducerConfig.ACKS_CONFIG, "1");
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
}
