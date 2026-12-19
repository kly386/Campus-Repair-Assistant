package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.KbIngestionTaskProperties;
import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;
import com.example.campusrepair.entity.KbVectorCleanupTask;
import com.example.campusrepair.repository.KbDocumentChunkRepository;
import com.example.campusrepair.repository.KbDocumentRepository;
import com.example.campusrepair.repository.KbVectorCleanupTaskRepository;
import com.example.campusrepair.service.VectorCleanupService;
import com.example.campusrepair.service.rag.ChunkVectorStoreClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 向量清理补偿实现：入队幂等 + 原子抢占 + Chroma 删除失败可重试。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VectorCleanupServiceImpl implements VectorCleanupService {

    private static final String TYPE_OFFLINE = "OFFLINE";
    private static final String TYPE_STALE = "STALE";
    private static final String STATUS_WAITING = "WAITING";
    private static final String STATUS_PROCESSING = "PROCESSING";
    private static final String STATUS_SUCCESS = "SUCCESS";
    private static final String STATUS_FAILED = "FAILED";
    private static final int DEFAULT_MAX_RETRY = 5;

    private final KbDocumentRepository documentRepository;
    private final KbDocumentChunkRepository chunkRepository;
    private final KbVectorCleanupTaskRepository cleanupTaskRepository;
    private final ChunkVectorStoreClient chunkVectorStoreClient;
    private final KbIngestionTaskProperties properties;
    private final VectorCleanupTxService cleanupTxService;

    @Override
    @Transactional
    public KbVectorCleanupTask enqueueOfflineCleanup(Long documentId) {
        if (documentId == null) {
            return null;
        }
        KbDocument document = documentRepository.findById(documentId).orElse(null);
        if (document == null) {
            return null;
        }
        String key = "cleanup:doc:" + documentId + ":offline";
        Set<String> ids = collectOfflineVectorIds(document);
        String payload = joinIds(ids);
        Optional<KbVectorCleanupTask> existingOpt = cleanupTaskRepository.findByIdempotencyKey(key);
        if (existingOpt.isPresent()) {
            KbVectorCleanupTask existing = existingOpt.get();
            existing.setCleanupType(TYPE_OFFLINE);
            if (payload != null && !payload.isBlank()) {
                existing.setPayload(payload);
            }
            if (STATUS_FAILED.equals(upper(existing.getTaskStatus()))
                    || STATUS_SUCCESS.equals(upper(existing.getTaskStatus()))) {
                existing.setTaskStatus(STATUS_WAITING);
                existing.setWorkerId(null);
                existing.setRetryCount(0);
                existing.setNextRetryAt(LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS));
                existing.setErrorMessage(null);
                existing.setFinishTime(null);
            }
            return cleanupTaskRepository.save(existing);
        }
        KbVectorCleanupTask candidate = newTask(documentId, TYPE_OFFLINE, key, payload);
        try {
            return cleanupTaskRepository.saveAndFlush(candidate);
        } catch (DataIntegrityViolationException e) {
            return cleanupTaskRepository.findByIdempotencyKey(key).orElse(null);
        }
    }

    @Override
    @Transactional
    public KbVectorCleanupTask enqueueStaleCleanup(Long documentId, String idempotencyKey,
                                                   Collection<String> vectorIds) {
        if (documentId == null || idempotencyKey == null || idempotencyKey.isBlank()
                || vectorIds == null || vectorIds.isEmpty()) {
            return null;
        }
        if (!chunkVectorStoreClient.enabled()) {
            return null;
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String id : vectorIds) {
            if (id != null && !id.isBlank()) {
                unique.add(id);
            }
        }
        if (unique.isEmpty()) {
            return null;
        }
        Optional<KbVectorCleanupTask> existing = cleanupTaskRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }
        KbVectorCleanupTask candidate = newTask(documentId, TYPE_STALE, idempotencyKey, joinIds(unique));
        try {
            return cleanupTaskRepository.saveAndFlush(candidate);
        } catch (DataIntegrityViolationException e) {
            return cleanupTaskRepository.findByIdempotencyKey(idempotencyKey).orElse(null);
        }
    }

    @Override
    public boolean processTask(Long taskId) {
        if (taskId == null) {
            return false;
        }
        String workerId = newWorkerId();
        LocalDateTime now = LocalDateTime.now();
        if (cleanupTaskRepository.claimWaiting(taskId, workerId, now) != 1) {
            return false;
        }
        KbVectorCleanupTask task = cleanupTaskRepository.findById(taskId).orElse(null);
        if (task == null) {
            return false;
        }
        return executeClaimed(task, workerId);
    }

    @Override
    public int processPendingForDocument(Long documentId) {
        if (documentId == null) {
            return 0;
        }
        List<KbVectorCleanupTask> waiting = cleanupTaskRepository
                .findByDocumentIdAndTaskStatusOrderByIdAsc(documentId, STATUS_WAITING);
        if (waiting == null || waiting.isEmpty()) {
            return 0;
        }
        int processed = 0;
        for (KbVectorCleanupTask task : waiting) {
            if (task == null || task.getId() == null) {
                continue;
            }
            if (processTask(task.getId())) {
                processed++;
            }
        }
        return processed;
    }

    @Override
    public void purgeDocumentVectors(KbDocument document) {
        if (document == null || document.getId() == null || !chunkVectorStoreClient.enabled()) {
            return;
        }
        Set<String> ids = collectOfflineVectorIds(document);
        if (ids.isEmpty()) {
            return;
        }
        if (!chunkVectorStoreClient.ensureCollection()) {
            throw new IllegalStateException("向量集合不可用，无法永久删除文档");
        }
        if (!chunkVectorStoreClient.deleteIds(ids)) {
            throw new IllegalStateException("向量删除失败，文档记录和原始文件已保留");
        }
    }

    @Override
    public int processRetryableTasks(int limit) {
        int bounded = Math.max(1, limit);
        LocalDateTime now = LocalDateTime.now();
        long timeoutMs = Math.max(1000L, properties.getHeartbeatTimeoutMs());
        LocalDateTime staleBefore = now.minusNanos(timeoutMs * 1_000_000L);
        List<KbVectorCleanupTask> candidates = cleanupTaskRepository.findRetryable(now, staleBefore);
        if (candidates == null || candidates.isEmpty()) {
            return 0;
        }
        int processed = 0;
        for (KbVectorCleanupTask task : candidates) {
            if (processed >= bounded) {
                break;
            }
            if (task == null || task.getId() == null) {
                continue;
            }
            String workerId = newWorkerId();
            boolean claimed;
            String status = upper(task.getTaskStatus());
            if (STATUS_WAITING.equals(status)) {
                claimed = cleanupTaskRepository.claimWaiting(task.getId(), workerId, now) == 1;
            } else if (STATUS_PROCESSING.equals(status)) {
                claimed = cleanupTaskRepository.claimStaleForRetry(task.getId(), workerId, now, staleBefore) == 1;
                if (!claimed) {
                    cleanupTaskRepository.exhaustStale(task.getId(), now, staleBefore,
                            "清理任务 heartbeat 超时且超过最大重试次数");
                    continue;
                }
            } else {
                continue;
            }
            if (!claimed) {
                continue;
            }
            KbVectorCleanupTask claimedTask = cleanupTaskRepository.findById(task.getId()).orElse(null);
            if (claimedTask == null) {
                continue;
            }
            processed++;
            executeClaimed(claimedTask, workerId);
        }
        return processed;
    }

    // -------------------------------------------------------------- 内部实现

    private boolean executeClaimed(KbVectorCleanupTask task, String workerId) {
        Set<String> ids = parseIds(task.getPayload());
        try {
            if (!chunkVectorStoreClient.enabled()) {
                return completeSuccess(task, workerId, Set.of());
            }
            if (!chunkVectorStoreClient.ensureCollection()) {
                recordFailure(task, workerId, "Chroma collection unavailable");
                return false;
            }
            if (!ids.isEmpty() && !chunkVectorStoreClient.deleteIds(ids)) {
                recordFailure(task, workerId, "Chroma deleteIds failed");
                return false;
            }
            return completeSuccess(task, workerId, ids);
        } catch (Exception e) {
            String reason = "向量清理异常: " + (e.getMessage() == null
                    ? e.getClass().getSimpleName() : e.getMessage());
            log.warn("向量清理失败 taskId={} documentId={}: {}", task.getId(), task.getDocumentId(), reason);
            try {
                cleanupTxService.recordFailure(task.getId(), workerId, reason);
            } catch (Exception recordError) {
                log.warn("清理任务失败状态保存失败 taskId={}: {}", task.getId(), recordError.getMessage());
            }
            return false;
        }
    }

    private boolean completeSuccess(KbVectorCleanupTask task, String workerId, Set<String> ids) {
        boolean ok = cleanupTxService.completeSuccess(task.getId(), task.getDocumentId(), workerId, ids);
        if (ok) {
            log.info("向量清理完成 taskId={} documentId={} ids={}",
                    task.getId(), task.getDocumentId(), ids.size());
        }
        return ok;
    }

    private void recordFailure(KbVectorCleanupTask task, String workerId, String reason) {
        cleanupTxService.recordFailure(task.getId(), workerId, reason);
        log.warn("向量清理失败，等待重试 taskId={} documentId={} reason={}",
                task.getId(), task.getDocumentId(), reason);
    }

    private Set<String> collectOfflineVectorIds(KbDocument document) {
        Set<String> ids = new LinkedHashSet<>();
        List<KbDocumentChunk> chunks = chunkRepository.findByDocumentIdOrderByChunkIndexAsc(document.getId());
        if (chunks == null) {
            return ids;
        }
        for (KbDocumentChunk chunk : chunks) {
            if (chunk == null) {
                continue;
            }
            if (chunk.getVectorId() != null && !chunk.getVectorId().isBlank()) {
                ids.add(chunk.getVectorId());
            }
            if (chunk.getId() != null) {
                String model = chunk.getModelVersion() != null && !chunk.getModelVersion().isBlank()
                        ? chunk.getModelVersion() : document.getModelVersion();
                if (model != null && !model.isBlank()) {
                    ids.add("kbdoc:" + chunk.getId() + ":" + model);
                }
            }
        }
        return ids;
    }

    private KbVectorCleanupTask newTask(Long documentId, String type, String key, String payload) {
        KbVectorCleanupTask task = new KbVectorCleanupTask();
        task.setDocumentId(documentId);
        task.setCleanupType(type);
        task.setIdempotencyKey(key);
        task.setPayload(payload);
        task.setTaskStatus(STATUS_WAITING);
        task.setRetryCount(0);
        task.setMaxRetry(DEFAULT_MAX_RETRY);
        // DATETIME(0) 会四舍五入小数秒，直接写 LocalDateTime.now() 可能把可立即重试的任务推到下一秒。
        task.setNextRetryAt(LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS));
        return task;
    }

    private String joinIds(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return null;
        }
        return String.join("\n", ids);
    }

    private Set<String> parseIds(String payload) {
        Set<String> ids = new LinkedHashSet<>();
        if (payload == null || payload.isBlank()) {
            return ids;
        }
        for (String line : payload.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                ids.add(trimmed);
            }
        }
        return ids;
    }

    private String newWorkerId() {
        String host = System.getenv("HOSTNAME");
        if (host == null || host.isBlank()) {
            host = "local";
        }
        return "kb-cleanup:" + host + ":" + UUID.randomUUID();
    }

    private String upper(String value) {
        return value == null ? "" : value.toUpperCase(Locale.ROOT);
    }
}
