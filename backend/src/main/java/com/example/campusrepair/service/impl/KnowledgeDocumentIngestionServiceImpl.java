package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.MinioProperties;
import com.example.campusrepair.dto.ChunkDraft;
import com.example.campusrepair.dto.ParsedDocument;
import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;
import com.example.campusrepair.entity.KbIngestionTask;
import com.example.campusrepair.exception.DocumentParseException;
import com.example.campusrepair.repository.KbDocumentChunkRepository;
import com.example.campusrepair.repository.KbDocumentRepository;
import com.example.campusrepair.repository.KbIngestionTaskRepository;
import com.example.campusrepair.service.ChunkingService;
import com.example.campusrepair.service.DocumentParserService;
import com.example.campusrepair.service.KnowledgeDocumentIngestionService;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeDocumentIngestionServiceImpl implements KnowledgeDocumentIngestionService {

    private static final String STATUS_WAITING = "WAITING";
    private static final String STATUS_PROCESSING = "PROCESSING";
    private static final String STATUS_SUCCESS = "SUCCESS";
    private static final String STATUS_FAILED = "FAILED";

    private final KbDocumentRepository documentRepository;
    private final KbDocumentChunkRepository chunkRepository;
    private final KbIngestionTaskRepository taskRepository;
    private final DocumentParserService parserService;
    private final ChunkingService chunkingService;
    private final MinioProperties minioProperties;
    private final ObjectProvider<S3Client> s3ClientProvider;

    private final AtomicInteger threadSeq = new AtomicInteger(1);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "kb-doc-ingest-" + threadSeq.getAndIncrement());
        thread.setDaemon(true);
        return thread;
    });

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    @Override
    public KbIngestionTask submitParse(Long documentId) {
        if (documentId == null) {
            return null;
        }
        KbDocument document = documentRepository.findById(documentId).orElse(null);
        if (document == null) {
            log.warn("文档不存在，跳过提交解析 documentId={}", documentId);
            return null;
        }
        if (!isParseableStatus(upper(document.getDocumentStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前文档状态 " + document.getDocumentStatus() + " 不支持解析");
        }
        String key = IngestionTaskKeys.parseKey(document.getId(), document.getVersion());
        KbIngestionTask task = taskRepository.findByIdempotencyKey(key).orElse(null);
        boolean shouldDispatch = false;
        if (task == null) {
            KbIngestionTask candidate = newTask(document.getId(), document.getVersion(), key);
            try {
                task = taskRepository.saveAndFlush(candidate);
                shouldDispatch = true;
                log.info("提交文档解析任务 documentId={} taskId={} key={}", documentId, task.getId(), key);
            } catch (DataIntegrityViolationException e) {
                task = taskRepository.findByIdempotencyKey(key).orElse(null);
                if (task == null) {
                    log.warn("解析任务唯一键冲突但未查询到已有任务 documentId={} key={}", documentId, key);
                    return null;
                }
                log.info("解析任务并发提交冲突，复用已有任务 documentId={} taskId={}", documentId, task.getId());
            }
        } else {
            String status = upper(task.getTaskStatus());
            if (STATUS_WAITING.equals(status)) {
                shouldDispatch = true;
            } else if (STATUS_PROCESSING.equals(status)) {
                log.info("解析任务正在执行，忽略重复提交 documentId={} taskId={}", documentId, task.getId());
            } else if (STATUS_SUCCESS.equals(status) || STATUS_FAILED.equals(status)) {
                int maxRetry = task.getMaxRetry() == null ? 3 : task.getMaxRetry();
                boolean allowRetry = STATUS_SUCCESS.equals(status)
                        || task.getRetryCount() == null || task.getRetryCount() < maxRetry;
                if (allowRetry) {
                    int reset = taskRepository.resetToWaiting(task.getId(), LocalDateTime.now());
                    if (reset == 1) {
                        task.setTaskStatus(STATUS_WAITING);
                        task.setWorkerId(null);
                        task.setRetryCount(0);
                        task.setErrorMessage(null);
                        task.setFinishTime(null);
                        shouldDispatch = true;
                        log.info("重置终态解析任务为 WAITING documentId={} taskId={}", documentId, task.getId());
                    }
                } else {
                    log.info("解析任务已超过最大重试次数，忽略重复提交 documentId={} taskId={}",
                            documentId, task.getId());
                }
            }
        }
        if (shouldDispatch && task != null && task.getId() != null) {
            final Long taskId = task.getId();
            executor.submit(() -> runTaskById(taskId));
        }
        return task;
    }

    @Override
    public void parseAndChunk(Long documentId) {
        KbDocument document = documentRepository.findById(documentId).orElse(null);
        if (document == null) {
            log.warn("文档不存在，跳过解析 documentId={}", documentId);
            return;
        }
        String key = IngestionTaskKeys.parseKey(document.getId(), document.getVersion());
        KbIngestionTask task = findOrCreateTask(document, key);
        String workerId = newWorkerId();
        if (taskRepository.claimWaiting(task.getId(), workerId, LocalDateTime.now(), "PARSE") != 1) {
            log.info("解析任务未被当前执行者抢占 documentId={} taskId={}", documentId, task.getId());
            return;
        }
        task.setTaskStatus(STATUS_PROCESSING);
        task.setWorkerId(workerId);
        executeTask(document, task, workerId);
    }

    @Override
    public void submitRecoveredTask(Long taskId, String workerId) {
        if (taskId == null || workerId == null) {
            return;
        }
        executor.submit(() -> executeRecoveredTask(taskId, workerId));
    }

    private void runTaskById(Long taskId) {
        KbIngestionTask task = taskRepository.findById(taskId).orElse(null);
        if (task == null || !STATUS_WAITING.equals(upper(task.getTaskStatus()))) {
            return;
        }
        String workerId = newWorkerId();
        if (taskRepository.claimWaiting(taskId, workerId, LocalDateTime.now(), "PARSE") != 1) {
            log.info("解析任务抢占失败（被其他执行者抢先） taskId={}", taskId);
            return;
        }
        task.setTaskStatus(STATUS_PROCESSING);
        task.setWorkerId(workerId);
        KbDocument document = documentRepository.findById(task.getDocumentId()).orElse(null);
        if (document == null) {
            finishFailure(null, task, workerId, "文档不存在，无法解析", false);
            return;
        }
        executeTask(document, task, workerId);
    }

    private void executeRecoveredTask(Long taskId, String workerId) {
        KbIngestionTask task = taskRepository.findById(taskId).orElse(null);
        if (task == null || !STATUS_PROCESSING.equals(upper(task.getTaskStatus()))) {
            return;
        }
        if (!Objects.equals(workerId, task.getWorkerId())) {
            log.info("恢复解析任务 worker_id 不匹配 taskId={} expected={} actual={}",
                    taskId, workerId, task.getWorkerId());
            return;
        }
        KbDocument document = documentRepository.findById(task.getDocumentId()).orElse(null);
        if (document == null) {
            finishFailure(null, task, workerId, "文档不存在，无法恢复解析", false);
            return;
        }
        executeTask(document, task, workerId);
    }

    private void executeTask(KbDocument document, KbIngestionTask task, String workerId) {
        try {
            KbDocument fresh = documentRepository.findById(document.getId()).orElse(null);
            if (fresh == null) {
                finishFailure(null, task, workerId, "文档不存在，无法解析", false);
                return;
            }
            String currentStatus = upper(fresh.getDocumentStatus());
            if (!isParseableStatus(currentStatus)) {
                log.info("文档状态 {} 不可解析，跳过解析任务 documentId={} taskId={}",
                        currentStatus, fresh.getId(), task.getId());
                finishFailure(fresh, task, workerId, "文档状态 " + currentStatus + " 不可解析", false);
                return;
            }
            document = fresh;
            if (!touchHeartbeat(task, workerId, "PARSE", 10, 0)) {
                throw new OwnershipLostException();
            }
            document.setDocumentStatus("PARSING");
            documentRepository.save(document);

            byte[] bytes = download(document);
            ParsedDocument parsed = parserService.parse(bytes, document.getDocumentName());
            if (!touchHeartbeat(task, workerId, "CHUNK", 30, 0)) {
                throw new OwnershipLostException();
            }

            List<ChunkDraft> drafts = chunkingService.chunk(parsed);
            if (drafts == null || drafts.isEmpty()) {
                throw new DocumentParseException("未生成任何有效分块");
            }
            List<KbDocumentChunk> saved = persistChunks(document, drafts);

            int finished = taskRepository.finishSuccess(task.getId(), workerId, LocalDateTime.now(),
                    saved.size(), saved.size());
            if (finished != 1) {
                throw new OwnershipLostException();
            }
            task.setTaskStatus(STATUS_SUCCESS);
            task.setStage("CHUNK");
            task.setProgress(40);
            task.setTotalChunks(saved.size());
            task.setProcessedChunks(saved.size());
            task.setFinishTime(LocalDateTime.now());
            task.setHeartbeat(LocalDateTime.now());
            task.setWorkerId(null);

            // 解析期间文档可能已被停用/发布/进入索引：只允许从 PARSING 推进到 CHUNKED
            KbDocument latest = documentRepository.findById(document.getId()).orElse(document);
            if (!"PARSING".equals(upper(latest.getDocumentStatus()))) {
                log.warn("解析完成时文档状态已变化为 {}，不再覆盖为 CHUNKED documentId={}",
                        latest.getDocumentStatus(), latest.getId());
                return;
            }
            latest.setChunkCount(saved.size());
            latest.setDocumentStatus("CHUNKED");
            latest.setLockVersion(nextLock(latest));
            documentRepository.save(latest);

            log.info("文档解析分块完成 documentId={} chunks={} parser={}",
                    latest.getId(), saved.size(), parsed.getParser());
        } catch (OwnershipLostException e) {
            log.warn("解析任务 heartbeat 续期/收尾失败，任务已被其他执行者接管 taskId={}", task.getId());
        } catch (DocumentParseException e) {
            finishFailure(document, task, workerId, e.getMessage(), e.isScanned());
        } catch (Exception e) {
            finishFailure(document, task, workerId,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), false);
        }
    }

    private boolean isParseableStatus(String status) {
        return "UPLOADED".equals(status) || "FAILED".equals(status) || "PARSING".equals(status);
    }

    private boolean canMarkParseFailed(String status) {
        return "UPLOADED".equals(status) || "PARSING".equals(status) || "FAILED".equals(status);
    }

    @Override
    public List<KbDocumentChunk> listChunks(Long documentId) {
        if (!documentRepository.existsById(documentId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文档不存在: " + documentId);
        }
        return chunkRepository.findByDocumentIdOrderByChunkIndexAsc(documentId);
    }

    // -------------------------------------------------------------- 内部实现

    private KbIngestionTask findOrCreateTask(KbDocument document, String key) {
        Optional<KbIngestionTask> existing = taskRepository.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            return existing.get();
        }
        KbIngestionTask candidate = newTask(document.getId(), document.getVersion(), key);
        try {
            return taskRepository.saveAndFlush(candidate);
        } catch (DataIntegrityViolationException e) {
            return taskRepository.findByIdempotencyKey(key).orElseThrow(() -> e);
        }
    }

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

    private byte[] download(KbDocument document) {
        S3Client s3 = s3ClientProvider.getIfAvailable();
        if (s3 == null || !minioProperties.isReady()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "未配置 MinIO，无法读取文档");
        }
        try (var resp = s3.getObject(GetObjectRequest.builder()
                .bucket(minioProperties.getBucket())
                .key(document.getFilePath())
                .build())) {
            return resp.readAllBytes();
        } catch (Exception e) {
            throw new DocumentParseException("读取原始文档失败：" + e.getMessage(), e);
        }
    }

    /**
     * 替换式落库：先按 (documentId, version) 物理删除旧分块再批量插入，
     * 保证重复解析不触发唯一索引冲突，也不产生重复向量。
     */
    private List<KbDocumentChunk> persistChunks(KbDocument document, List<ChunkDraft> drafts) {
        List<KbDocumentChunk> existing = chunkRepository
                .findByDocumentIdAndDocumentVersionOrderByChunkIndexAsc(document.getId(), document.getVersion());
        if (existing != null && !existing.isEmpty()) {
            chunkRepository.deleteAllInBatch(existing);
        }
        List<KbDocumentChunk> entities = new ArrayList<>(drafts.size());
        int index = 0;
        for (ChunkDraft draft : drafts) {
            KbDocumentChunk chunk = new KbDocumentChunk();
            chunk.setDocumentId(document.getId());
            chunk.setDocumentVersion(document.getVersion());
            chunk.setChunkIndex(index++);
            chunk.setChunkContent(draft.getContent());
            chunk.setContentHash(draft.getContentHash());
            chunk.setPageNumber(draft.getPageNumber());
            chunk.setSectionTitle(draft.getSectionTitle());
            chunk.setTokenCount(draft.getTokenCount());
            chunk.setModelVersion(document.getModelVersion());
            chunk.setChunkStatus("ACTIVE");
            chunk.setReviewStatus("PENDING");
            chunk.setVectorIndexStatus("PENDING");
            chunk.setBm25IndexStatus("PENDING");
            chunk.setVectorIndexError(null);
            entities.add(chunk);
        }
        return chunkRepository.saveAll(entities);
    }

    private void finishFailure(KbDocument document, KbIngestionTask task, String workerId,
                               String message, boolean scanned) {
        String reason = scanned
                ? "扫描件无文本层，V1 暂不支持 OCR：" + message
                : message;
        String safeReason = IngestionTaskKeys.truncate(reason, 2000);
        String stage = task.getStage() == null ? "PARSE" : task.getStage();
        int progress = task.getProgress() == null ? 0 : task.getProgress();
        int rows = taskRepository.finishFailure(task.getId(), workerId, LocalDateTime.now(), stage,
                Math.max(0, Math.min(100, progress)), safeReason);
        if (rows == 1) {
            task.setTaskStatus(STATUS_FAILED);
            task.setErrorMessage(safeReason);
            task.setRetryCount((task.getRetryCount() == null ? 0 : task.getRetryCount()) + 1);
            task.setFinishTime(LocalDateTime.now());
            task.setHeartbeat(LocalDateTime.now());
            task.setWorkerId(null);
            if (document != null && canMarkParseFailed(upper(document.getDocumentStatus()))) {
                document.setDocumentStatus("FAILED");
                document.setLockVersion(nextLock(document));
                documentRepository.save(document);
            }
        }
        log.warn("文档解析失败 documentId={} scanned={} ownerMatched={} reason={}",
                task.getDocumentId(), scanned, rows == 1, reason);
    }

    private KbIngestionTask newTask(Long documentId, Integer version, String idempotencyKey) {
        KbIngestionTask task = new KbIngestionTask();
        task.setDocumentId(documentId);
        task.setTaskStatus(STATUS_WAITING);
        task.setStage("PARSE");
        task.setProgress(0);
        task.setTotalChunks(0);
        task.setProcessedChunks(0);
        task.setRetryCount(0);
        task.setMaxRetry(3);
        task.setIdempotencyKey(idempotencyKey);
        return task;
    }

    private String newWorkerId() {
        String host = System.getenv("HOSTNAME");
        if (host == null || host.isBlank()) {
            host = "local";
        }
        return "kb-parse:" + host + ":" + UUID.randomUUID();
    }

    private int nextLock(KbDocument document) {
        return document.getLockVersion() == null ? 1 : document.getLockVersion() + 1;
    }

    private String upper(String value) {
        return value == null ? "" : value.toUpperCase(Locale.ROOT);
    }

    private static final class OwnershipLostException extends RuntimeException {
    }
}
