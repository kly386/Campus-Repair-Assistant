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

/**
 * 文档解析编排实现（入库管道第 2~3 步：下载 → 解析 → 分块 → 落库）。
 *
 * <p>输入 documentId，从 MinIO 下载原件交给 DocumentParserService（PDF/DOCX/TXT），
 * 再由 ChunkingService 分块并替换式写 kb_document_chunk（review_status=PENDING）。
 * 任务状态沿 WAITING → PROCESSING → SUCCESS/FAILED 流转：submitParse 负责异步投递与终态重试，
 * parseAndChunk 负责同步抢占执行，KbIngestionTaskRecoveryJob 对心跳超时任务重新抢占恢复。
 * 幂等由 parse:文档:版本 唯一键 + claimWaiting 原子抢占保证；心跳续期失败（OwnershipLostException）
 * 表示任务已被他人接管，当前执行者直接放弃。失败统一走 finishFailure：任务 FAILED、
 * retry_count+1、文档置 FAILED（扫描件提示 V1 不支持 OCR），不向调用方抛出。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeDocumentIngestionServiceImpl implements KnowledgeDocumentIngestionService {

    // kb_ingestion_task.task_status 状态机：WAITING → PROCESSING → SUCCESS/FAILED（FAILED 可被重置回 WAITING）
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

    // 线程命名序号，配合下方执行器生成 kb-doc-ingest-N 线程名
    private final AtomicInteger threadSeq = new AtomicInteger(1);
    // 单线程执行器：解析任务串行执行，避免同进程内对同一文档并发解析；守护线程随 JVM 退出
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "kb-doc-ingest-" + threadSeq.getAndIncrement());
        thread.setDaemon(true);
        return thread;
    });

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /**
     * 提交异步解析任务：按幂等键 parse:文档:版本 查找或创建任务，再根据任务状态决定是否投递。
     * 状态处理：无任务→创建并投递；WAITING→投递；PROCESSING→忽略（已在跑）；
     * SUCCESS/FAILED→在 max_retry 次数内用 resetToWaiting 原子重置后再投递，超限则忽略。
     *
     * @param documentId 文档 id，为 null 或不存在返回 null
     * @return 任务实体（可能为复用的既有任务）
     * @throws ResponseStatusException 409 文档状态不可解析（仅 UPLOADED/FAILED/PARSING）
     * 副作用：插入/更新 kb_ingestion_task 并提交到内部单线程执行器
     */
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
                // 并发提交撞上 idempotency_key 唯一索引：回查并复用他人刚插入的任务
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
                // 重试判断：终态 SUCCESS 允许重复解析；FAILED 需 retry_count < max_retry 才可重投
                boolean allowRetry = STATUS_SUCCESS.equals(status)
                        || task.getRetryCount() == null || task.getRetryCount() < maxRetry;
                if (allowRetry) {
                    int reset = taskRepository.resetToWaiting(task.getId(), LocalDateTime.now());
                    // 原子重置成功（返回 1 行）才获得执行权，失败说明他人已抢先重置/执行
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

    /**
     * 同步执行解析 + 分块 + 落库：确保任务存在后用 claimWaiting 原子抢占（抢不到直接返回，
     * 说明任务已归其他执行者或已终结），随后在当前线程走完整 executeTask 流程。
     *
     * @param documentId 文档 id，不存在则记日志跳过
     * 副作用：更新 kb_ingestion_task 状态与心跳、改文档状态、替换写 kb_document_chunk
     */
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

    /**
     * 后台恢复已抢占的任务：把执行投递到内部执行器（异步），由恢复调度器 KbIngestionTaskRecoveryJob 调用。
     * workerId 必须与库中记录一致，防止旧执行者复活后重复执行。
     */
    @Override
    public void submitRecoveredTask(Long taskId, String workerId) {
        if (taskId == null || workerId == null) {
            return;
        }
        executor.submit(() -> executeRecoveredTask(taskId, workerId));
    }

    /**
     * 执行器任务入口：确认任务仍是 WAITING 后 claimWaiting 抢占（抢不到说明他人先到），
     * 再执行解析；文档缺失时以 finishFailure 终结任务。
     */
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

    /**
     * 恢复执行入口：仅当任务仍为 PROCESSING 且 worker_id 与传入值一致时继续，
     * 否则说明任务已被他人接管或已终结，直接放弃（幂等保护）。
     */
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

    /**
     * 解析主流程（持有任务所有权的执行者才可进入）：
     * ① 重查文档并校验可解析状态；② 心跳续期（stage=PARSE，失败抛 OwnershipLostException 放弃）；
     * ③ 文档置 PARSING，从 MinIO 下载并解析；④ 心跳续期（stage=CHUNK）后分块、替换式落库；
     * ⑤ finishSuccess 收尾任务（仍要求 owner 匹配），文档仅允许 PARSING → CHUNKED。
     * 任意异常统一走 finishFailure，OwnershipLostException 表示所有权已丢失、不做任何回写。
     *
     * @param document 文档（方法内会用 fresh 重查覆盖）
     * @param task 已抢占的任务实体
     * @param workerId 当前执行者标识，所有收尾 SQL 都以它做 owner 校验
     */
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
            // 心跳续期 stage=PARSE；返回 false 说明 worker_id 已变（被恢复任务接管），立即放弃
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
            // 收尾仍要求 owner 匹配：返回 1 行才算成功，否则所有权已丢失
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
            // isScanned=true 表示扫描件无文本层：V1 不触发 OCR，失败原因按此提示
            finishFailure(document, task, workerId, e.getMessage(), e.isScanned());
        } catch (Exception e) {
            finishFailure(document, task, workerId,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), false);
        }
    }

    /** 仅这些文档状态允许进入解析（上传后、上次失败、以及上次进程崩溃留下的 PARSING） */
    private boolean isParseableStatus(String status) {
        return "UPLOADED".equals(status) || "FAILED".equals(status) || "PARSING".equals(status);
    }

    /** 失败收尾时可回写 FAILED 的文档状态；其他状态（如已发布/停用）不动文档 */
    private boolean canMarkParseFailed(String status) {
        return "UPLOADED".equals(status) || "PARSING".equals(status) || "FAILED".equals(status);
    }

    /**
     * 分块预览：按 chunk_index 升序返回该文档全部分块（含 DELETED，供审核页展示）。
     *
     * @throws ResponseStatusException 404 文档不存在
     */
    @Override
    public List<KbDocumentChunk> listChunks(Long documentId) {
        if (!documentRepository.existsById(documentId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文档不存在: " + documentId);
        }
        return chunkRepository.findByDocumentIdOrderByChunkIndexAsc(documentId);
    }

    // -------------------------------------------------------------- 内部实现

    /**
     * 按幂等键取或建任务：无则插入，撞唯一索引（并发）则回查复用。
     * 幂等键构成见 IngestionTaskKeys.parseKey（parse:文档:版本）。
     */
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

    /**
     * 心跳续期：touchHeartbeat SQL 以 task_id + worker_id + 状态为条件更新，
     * 返回 0 行说明 worker_id 已被覆盖（任务被恢复任务接管），返回 false 让调用方放弃执行。
     *
     * @param stage 阶段标记（PARSE/CHUNK），同时写入进度与已处理分块数
     * @return true 续期成功并同步内存对象
     */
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

    /** 从 MinIO 按 kb_document.file_path 下载原件字节；未配置或读取失败按解析失败处理 */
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
            // 新分块初始态：可展示但待审核，向量/BM25 均为 PENDING 等审核通过后再索引
            chunk.setChunkStatus("ACTIVE");
            chunk.setReviewStatus("PENDING");
            chunk.setVectorIndexStatus("PENDING");
            chunk.setBm25IndexStatus("PENDING");
            chunk.setVectorIndexError(null);
            entities.add(chunk);
        }
        return chunkRepository.saveAll(entities);
    }

    /**
     * 解析失败收尾：先用 finishFailure SQL 做 owner 校验（worker_id 匹配才更新），
     * 成功则任务置 FAILED、retry_count+1、清空 worker_id，并在文档仍处于
     * UPLOADED/PARSING/FAILED 时把文档置 FAILED（其他状态不回写）。
     * 错误信息截断到 2000 字符；扫描件（scanned=true）在原因前追加“V1 暂不支持 OCR”提示。
     * owner 不匹配（被接管）时什么都不改，日志记录 ownerMatched=false。
     */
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

    /** 新建初始任务：WAITING/PARSE、progress=0、max_retry=3，由 submitParse/parseAndChunk 复用 */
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

    /** 执行者标识：kb-parse:主机名:随机数，用于任务 owner 校验与跨实例抢占 */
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

    /** 心跳续期/收尾返回 0 行（worker_id 已被覆盖）时抛出，表示任务所有权丢失，调用方放弃回写 */
    private static final class OwnershipLostException extends RuntimeException {
    }
}
