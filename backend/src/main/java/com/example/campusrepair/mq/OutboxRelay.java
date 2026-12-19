package com.example.campusrepair.mq;

import com.example.campusrepair.entity.MqOutbox;
import com.example.campusrepair.repository.MqOutboxRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Outbox 投递中继：独立后台线程扫描待发送消息并调用 Kafka Producer 同步确认。
 *
 * <p>使用独立线程而不是共享 @Scheduled 调度池，避免 Kafka 抖动阻塞派单/画像等其他定时任务。
 * 发送成功才标记 SENT；失败保留 PENDING 并按指数退避重试，保证消息不丢。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {

    private final MqOutboxRepository outboxRepository;
    private final StreamEventPublisher streamEventPublisher;

    @Value("${app.mq.evaluation.enabled:false}")
    private boolean relayEnabled;

    @Value("${app.mq.outbox.relay-interval-ms:2000}")
    private long relayIntervalMs;

    private volatile boolean running;
    private Thread worker;
    //避免 Kafka 抖动影响派单、画像等其他定时任务。
    @PostConstruct
    public void start() {
        if (!relayEnabled) {
            log.info("[MQ] Outbox 中继未开启（EVALUATION_MQ_ENABLED=false）");
            return;
        }
        running = true;
        worker = new Thread(this::loop, "mq-outbox-relay");
        worker.setDaemon(true);
        worker.start();
        log.info("[MQ] Outbox 中继已启动 intervalMs={}", relayIntervalMs);
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
    }

    private void loop() {
        while (running) {
            try {
                relayOnce();
            } catch (Exception e) {
                // 后台线程内部捕获异常，避免线程退出
                log.warn("[MQ] Outbox 中继异常（忽略，下轮继续）: {}", e.getMessage());
            }
            sleepQuietly(Math.max(500L, relayIntervalMs));
        }
    }

    private void relayOnce() {
        if (!streamEventPublisher.isEnabled()) {
            return;
        }
        //查询待发送消息
        List<MqOutbox> pending = outboxRepository.findPendingDue(LocalDateTime.now());
        for (MqOutbox item : pending) { //同步确认发送
            boolean sent = streamEventPublisher.sendRaw(item.getTopic(), item.getMessageKey(), item.getPayload());
            LocalDateTime now = LocalDateTime.now();
            if (sent) {
                item.setStatus("SENT");
                item.setNextRetryAt(null);
                item.setLastError(null);
                log.info("[MQ] Outbox 消息已确认投递 messageId={} topic={}", item.getMessageId(), item.getTopic());
            } else {
                int retry = item.getRetryCount() == null ? 0 : item.getRetryCount();
                retry++;
                item.setRetryCount(retry);
                item.setLastError("Kafka send failed");
                long backoffSeconds = Math.min(60L, 1L << Math.min(retry, 6));
                item.setNextRetryAt(now.plusSeconds(backoffSeconds));
                log.warn("[MQ] Outbox 投递失败，{} 秒后重试 messageId={} retry={}",
                        backoffSeconds, item.getMessageId(), retry);
            }
            item.setGmtModified(now);
            outboxRepository.save(item);
            if (!sent) {
                // Kafka 暂不可用时保留顺序，先不处理后续消息，下轮再试
                break;
            }
        }
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }
}
