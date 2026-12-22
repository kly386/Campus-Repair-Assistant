package com.example.campusrepair.job;

import com.example.campusrepair.config.KbIngestionTaskProperties;
import com.example.campusrepair.entity.KbIngestionTask;
import com.example.campusrepair.repository.KbIngestionTaskRepository;
import com.example.campusrepair.service.DocumentIndexService;
import com.example.campusrepair.service.KnowledgeDocumentIngestionService;
import com.example.campusrepair.service.impl.IngestionTaskKeys;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 文档入库任务恢复扫描。
 *
 * <p>启动后及固定间隔扫描 heartbeat 超时的 PROCESSING 任务：
 * 未超过 max_retry 的通过数据库原子条件更新抢占并重新投递执行；
 * 超过最大重试的原子标记 FAILED 终态，不再恢复。
 * 多实例同时扫描时只有抢到行的一方会执行。</p>
 *
 * <p>恢复的依据是 kb_ingestion_task.heartbeat：解析/索引执行者在阶段切换时调用 touchHeartbeat
 * 续期，进程崩溃或卡死后 heartbeat 停滞超过 app.kb.task.heartbeat-timeout-ms 即被本任务接管。
 * 抢占成功会生成新的 worker_id 并重新投递（解析走 KnowledgeDocumentIngestionService，
 * 索引走 DocumentIndexService），投递失败也不回滚——任务保持新 PROCESSING，下轮仍可再恢复。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KbIngestionTaskRecoveryJob {

    private final KbIngestionTaskRepository taskRepository;
    private final KbIngestionTaskProperties properties;
    private final DocumentIndexService documentIndexService;
    private final KnowledgeDocumentIngestionService ingestionService;

    /**
     * 定时恢复扫描入口（fixedDelay 由 app.kb.task.recovery-* 控制）。
     * 开关关闭或扫描异常只记日志，不影响调度器后续触发。
     */
    @Scheduled(fixedDelayString = "${app.kb.task.recovery-fixed-delay-ms:60000}",
            initialDelayString = "${app.kb.task.recovery-initial-delay-ms:10000}")
    public void scheduledRecovery() {
        if (!properties.isRecoveryEnabled()) {
            return;
        }
        try {
            recoverStaleTasks();
        } catch (Exception e) {
            log.warn("文档入库任务恢复扫描异常: {}", e.getMessage());
        }
    }

    /**
     * 执行一次恢复扫描；public 便于单元测试与手工触发。
     *
     * <p>对每个心跳超时的 PROCESSING 任务：先尝试 claimStaleForRecovery 原子抢占
     * （条件含 staleBefore，防止多实例重复恢复），抢到则按任务类型重新投递；
     * 抢不到再尝试 exhaustStale，达到最大重试次数的原子标记 FAILED 终态。
     *
     * @return 本轮成功抢占并投递的任务数
     */
    public int recoverStaleTasks() {
        LocalDateTime now = LocalDateTime.now();
        long timeoutMs = Math.max(1000L, properties.getHeartbeatTimeoutMs());
        LocalDateTime staleBefore = now.minusNanos(timeoutMs * 1_000_000L);
        List<KbIngestionTask> candidates = taskRepository.findStaleProcessing(staleBefore);
        if (candidates == null || candidates.isEmpty()) {
            return 0;
        }
        int recovered = 0;
        for (KbIngestionTask task : candidates) {
            if (task == null || task.getId() == null) {
                continue;
            }
            String workerId = newWorkerId();
            // 原子抢占（带 staleBefore 条件）：抢到=1 才由当前实例恢复；失败说明他人已恢复或状态已变
            int claimed = taskRepository.claimStaleForRecovery(task.getId(), workerId, now, staleBefore);
            if (claimed == 1) {
                recovered++;
                log.warn("发现 heartbeat 超时任务，已原子抢占恢复 taskId={} documentId={} worker={}",
                        task.getId(), task.getDocumentId(), workerId);
                try {
                    dispatch(task, workerId);
                } catch (Exception e) {
                    // 任务已置为新的 PROCESSING + heartbeat，后续超时仍可再次恢复
                    log.warn("恢复任务投递失败 taskId={}: {}", task.getId(), e.getMessage());
                }
                continue;
            }
            int exhausted = taskRepository.exhaustStale(task.getId(), now, staleBefore,
                    "任务 heartbeat 超时且超过最大重试次数，进入终态不再恢复");
            if (exhausted == 1) {
                log.warn("任务 heartbeat 超时且超过最大重试次数，标记 FAILED 终态 taskId={} documentId={}",
                        task.getId(), task.getDocumentId());
            }
        }
        return recovered;
    }

    /** 按任务类型分发：解析类走入库服务，其余（索引类）走索引服务，复用各自的执行器 */
    private void dispatch(KbIngestionTask task, String workerId) {
        if (isParseTask(task)) {
            ingestionService.submitRecoveredTask(task.getId(), workerId);
        } else {
            documentIndexService.submitRecoveredTask(task.getId(), workerId);
        }
    }

    /**
     * 判断是否解析类任务：优先看 stage（PARSE/CHUNK），
     * 缺失时回退幂等键前缀（parse:/upload:），其余视为索引任务。
     */
    private boolean isParseTask(KbIngestionTask task) {
        String stage = task.getStage() == null ? "" : task.getStage().toUpperCase(Locale.ROOT);
        if ("PARSE".equals(stage) || "CHUNK".equals(stage)) {
            return true;
        }
        String key = task.getIdempotencyKey();
        return key != null && (key.startsWith("parse:") || key.startsWith("upload:"));
    }

    /** 恢复专用执行者标识：kb-recovery:主机名:随机数，抢占成功后覆盖原 worker_id */
    private String newWorkerId() {
        String host = System.getenv("HOSTNAME");
        if (host == null || host.isBlank()) {
            host = "local";
        }
        return "kb-recovery:" + host + ":" + UUID.randomUUID();
    }
}
