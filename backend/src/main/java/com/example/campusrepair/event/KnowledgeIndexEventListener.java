package com.example.campusrepair.event;

import com.example.campusrepair.service.KnowledgeIndexService;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 知识变更 → 向量索引自动重建监听器
 *
 * @Description 监听 KnowledgeChangedEvent（AFTER_COMMIT：读到的一定是已落库的
 *              审核/下线/删除结果），在单线程池里串行触发全量重建：
 *              1. 不阻塞管理员的 HTTP 请求（重建在后台线程执行）；
 *              2. 变更风暴自动合并——重建期间的新事件只追加一轮"补重建"，
 *                 不会排队 N 个重复任务；
 *              3. 重建失败由索引层标记状态并降级 LIKE，不把半成品索引当正常结果。
 * @Author 闵娟
 * @Date 2026-12-01
 * @Version 1.1
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class KnowledgeIndexEventListener {

    private final KnowledgeIndexService knowledgeIndexService;

    private final com.example.campusrepair.service.KnowledgeRetrievalService knowledgeRetrievalService;

    /** 重建串行执行，避免并发重建互相覆盖缓存快照 */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "knowledge-index-rebuild");
        t.setDaemon(true);
        return t;
    });

    /** true = 已有重建排队或进行中；后续事件只置位不重复提交任务 */
    private final AtomicBoolean pending = new AtomicBoolean(false);

    /**
     * 知识变更后触发索引重建调度。
     * 事件以 AFTER_COMMIT 相位送达：事务提交后才执行，回滚则不投递，
     * 因此监听器读到的一定是已落库的审核/下线/删除最终状态。
     * 实际重建由 scheduleRebuild 合并调度到后台单线程，不阻塞管理员 HTTP 请求。
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onKnowledgeChanged(KnowledgeChangedEvent event) {
        log.info("知识条目 {} {} 已提交，触发向量索引重建", event.knowledgeId(), event.action());
        scheduleRebuild();
    }

    /**
     * 应用就绪后全量同步 Chroma 向量库（与内存缓存并行的第二套索引）。
     * 异步提交到同一单线程池执行，不阻塞启动流程；Chroma 未启用时内部直接跳过。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void syncChromaOnStartup() {
        try {
            executor.execute(() -> {
                try {
                    logChromaSyncResult(knowledgeRetrievalService.syncChromaIndex());
                } catch (Exception e) {
                    log.warn("initial Chroma sync failed: {}", e.getMessage());
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("应用正在关闭，启动时 Chroma 同步已跳过");
        }
    }

    /** 按 enabled/success 分支记录 Chroma 同步结果，区分"未启用跳过"与"同步失败"两种日志口径 */
    private void logChromaSyncResult(Map<String, Object> result) {
        if (!Boolean.TRUE.equals(result.get("enabled"))) {
            log.info("Chroma 未启用，跳过索引同步");
            return;
        }
        if (Boolean.TRUE.equals(result.get("success"))) {
            log.info("Chroma 索引同步完成：synced={}, totalApproved={}, staleRemoved={}",
                    result.get("synced"), result.get("totalApproved"), result.get("staleRemoved"));
        } else {
            log.warn("Chroma index sync incomplete: {}", result.get("message"));
        }
    }

    /** 合并突发变更：任务循环里反复消费标记位，直到没有新请求为止 */
    private void scheduleRebuild() {
        if (!pending.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                while (pending.compareAndSet(true, false)) {
                    try {
                        knowledgeIndexService.rebuild();
                    } catch (Exception e) {
                        log.warn("knowledge index rebuild failed: {}", e.getMessage());
                    }
                    try {
                        logChromaSyncResult(knowledgeRetrievalService.syncChromaIndex());
                    } catch (Exception e) {
                        log.warn("chroma sync failed (ignored): {}", e.getMessage());
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            pending.set(false);
            log.warn("应用正在关闭，本次索引重建已跳过");
        }
    }

    /** 应用关闭时中断后台重建线程；此时提交任务会抛 RejectedExecutionException，由调用方兜底 */
    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
