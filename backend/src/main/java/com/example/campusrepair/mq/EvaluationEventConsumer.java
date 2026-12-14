package com.example.campusrepair.mq;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

/**
 * 评价事件 Kafka 消费者（独立消费组，不与 Flink 埋点/工单链路混用）。
 *
 * <p>可靠消费：关闭自动提交，业务处理成功后手动提交 offset；
 * 失败重试 3 次后投递 DLQ，DLQ 成功后再提交原消息 offset，避免丢消息。
 * 消费者使用单条拉取，保证同一 orderId 分区内严格按 offset 顺序处理。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EvaluationEventConsumer {

    private static final int MAX_RETRIES = 3;

    private final EvaluationEventProcessor processor;
    private final StreamEventPublisher streamEventPublisher;

    @Value("${app.stream.enabled:false}")
    private boolean streamEnabled;

    @Value("${app.mq.evaluation.enabled:false}")
    private boolean consumerEnabled;

    @Value("${app.stream.kafka.bootstrap-servers:localhost:9092}")
    private String bootstrapServers;

    @Value("${app.mq.evaluation.topic:campus-evaluation-event}")
    private String topic;

    @Value("${app.mq.evaluation.group-id:campus-evaluation-consumer}")
    private String groupId;

    @Value("${app.mq.evaluation.dlq-topic:campus-evaluation-event-DLQ}")
    private String dlqTopic;

    private volatile boolean running;
    private Thread worker;
    private KafkaConsumer<String, String> consumer;

    @PostConstruct
    public void start() {
        if (!streamEnabled || !consumerEnabled) {
            log.info("[MQ] 评价事件消费者未开启（STREAM_ENABLED/EVALUATION_MQ_ENABLED=false）");
            return;
        }
        running = true;
        worker = new Thread(this::consumeLoop, "evaluation-event-consumer");
        worker.setDaemon(true);
        worker.start();
        log.info("[MQ] 评价事件消费者已启动 topic={} group={} dlq={}", topic, groupId, dlqTopic);
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (consumer != null) {
            consumer.wakeup();
        }
        if (worker != null) {
            worker.interrupt();
        }
    }

    private void consumeLoop() {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "1");
        props.put(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG, "300000");

        try {
            consumer = new KafkaConsumer<>(props);
            consumer.subscribe(List.of(topic));
            while (running) {
                try {
                    ConsumerRecords<String, String> records = consumer.poll(Duration.ofSeconds(1));
                    for (ConsumerRecord<String, String> record : records) {
                        handleRecord(record);
                    }
                } catch (WakeupException e) {
                    if (!running) {
                        break;
                    }
                } catch (Exception e) {
                    // Kafka 暂不可用/网络抖动：不退出线程，稍后继续拉取
                    log.warn("[MQ] 评价事件消费轮询异常（稍后重试）: {}", e.getMessage());
                    sleepQuietly(3000L);
                }
            }
        } catch (Exception e) {
            log.warn("[MQ] 评价事件消费者启动失败（不影响主业务）: {}", e.getMessage());
        } finally {
            closeQuietly();
        }
    }

    private void handleRecord(ConsumerRecord<String, String> record) {
        TopicPartition partition = new TopicPartition(record.topic(), record.partition());
        try {
            processWithRetry(record);
            consumer.commitSync(Collections.singletonMap(partition, new OffsetAndMetadata(record.offset() + 1)));
        } catch (Exception e) {
            // 不提交 offset，seek 回当前消息等待下一轮重试，避免丢失/跳过消息
            log.error("[MQ] 评价事件处理失败，回退 offset 稍后重试 offset={} reason={}",
                    record.offset(), e.getMessage());
            consumer.seek(partition, record.offset());
            sleepQuietly(2000L);
        }
    }

    private void processWithRetry(ConsumerRecord<String, String> record) throws Exception {
        Exception lastError = null;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                processor.process(record.topic(), record.value());
                return;
            } catch (Exception e) {
                lastError = e;
                log.warn("[MQ] 评价事件处理失败(第{}次) offset={} reason={}",
                        attempt, record.offset(), e.getMessage());
                if (attempt < MAX_RETRIES) {
                    sleepQuietly(300L * attempt);
                }
            }
        }
        if (!streamEventPublisher.sendRaw(dlqTopic, record.key(), record.value())) {
            throw new IllegalStateException("评价事件重试耗尽且写入 DLQ 失败", lastError);
        }
        log.error("[MQ] 评价事件重试耗尽，已转入 DLQ topic={} offset={}", dlqTopic, record.offset());
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void closeQuietly() {
        try {
            if (consumer != null) {
                consumer.close();
            }
        } catch (Exception ignored) {
            // 忽略关闭异常
        }
    }
}
