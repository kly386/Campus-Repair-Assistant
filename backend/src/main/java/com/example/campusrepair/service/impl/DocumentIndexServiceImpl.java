package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.RagProperties;
import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;
import com.example.campusrepair.entity.KbIngestionTask;
import com.example.campusrepair.repository.KbDocumentChunkRepository;
import com.example.campusrepair.repository.KbDocumentRepository;
import com.example.campusrepair.repository.KbIngestionTaskRepository;
import com.example.campusrepair.service.DocumentIndexService;
import com.example.campusrepair.service.DocumentPublishService;
import com.example.campusrepair.service.DocumentPublishService.PublishResult;
import com.example.campusrepair.service.DocumentPublishService.PublishStatus;
import com.example.campusrepair.service.EmbeddingService;
import com.example.campusrepair.service.EmbeddingService.BatchResult;
import com.example.campusrepair.service.EmbeddingService.Failure;
import com.example.campusrepair.service.EmbeddingService.ItemResult;
import com.example.campusrepair.service.VectorCleanupService;
import com.example.campusrepair.service.rag.ChunkVectorStoreClient;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 文档索引实现。
 *
 * <p>发布条件：所有已启用通道都 READY 或 SKIPPED。Chroma 未启用时向量通道记 SKIPPED；
 * BM25 由 MySQL 分块表在检索期计算，启用即 READY、关闭即 SKIPPED，无独立写入步骤。</p>
 *
 * <p>幂等与并发：任务通过 idempotency_key 唯一索引防重复；真正执行前用 MySQL 原子条件更新抢占；
 * 执行期间带 worker_id 更新 heartbeat；READY 且 content_hash/model_version 未变化的 chunk 跳过。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentIndexServiceImpl implements DocumentIndexService {

    private static final String CHUNK_ACTIVE = "ACTIVE";
    private static final String CHUNK_DELETED = "DELETED";
    private static final String REVIEW_APPROVED = "APPROVED";
    private static final String STATUS_READY = "READY";
    private static final String STATUS_FAILED = "FAILED";
    private static final String STATUS_SKIPPED = "SKIPPED";
    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_WAITING = "WAITING";
    private static final String STATUS_PROCESSING = "PROCESSING";
    private static final String STATUS_SUCCESS = "SUCCESS";
    private static final String DOC_INDEXING = "INDEXING";
    private static final String DOC_INDEX_FAILED = "INDEX_FAILED";
    private static final String DOC_PUBLISHED = "PUBLISHED";
    private static final int EMBED_BATCH_SIZE = 32;
    private static final int MAX_ERROR_LENGTH = 500;

    private final KbDocumentRepository documentRepository;
    private final KbDocumentChunkRepository chunkRepository;
    private final KbIngestionTaskRepository taskRepository;
    private final EmbeddingService embeddingService;
    private final ChunkVectorStoreClient chunkVectorStoreClient;
    private final RagProperties ragProperties;
    private final DocumentPublishService documentPublishService;
    private final VectorCleanupService vectorCleanupService;

    private final AtomicInteger threadSeq = new AtomicInteger(1);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "kb-doc-index-" + threadSeq.getAndIncrement());
        thread.setDaemon(true);
        return thread;
    });

/** 应用关闭时立即终止索引线程池；未完成任务由 heartbeat 超时 + 恢复任务补偿。 */
    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    // -------------------------------------------------------------- 提交入口

/** 提交普通索引任务（仅 INDEXING 文档，或可重试的终态任务）。 */
    @Override
    public KbIngestionTask submitIndex(Long documentId) {
        return submit(documentId, false);
    }

/** 提交重建索引任务（仅当前已发布版本允许）。 */
    @Override
    public KbIngestionTask submitReindex(Long documentId) {
        return submit(documentId, true);
    }

/** 手动重试索引：把 INDEX_FAILED 文档拨回 INDEXING（或保留 INDEXING），重置失败任务计数后重新提交。 */
    @Override
    public KbIngestionTask retryIndex(Long documentId) {
        KbDocument document = documentRepository.findById(documentId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "文档不存在: " + documentId));
        String status = upper(document.getDocumentStatus());
        if (DOC_INDEX_FAILED.equals(status)) {
            document.setDocumentStatus(DOC_INDEXING);
            document.setLockVersion(document.getLockVersion() == null ? 1 : document.getLockVersion() + 1);
            documentRepository.save(document);
        } else if (!DOC_INDEXING.equals(status)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "当前文档状态不支持重试索引");
        }

        List<KbDocumentChunk> approved = approvedChunks(loadVersionChunks(document));
        if (approved.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "没有可索引的已审核分块");
        }
        String key = IngestionTaskKeys.indexKey(document, approved);
        taskRepository.findByIdempotencyKey(key).ifPresent(task -> {
            if (STATUS_FAILED.equals(upper(task.getTaskStatus()))) {
                task.setRetryCount(0);
                taskRepository.save(task);
            }
        });
        return submitIndex(documentId);
    }

/** 索引任务统一提交入口：校验文档状态、按幂等键建/复用任务，必要时把终态任务重置为 WAITING 并丢进后台执行器。 */
    private KbIngestionTask submit(Long documentId, boolean reindex) {
        if (documentId == null) {
            return null;
        }
        KbDocument document = documentRepository.findById(documentId).orElse(null);
        if (document == null) {
            log.warn("文档不存在，跳过提交索引 documentId={}", documentId);
            return null;
        }
        String docStatus = upper(document.getDocumentStatus());
        if (reindex) {
            if (!DOC_PUBLISHED.equals(docStatus) || !Boolean.TRUE.equals(document.getCurrentVersionFlag())) {
                log.warn("仅已发布当前版本允许重建索引，忽略提交 documentId={} status={} current={}",
                        documentId, docStatus, document.getCurrentVersionFlag());
                return null;
            }
        } else if (!DOC_INDEXING.equals(docStatus)) {
            log.warn("仅 INDEXING 文档允许提交索引，忽略提交 documentId={} status={}", documentId, docStatus);
            return null;
        }
        List<KbDocumentChunk> approved = approvedChunks(loadVersionChunks(document));
        String key = IngestionTaskKeys.indexKey(document, approved);
        KbIngestionTask task = taskRepository.findByIdempotencyKey(key).orElse(null);
        boolean shouldDispatch = false;
        if (task == null) {
            KbIngestionTask candidate = newTask(document.getId(), key, approved.size());
            try {
                task = taskRepository.saveAndFlush(candidate);
                shouldDispatch = true;
                log.info("提交文档索引任务 documentId={} taskId={} key={} reindex={}",
                        documentId, task.getId(), key, reindex);
            } catch (DataIntegrityViolationException e) {
                // 唯一键冲突：并发提交者已创建同一任务，返回已有任务，绝不向前端抛 500
                task = taskRepository.findByIdempotencyKey(key).orElse(null);
                if (task == null) {
                    log.warn("索引任务唯一键冲突但未查询到已有任务 documentId={} key={}", documentId, key);
                    return null;
                }
                log.info("索引任务并发提交冲突，复用已有任务 documentId={} taskId={}", documentId, task.getId());
            }
        } else {
            String status = upper(task.getTaskStatus());
            if (STATUS_WAITING.equals(status)) {
                shouldDispatch = true;
            } else if (STATUS_PROCESSING.equals(status)) {
                log.info("索引任务正在执行，忽略重复提交 documentId={} taskId={}", documentId, task.getId());
            } else if (STATUS_SUCCESS.equals(status) || STATUS_FAILED.equals(status)) {
                // 普通 submitIndex 不重置 SUCCESS 任务；仅失败且未超重试次数允许重试；reindex 允许手动重置
                boolean manualRetry = reindex
                        || (STATUS_SUCCESS.equals(status) && DOC_INDEXING.equals(docStatus))
                        || (STATUS_FAILED.equals(status)
                            && (task.getRetryCount() == null || task.getRetryCount() < maxRetry(task)));
                if (manualRetry) {
                    int reset = taskRepository.resetToWaiting(task.getId(), LocalDateTime.now());
                    if (reset == 1) {
                        task.setTaskStatus(STATUS_WAITING);
                        task.setWorkerId(null);
                        task.setRetryCount(0);
                        task.setErrorMessage(null);
                        task.setFinishTime(null);
                        shouldDispatch = true;
                        log.info("重置终态索引任务为 WAITING documentId={} taskId={} reindex={}",
                                documentId, task.getId(), reindex);
                    }
                } else {
                    log.info("索引任务未超过最大重试次数或已成功，忽略重复提交 documentId={} taskId={} status={}",
                            documentId, task.getId(), status);
                }
            }
        }
        if (shouldDispatch && task != null && task.getId() != null) {
            final Long taskId = task.getId();
            executor.submit(() -> runTaskById(taskId));
        }
        return task;
    }

/** 调度/恢复用：按已有 taskId + workerId 在后台恢复 PROCESSING 任务，不重新抢占。 */
    @Override
    public void submitRecoveredTask(Long taskId, String workerId) {
        if (taskId == null || workerId == null) {
            return;
        }
        executor.submit(() -> executeRecoveredTask(taskId, workerId));
    }

    // -------------------------------------------------------------- 同步/异步执行

/** 同步索引入口：校验文档状态 → 建/复用任务 → claimWaiting 抢占 → 执行任务并返回是否发布成功。 */
    @Override
    public boolean indexDocument(Long documentId) {
        KbDocument document = documentRepository.findById(documentId).orElse(null);
        if (document == null) {
            log.warn("文档不存在，跳过索引 documentId={}", documentId);
            return false;
        }
        String status = upper(document.getDocumentStatus());
        if (!DOC_INDEXING.equals(status) && !DOC_PUBLISHED.equals(status)) {
            log.info("文档状态 {} 无需索引 documentId={}", status, documentId);
            return DOC_PUBLISHED.equals(status);
        }
        if (DOC_PUBLISHED.equals(status) && !Boolean.TRUE.equals(document.getCurrentVersionFlag())) {
            log.info("文档非当前版本，无需重建索引 documentId={}", documentId);
            return false;
        }
        List<KbDocumentChunk> versionChunks = loadVersionChunks(document);
        List<KbDocumentChunk> approved = approvedChunks(versionChunks);
        String key = IngestionTaskKeys.indexKey(document, approved);
        KbIngestionTask task = findOrCreateTask(document, key, approved.size());
        String workerId = newWorkerId("index");
        int claimed = taskRepository.claimWaiting(task.getId(), workerId, LocalDateTime.now(), "EMBED");
        if (claimed != 1) {
            log.info("索引任务未被当前执行者抢占，可能已被其他实例处理 documentId={} taskId={}",
                    documentId, task.getId());
            return false;
        }
        task.setTaskStatus(STATUS_PROCESSING);
        task.setWorkerId(workerId);
        return executeTask(task, workerId, document, versionChunks, approved);
    }

/** 后台执行器运行任务：重新读库确认 WAITING 并抢占，文档不存在或被抢先时直接返回/记失败。 */
    private void runTaskById(Long taskId) {
        KbIngestionTask task = taskRepository.findById(taskId).orElse(null);
        if (task == null) {
            return;
        }
        if (!STATUS_WAITING.equals(upper(task.getTaskStatus()))) {
            return;
        }
        String workerId = newWorkerId("index");
        if (taskRepository.claimWaiting(taskId, workerId, LocalDateTime.now(), "EMBED") != 1) {
            log.info("索引任务抢占失败（被其他执行者抢先） taskId={}", taskId);
            return;
        }
        task.setTaskStatus(STATUS_PROCESSING);
        task.setWorkerId(workerId);
        KbDocument document = documentRepository.findById(task.getDocumentId()).orElse(null);
        if (document == null) {
            finishFailure(task, workerId, "文档不存在，无法执行索引", "EMBED", 0);
            return;
        }
        List<KbDocumentChunk> versionChunks = loadVersionChunks(document);
        executeTask(task, workerId, document, versionChunks, approvedChunks(versionChunks));
    }

/** 恢复执行 PROCESSING 任务：校验任务仍为 PROCESSING 且 workerId 归属当前执行者后继续执行。 */
    private void executeRecoveredTask(Long taskId, String workerId) {
        KbIngestionTask task = taskRepository.findById(taskId).orElse(null);
        if (task == null || !STATUS_PROCESSING.equals(upper(task.getTaskStatus()))) {
            return;
        }
        if (!Objects.equals(workerId, task.getWorkerId())) {
            log.info("恢复任务 worker_id 不匹配，放弃执行 taskId={} expected={} actual={}",
                    taskId, workerId, task.getWorkerId());
            return;
        }
        KbDocument document = documentRepository.findById(task.getDocumentId()).orElse(null);
        if (document == null) {
            finishFailure(task, workerId, "文档不存在，无法恢复索引", "EMBED", 0);
            return;
        }
        List<KbDocumentChunk> versionChunks = loadVersionChunks(document);
        executeTask(task, workerId, document, versionChunks, approvedChunks(versionChunks));
    }

/** 按幂等键找任务，没有则创建；并发唯一键冲突时回读已创建的任务。 */
    private KbIngestionTask findOrCreateTask(KbDocument document, String key, int totalChunks) {
        Optional<KbIngestionTask> existing = taskRepository.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            return existing.get();
        }
        KbIngestionTask candidate = newTask(document.getId(), key, totalChunks);
        try {
            return taskRepository.saveAndFlush(candidate);
        } catch (DataIntegrityViolationException e) {
            return taskRepository.findByIdempotencyKey(key).orElseThrow(() -> e);
        }
    }

/**
     * 核心索引执行：判定索引/重建模式，写入向量与 BM25 状态，校验全部 READY/SKIPPED 后调发布事务；
     * 任一步失败写失败状态和原因，权限/心跳丢失则放弃写入避免覆盖接管者。
     */
    private boolean executeTask(KbIngestionTask task, String workerId, KbDocument document,
                                List<KbDocumentChunk> versionChunks, List<KbDocumentChunk> approved) {
        String status = upper(document.getDocumentStatus());
        boolean reindex;
        if (DOC_INDEXING.equals(status)) {
            reindex = false;
        } else if (DOC_PUBLISHED.equals(status) && Boolean.TRUE.equals(document.getCurrentVersionFlag())) {
            reindex = true;
        } else {
            log.info("文档状态 {} 不可索引发布，任务置失败 documentId={} taskId={}",
                    status, document.getId(), task.getId());
            finishFailure(task, workerId, "文档状态 " + status + " 不可索引发布", "EMBED", 0);
            return false;
        }
        if (approved.isEmpty()) {
            finishFailure(task, workerId, "没有已审核通过的分块，拒绝发布", "EMBED", 0);
            return false;
        }
        try {
            if (!touchHeartbeat(task, workerId, "EMBED", 20, 0)) {
                throw new OwnershipLostException();
            }
            String bm25Status = ragProperties.isBm25Enabled() ? STATUS_READY : STATUS_SKIPPED;
            boolean vectorReady = indexVectors(document, task, workerId, approved);
            for (KbDocumentChunk chunk : approved) {
                chunk.setBm25IndexStatus(bm25Status);
            }
            chunkRepository.saveAll(approved);

            boolean allReady = approved.stream().allMatch(chunk ->
                    readyOrSkipped(chunk.getVectorIndexStatus()) && readyOrSkipped(chunk.getBm25IndexStatus()));
            if (!vectorReady || !allReady) {
                finishFailure(task, workerId, failureReason(approved, "索引未全部就绪，文档暂不发布"),
                        "VECTOR_INDEX", 70);
                return false;
            }
            if (!touchHeartbeat(task, workerId, "VECTOR_INDEX", 90, approved.size())) {
                throw new OwnershipLostException();
            }
            // 发布/版本切换在数据库事务内完成；旧版本向量仅在新版本发布成功后由清理任务删除
            PublishResult result = reindex
                    ? documentPublishService.publishReindex(document.getId(), task.getId(), workerId)
                    : documentPublishService.publishVersion(document.getId(), task.getId(), workerId);
            if (result == null || !result.success()) {
                PublishStatus publishStatus = result == null ? PublishStatus.FAILED : result.status();
                String message = result == null || result.message() == null
                        ? "文档发布失败" : result.message();
                log.warn("文档发布未成功 documentId={} taskId={} status={} message={}",
                        document.getId(), task.getId(), publishStatus, message);
                if (publishStatus != PublishStatus.OWNERSHIP_LOST) {
                    finishFailure(task, workerId, message, "VECTOR_INDEX", 90);
                }
                return false;
            }
            markTaskSuccess(task, approved.size());
            applyPublishedState(document, result, approved.size());
            log.info("文档索引完成并发布 documentId={} chunks={} bm25={} vector={} status={}",
                    document.getId(), approved.size(), bm25Status,
                    chunkVectorStoreClient.enabled() ? STATUS_READY : STATUS_SKIPPED,
                    result.status());
            try {
                vectorCleanupService.processPendingForDocument(document.getId());
            } catch (Exception cleanupError) {
                log.warn("文档向量清理立即执行失败，等待调度重试 documentId={}: {}",
                        document.getId(), cleanupError.getMessage());
            }
            return true;
        } catch (OwnershipLostException e) {
            log.warn("索引任务 heartbeat 续期失败，任务已被其他执行者接管 documentId={} taskId={}",
                    document.getId(), task.getId());
            return false;
        } catch (Exception e) {
            String reason = "索引执行异常: " + (e.getMessage() == null
                    ? e.getClass().getSimpleName() : e.getMessage());
            for (KbDocumentChunk chunk : approved) {
                String chunkStatus = upper(chunk.getVectorIndexStatus());
                if (!STATUS_READY.equals(chunkStatus) && !STATUS_SKIPPED.equals(chunkStatus)) {
                    chunk.setVectorIndexStatus(STATUS_FAILED);
                    chunk.setVectorIndexError(IngestionTaskKeys.truncate(reason, MAX_ERROR_LENGTH));
                }
            }
            try {
                chunkRepository.saveAll(approved);
            } catch (Exception saveError) {
                log.warn("索引失败状态保存失败 documentId={}: {}", document.getId(), saveError.getMessage());
            }
            finishFailure(task, workerId, reason, "VECTOR_INDEX", task.getProgress() == null ? 0 : task.getProgress());
            log.warn("文档索引执行异常 documentId={} taskId={}: {}", document.getId(), task.getId(), e.getMessage());
            return false;
        }
    }

    // -------------------------------------------------------------- 向量写入

    /**
     * 写入向量通道。已 READY 且 content_hash/model_version/vector_id 未变化的分块直接跳过；
     * 只对失败/未完成 chunk 重新嵌入与写入。
     */
    private boolean indexVectors(KbDocument document, KbIngestionTask task, String workerId,
                                 List<KbDocumentChunk> approved) {
        String targetModelVersion = targetModelVersion(document);
        if (!chunkVectorStoreClient.enabled()) {
            for (KbDocumentChunk chunk : approved) {
                chunk.setVectorIndexStatus(STATUS_SKIPPED);
                chunk.setVectorIndexError(null);
            }
            return true;
        }

        List<KbDocumentChunk> pending = new ArrayList<>();
        int skipped = 0;
        for (KbDocumentChunk chunk : approved) {
            if (isChunkReadyAndFresh(chunk, targetModelVersion)) {
                chunk.setVectorIndexError(null);
                skipped++;
            } else {
                chunk.setVectorIndexStatus(STATUS_PENDING);
                chunk.setVectorIndexError(null);
                pending.add(chunk);
            }
        }
        if (pending.isEmpty()) {
            log.info("文档全部分块 READY 且 hash/model 未变，跳过 Embedding documentId={} chunks={}",
                    document.getId(), skipped);
            return true;
        }
        if (!chunkVectorStoreClient.ensureCollection()) {
            for (KbDocumentChunk chunk : pending) {
                chunk.setVectorIndexStatus(STATUS_FAILED);
                chunk.setVectorIndexError("Chroma collection unavailable");
            }
            log.warn("Chroma 分块集合不可用，向量通道失败 documentId={}", document.getId());
            return false;
        }

        boolean allOk = true;
        Map<String, KbDocumentChunk> writtenChunks = new LinkedHashMap<>();
        for (int from = 0; from < pending.size(); from += EMBED_BATCH_SIZE) {
            int to = Math.min(from + EMBED_BATCH_SIZE, pending.size());
            List<KbDocumentChunk> batch = pending.subList(from, to);
            int progress = 30 + (int) Math.round(40.0 * from / Math.max(1, pending.size()));
            if (!touchHeartbeat(task, workerId, "EMBED", progress, skipped + from)) {
                throw new OwnershipLostException();
            }
            // 向量化文本 = 文档名 + 章节标题 + 正文：只嵌正文会让“3.3 室内机漏水”这类标题失去语义
            List<String> texts = batch.stream().map(chunk -> indexTextOf(document, chunk)).toList();
            BatchResult result = embedBatchForIndex(texts);

            List<String> ids = new ArrayList<>();
            List<float[]> embeddings = new ArrayList<>();
            List<Map<String, Object>> metadatas = new ArrayList<>();
            List<String> documents = new ArrayList<>();
            List<KbDocumentChunk> batchWritten = new ArrayList<>();
            for (int i = 0; i < batch.size(); i++) {
                final int index = i;
                KbDocumentChunk chunk = batch.get(i);
                Optional<ItemResult> itemOpt = result.itemAt(i);
                if (itemOpt.isEmpty() || !itemOpt.get().success()) {
                    Failure failure = itemOpt.map(ItemResult::failure).orElseGet(() ->
                            Failure.permanent(null, "MISSING_ITEM", "embedding result missing at index " + index));
                    chunk.setVectorIndexStatus(STATUS_FAILED);
                    chunk.setVectorIndexError(IngestionTaskKeys.truncate(
                            failure.message() == null ? failure.code() : failure.message(), MAX_ERROR_LENGTH));
                    allOk = false;
                    continue;
                }
                float[] vector = itemOpt.get().vector();
                String vectorId = expectedVectorId(chunk, targetModelVersion);
                chunk.setVectorId(vectorId);
                chunk.setModelVersion(targetModelVersion);
                ids.add(vectorId);
                embeddings.add(vector);
                metadatas.add(metadataOf(document, chunk));
                documents.add(indexTextOf(document, chunk));
                batchWritten.add(chunk);
            }
            if (ids.isEmpty()) {
                continue;
            }
            if (!touchHeartbeat(task, workerId, "VECTOR_INDEX", 70, skipped + from + batchWritten.size())) {
                throw new OwnershipLostException();
            }
            boolean written = chunkVectorStoreClient.upsert(ids, embeddings, metadatas, documents);
            if (written) {
                for (KbDocumentChunk chunk : batchWritten) {
                    chunk.setVectorIndexStatus(STATUS_READY);
                    chunk.setVectorIndexError(null);
                    writtenChunks.put(chunk.getVectorId(), chunk);
                }
            } else {
                allOk = false;
                for (KbDocumentChunk chunk : batchWritten) {
                    chunk.setVectorIndexStatus(STATUS_FAILED);
                    chunk.setVectorIndexError("Chroma upsert failed");
                }
                log.warn("Chroma 分块写入失败 documentId={} batch={}", document.getId(), batch.size());
            }
        }
        if (allOk && !writtenChunks.isEmpty()) {
            allOk = verifyWritten(document, task, writtenChunks);
        }
        return allOk;
    }

/** 批量向量化：优先详细结果接口拿逐条失败原因；旧实现只有 embedBatch 时把结果包装成 ItemResult 列表。 */
    private BatchResult embedBatchForIndex(List<String> texts) {
        BatchResult detailed = embeddingService.embedBatchDetailed(texts);
        if (detailed != null) {
            return detailed;
        }
        // 兼容旧 mock/实现仅 stub embedBatch 的场景
        List<Optional<float[]>> legacy = embeddingService.embedBatch(texts);
        List<ItemResult> items = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            Optional<float[]> vector = legacy != null && i < legacy.size() ? legacy.get(i) : null;
            if (vector != null && vector.isPresent()) {
                items.add(ItemResult.ok(i, vector.get()));
            } else {
                items.add(ItemResult.failed(i,
                        Failure.permanent(null, "UNAVAILABLE", "embedding unavailable")));
            }
        }
        return new BatchResult(items);
    }

    /**
     * 写入后回读校验：确认新向量确实落地，失败则不发布（MySQL 状态仍是唯一可见性依据）。
     * 集合不支持列举 ID 时只记日志，不阻塞发布。
     */
    private boolean verifyWritten(KbDocument document, KbIngestionTask task,
                                  Map<String, KbDocumentChunk> writtenChunks) {
        Optional<Set<String>> existing = chunkVectorStoreClient.existingIds();
        if (existing.isEmpty()) {
            log.warn("Chroma 无法列举向量 ID，跳过写入校验 documentId={}", document.getId());
            return true;
        }
        Set<String> missing = new LinkedHashSet<>(writtenChunks.keySet());
        missing.removeAll(existing.get());
        if (missing.isEmpty()) {
            log.info("文档向量写入校验通过 documentId={} vectors={}", document.getId(), writtenChunks.size());
            return true;
        }
        for (String id : missing) {
            KbDocumentChunk chunk = writtenChunks.get(id);
            if (chunk != null) {
                chunk.setVectorIndexStatus(STATUS_FAILED);
                chunk.setVectorIndexError("向量回读校验缺失: " + id);
            }
        }
        log.warn("文档向量写入校验失败 documentId={} missing={}", document.getId(), missing.size());
        return false;
    }

/** 分块是否已 READY 且无需重嵌：模型版本、内容 hash、向量 ID 都与当前目标一致。 */
    private boolean isChunkReadyAndFresh(KbDocumentChunk chunk, String targetModelVersion) {
        if (!STATUS_READY.equals(upper(chunk.getVectorIndexStatus()))) {
            return false;
        }
        if (!Objects.equals(chunk.getModelVersion(), targetModelVersion)) {
            return false;
        }
        String currentHash = IngestionTaskKeys.sha256(IngestionTaskKeys.effectiveContent(chunk));
        if (!Objects.equals(chunk.getContentHash(), currentHash)) {
            return false;
        }
        String expectedId = expectedVectorId(chunk, targetModelVersion);
        return chunk.getVectorId() != null && expectedId.equals(chunk.getVectorId());
    }

/** 文档目标模型版本：优先文档上记录的模型版本，否则用当前 EmbeddingService 模型名。 */
    private String targetModelVersion(KbDocument document) {
        if (document.getModelVersion() != null && !document.getModelVersion().isBlank()) {
            return document.getModelVersion();
        }
        return embeddingService.modelName();
    }

/** 分块向量 ID 规则：kbdoc:{chunkId}:{modelVersion}，换模型版本时天然生成新 ID 便于清理旧向量。 */
    private String expectedVectorId(KbDocumentChunk chunk, String modelVersion) {
        return "kbdoc:" + chunk.getId() + ":" + modelVersion;
    }

    // -------------------------------------------------------------- 清理与辅助

/** 重建/下线时清理文档旧向量：幂等入队清理任务并立即尝试执行，失败留给补偿任务重试。 */
    @Override
    public void removeDocumentVectors(Long documentId) {
        if (documentId == null || !chunkVectorStoreClient.enabled()) {
            return;
        }
        try {
            vectorCleanupService.enqueueOfflineCleanup(documentId);
            vectorCleanupService.processPendingForDocument(documentId);
        } catch (Exception e) {
            log.warn("文档向量清理入队或执行失败，保留清理任务待重试 documentId={}: {}",
                    documentId, e.getMessage());
        }
    }

/** 发布成功后把内存任务对象置为 SUCCESS，回填总/已处理分块与完成时间。 */
    private void markTaskSuccess(KbIngestionTask task, int approvedCount) {
        task.setTaskStatus(STATUS_SUCCESS);
        task.setStage("VECTOR_INDEX");
        task.setProgress(100);
        task.setTotalChunks(approvedCount);
        task.setProcessedChunks(approvedCount);
        task.setFinishTime(LocalDateTime.now());
        task.setHeartbeat(LocalDateTime.now());
        task.setWorkerId(null);
    }

    /** 发布事务已落库；同步内存对象便于日志/后续清理判断（不再直写数据库绕过发布事务） */
    private void applyPublishedState(KbDocument document, PublishResult result, int approvedCount) {
        document.setDocumentStatus(DOC_PUBLISHED);
        document.setChunkCount(approvedCount);
        if (result.status() == PublishStatus.PUBLISHED || result.status() == PublishStatus.REINDEXED) {
            document.setCurrentVersionFlag(true);
        } else if (result.status() == PublishStatus.SUPERSEDED) {
            document.setCurrentVersionFlag(false);
        }
        document.setLockVersion(document.getLockVersion() == null ? 1 : document.getLockVersion() + 1);
    }

/** 组装写入 Chroma 的分块 metadata（chunkId/documentId/版本/文档名/页码/章节），供回查与溯源。 */
    private Map<String, Object> metadataOf(KbDocument document, KbDocumentChunk chunk) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("chunkId", chunk.getId());
        metadata.put("documentId", document.getId());
        metadata.put("documentVersion", chunk.getDocumentVersion());
        metadata.put("documentName", document.getDocumentName());
        metadata.put("modelVersion", chunk.getModelVersion());
        if (chunk.getPageNumber() != null) {
            metadata.put("pageNumber", chunk.getPageNumber());
        }
        if (chunk.getSectionTitle() != null && !chunk.getSectionTitle().isBlank()) {
            metadata.put("sectionTitle", chunk.getSectionTitle());
        }
        return metadata;
    }

/** 分块正文取值：优先人工编辑稿，空则回退原始分块内容。 */
    private String contentOf(KbDocumentChunk chunk) {
        String edited = chunk.getEditedContent();
        return edited != null && !edited.isBlank() ? edited : chunk.getChunkContent();
    }

    /** 向量化文本：文档名 + 章节标题 + 正文，保证分块脱离上下文后仍有主题信息 */
    private String indexTextOf(KbDocument document, KbDocumentChunk chunk) {
        StringBuilder sb = new StringBuilder();
        if (document.getDocumentName() != null && !document.getDocumentName().isBlank()) {
            sb.append(document.getDocumentName().trim()).append('\n');
        }
        if (chunk.getSectionTitle() != null && !chunk.getSectionTitle().isBlank()) {
            sb.append(chunk.getSectionTitle().trim()).append('\n');
        }
        sb.append(contentOf(chunk));
        return sb.toString();
    }

/** 加载文档当前版本的 ASC 顺序分块（版本缺省按 1）。 */
    private List<KbDocumentChunk> loadVersionChunks(KbDocument document) {
        int version = document.getVersion() == null ? 1 : document.getVersion();
        List<KbDocumentChunk> chunks = chunkRepository
                .findByDocumentIdAndDocumentVersionOrderByChunkIndexAsc(document.getId(), version);
        return chunks == null ? List.of() : chunks;
    }

/** 过滤出可索引分块：ACTIVE 且审核状态 APPROVED。 */
    private List<KbDocumentChunk> approvedChunks(List<KbDocumentChunk> versionChunks) {
        return versionChunks.stream()
                .filter(chunk -> CHUNK_ACTIVE.equals(upper(chunk.getChunkStatus()))
                        && REVIEW_APPROVED.equals(upper(chunk.getReviewStatus())))
                .toList();
    }

/** 状态是否已就绪或无需该通道（READY/SKIPPED 视为通过，其余视为未就绪）。 */
    private boolean readyOrSkipped(String status) {
        String normalized = upper(status);
        return STATUS_READY.equals(normalized) || STATUS_SKIPPED.equals(normalized);
    }

/** 条件更新任务 heartbeat/阶段/进度，返回是否仍持有 workerId 所有权（0 行表示被接管）。 */
    private boolean touchHeartbeat(KbIngestionTask task, String workerId, String stage,
                                   int progress, int processed) {
        LocalDateTime now = LocalDateTime.now();
        int rows = taskRepository.touchHeartbeat(task.getId(), workerId, now, stage,
                Math.max(0, Math.min(100, progress)), Math.max(0, processed));
        if (rows != 1) {
            return false;
        }
        task.setHeartbeat(now);
        task.setStage(stage);
        task.setProgress(progress);
        task.setProcessedChunks(processed);
        return true;
    }

/** 任务失败收尾：条件写 FAILED 原因/阶段/进度，并把仍处 INDEXING 的文档置为 INDEX_FAILED。 */
    private void finishFailure(KbIngestionTask task, String workerId, String reason,
                               String stage, int progress) {
        String safeReason = IngestionTaskKeys.truncate(reason, 2000);
        int rows = taskRepository.finishFailure(task.getId(), workerId, LocalDateTime.now(), stage,
                Math.max(0, Math.min(100, progress)), safeReason);
        if (rows == 1) {
            task.setTaskStatus(STATUS_FAILED);
            task.setErrorMessage(safeReason);
            task.setFinishTime(LocalDateTime.now());
            task.setWorkerId(null);
            documentRepository.findById(task.getDocumentId()).ifPresent(document -> {
                if (DOC_INDEXING.equals(upper(document.getDocumentStatus()))) {
                    document.setDocumentStatus(DOC_INDEX_FAILED);
                    document.setLockVersion(document.getLockVersion() == null
                            ? 1 : document.getLockVersion() + 1);
                    documentRepository.save(document);
                }
            });
        }
        log.warn("文档索引失败 documentId={} taskId={} ownerMatched={} reason={}",
                task.getDocumentId(), task.getId(), rows == 1, safeReason);
    }

/** 汇总前几条失败分块的错误原因（最多 3 条）作为任务错误信息，没有则用兜底文案。 */
    private String failureReason(List<KbDocumentChunk> approved, String fallback) {
        List<String> errors = new ArrayList<>();
        for (KbDocumentChunk chunk : approved) {
            if (STATUS_FAILED.equals(upper(chunk.getVectorIndexStatus()))
                    && chunk.getVectorIndexError() != null
                    && !chunk.getVectorIndexError().isBlank()) {
                errors.add("chunk " + chunk.getId() + ": " + chunk.getVectorIndexError());
            }
            if (errors.size() >= 3) {
                break;
            }
        }
        if (errors.isEmpty()) {
            return fallback;
        }
        return "索引未全部就绪: " + String.join("; ", errors);
    }

/** 新建 WAITING 索引任务（进度 20，最多重试 3 次），受 idempotencyKey 唯一约束。 */
    private KbIngestionTask newTask(Long documentId, String idempotencyKey, int totalChunks) {
        KbIngestionTask task = new KbIngestionTask();
        task.setDocumentId(documentId);
        task.setTaskStatus(STATUS_WAITING);
        task.setStage("EMBED");
        task.setProgress(20);
        task.setTotalChunks(totalChunks);
        task.setProcessedChunks(0);
        task.setRetryCount(0);
        task.setMaxRetry(3);
        task.setIdempotencyKey(idempotencyKey);
        return task;
    }

/** 生成唯一 workerId：任务前缀 + 主机名 + UUID，用于抢占/心跳归属校验。 */
    private String newWorkerId(String prefix) {
        String host = System.getenv("HOSTNAME");
        if (host == null || host.isBlank()) {
            host = "local";
        }
        return "kb-" + prefix + ":" + host + ":" + UUID.randomUUID();
    }

/** 任务最大重试次数，未设置时默认 3。 */
    private int maxRetry(KbIngestionTask task) {
        return task.getMaxRetry() == null ? 3 : task.getMaxRetry();
    }

/** null 安全转大写。 */
    private String upper(String value) {
        return value == null ? "" : value.toUpperCase(Locale.ROOT);
    }

/** 心跳/所有权丢失异常：执行器捕获后放弃继续写状态，避免覆盖接管者的结果。 */
    private static final class OwnershipLostException extends RuntimeException {
    }
}
