package com.example.campusrepair.job;

import com.example.campusrepair.config.KbIngestionTaskProperties;
import com.example.campusrepair.service.VectorCleanupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 向量清理补偿任务调度。
 *
 * <p>周期扫描 WAITING（到重试时间）与 heartbeat 超时的 PROCESSING 清理任务，
 * 通过数据库原子抢占后重试 Chroma 删除；失败保留任务并等待下一次重试。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KbVectorCleanupJob {

    private final VectorCleanupService vectorCleanupService;
    private final KbIngestionTaskProperties properties;

    @Scheduled(fixedDelayString = "${app.kb.task.cleanup-fixed-delay-ms:30000}",
            initialDelayString = "${app.kb.task.cleanup-initial-delay-ms:15000}")
    public void scheduledCleanup() {
        if (!properties.isCleanupEnabled()) {
            return;
        }
        try {
            processRetryableTasks();
        } catch (Exception e) {
            log.warn("向量清理任务扫描异常: {}", e.getMessage());
        }
    }

    /** 执行一次清理扫描；public 便于单测与手工触发 */
    public int processRetryableTasks() {
        return vectorCleanupService.processRetryableTasks(properties.getCleanupBatchSize());
    }
}
