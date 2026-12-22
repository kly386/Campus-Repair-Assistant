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
 *
 * <p>清理时机：文档被停用（offline）或删除时由业务侧写入 kb_vector_cleanup_task，
 * Chroma 的派生向量不在此处同步删除，而是交给本任务与 VectorCleanupService 异步补偿，
 * 保证 MySQL 状态先生效、向量最终一致。配置见 KbIngestionTaskProperties 的 cleanup* 字段。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KbVectorCleanupJob {

    private final VectorCleanupService vectorCleanupService;
    private final KbIngestionTaskProperties properties;

    /**
     * 定时清理扫描入口（fixedDelay 由 app.kb.task.cleanup-* 控制）。
     * 开关关闭或扫描异常只记日志，不影响调度器后续触发。
     */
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

    /**
     * 执行一次清理扫描；public 便于单测与手工触发
     *
     * @return 本轮处理（含成功与失败记账）的任务数，上限为 cleanupBatchSize
     * 副作用：更新 kb_vector_cleanup_task 状态，成功时删除对应 Chroma 派生向量
     */
    public int processRetryableTasks() {
        return vectorCleanupService.processRetryableTasks(properties.getCleanupBatchSize());
    }
}
