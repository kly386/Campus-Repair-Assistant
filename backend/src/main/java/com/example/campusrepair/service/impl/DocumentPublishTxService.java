package com.example.campusrepair.service.impl;

import com.example.campusrepair.entity.KbDocument;
import com.example.campusrepair.entity.KbDocumentChunk;
import com.example.campusrepair.entity.KbIngestionTask;
import com.example.campusrepair.entity.KbVectorCleanupTask;
import com.example.campusrepair.repository.KbDocumentChunkRepository;
import com.example.campusrepair.repository.KbDocumentRepository;
import com.example.campusrepair.repository.KbIngestionTaskRepository;
import com.example.campusrepair.service.DocumentPublishService;
import com.example.campusrepair.service.DocumentPublishService.PublishResult;
import com.example.campusrepair.service.DocumentPublishService.PublishStatus;
import com.example.campusrepair.service.VectorCleanupService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 发布/版本切换事务实现：
 * 锁定同 file_hash 血缘文档行 -> 校验 chunk 就绪 -> 切换 currentVersionFlag ->
 * 写入清理任务 -> 以 worker_id 所有权收尾任务；任一步失败整体回滚。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentPublishTxService {

    private static final String DOC_INDEXING = "INDEXING";
    private static final String DOC_PUBLISHED = "PUBLISHED";
    private static final String CHUNK_ACTIVE = "ACTIVE";
    private static final String REVIEW_APPROVED = "APPROVED";
    private static final String STATUS_READY = "READY";
    private static final String STATUS_SKIPPED = "SKIPPED";
    private static final String TASK_PROCESSING = "PROCESSING";

    private final KbDocumentRepository documentRepository;
    private final KbDocumentChunkRepository chunkRepository;
    private final KbIngestionTaskRepository taskRepository;
    private final VectorCleanupService vectorCleanupService;

    @Transactional
    public PublishResult publishVersion(Long documentId, Long taskId, String workerId) {
        if (documentId == null) {
            return PublishResult.of(PublishStatus.INELIGIBLE, "文档不存在");
        }
        LockedLineage locked = lockLineage(documentId);
        if (locked == null || locked.target() == null) {
            return PublishResult.of(PublishStatus.INELIGIBLE, "文档不存在");
        }
        KbDocument target = locked.target();
        if (!DOC_INDEXING.equals(upper(target.getDocumentStatus()))) {
            return PublishResult.of(PublishStatus.INELIGIBLE,
                    "文档状态 " + target.getDocumentStatus() + " 不可发布，仅 INDEXING 可发布");
        }

        Integer version = target.getVersion() == null ? 1 : target.getVersion();
        List<KbDocumentChunk> allVersionChunks = safeList(chunkRepository
                .findByDocumentIdAndDocumentVersionOrderByChunkIndexAsc(target.getId(), version));
        List<KbDocumentChunk> approved = approvedChunks(allVersionChunks);
        if (approved.isEmpty()) {
            return PublishResult.of(PublishStatus.NOT_READY, "没有已审核通过的分块，拒绝发布");
        }
        if (!allReady(approved)) {
            return PublishResult.of(PublishStatus.NOT_READY, "索引未全部就绪，文档暂不发布");
        }

        TaskOwnership ownership = checkTaskOwnership(taskId, documentId, workerId);
        if (!ownership.ok()) {
            return PublishResult.of(PublishStatus.OWNERSHIP_LOST, ownership.message());
        }

        KbDocument higherCurrent = locked.lineage().stream()
                .filter(doc -> !Objects.equals(doc.getId(), target.getId()))
                .filter(doc -> Boolean.TRUE.equals(doc.getCurrentVersionFlag()))
                .filter(doc -> DOC_PUBLISHED.equals(upper(doc.getDocumentStatus())))
                .filter(doc -> versionOf(doc) > version)
                .findFirst()
                .orElse(null);
        boolean superseded = higherCurrent != null;

        if (!superseded) {
            for (KbDocument doc : locked.lineage()) {
                if (Objects.equals(doc.getId(), target.getId())) {
                    continue;
                }
                if (Boolean.TRUE.equals(doc.getCurrentVersionFlag())) {
                    doc.setCurrentVersionFlag(false);
                    doc.setLockVersion(nextLock(doc));
                    // 先落库取消旧当前版本，避免生成列唯一索引在切换瞬间冲突
                    documentRepository.saveAndFlush(doc);
                }
            }
            target.setCurrentVersionFlag(true);
        } else {
            target.setCurrentVersionFlag(false);
            log.info("目标版本低于已发布当前版本，标记为 PUBLISHED 非当前版本 documentId={} version={} currentVersion={}",
                    target.getId(), version, higherCurrent.getVersion());
        }
        target.setDocumentStatus(DOC_PUBLISHED);
        target.setChunkCount(approved.size());
        target.setLockVersion(nextLock(target));
        documentRepository.save(target);

        if (!superseded) {
            Set<String> keep = keepVectorIds(target, approved);
            Set<String> stale = collectStaleVectorIds(locked.lineage(), target, keep);
            if (!stale.isEmpty()) {
                String key = "cleanup:doc:" + target.getId() + ":v" + version
                        + ":stale:" + IngestionTaskKeys.sha256(String.join("\n", stale)).substring(0, 12);
                vectorCleanupService.enqueueStaleCleanup(target.getId(), key, stale);
            }
        }

        finishTask(taskId, workerId, approved.size());
        log.info("文档发布成功 documentId={} version={} chunks={} current={}",
                target.getId(), version, approved.size(), !superseded);
        return PublishResult.of(superseded ? PublishStatus.SUPERSEDED : PublishStatus.PUBLISHED,
                superseded ? "已发布但存在更高当前版本，不切换当前版本" : "发布成功");
    }

    @Transactional
    public PublishResult publishReindex(Long documentId, Long taskId, String workerId) {
        if (documentId == null) {
            return PublishResult.of(PublishStatus.INELIGIBLE, "文档不存在");
        }
        LockedLineage locked = lockLineage(documentId);
        if (locked == null || locked.target() == null) {
            return PublishResult.of(PublishStatus.INELIGIBLE, "文档不存在");
        }
        KbDocument target = locked.target();
        if (!DOC_PUBLISHED.equals(upper(target.getDocumentStatus()))
                || !Boolean.TRUE.equals(target.getCurrentVersionFlag())) {
            return PublishResult.of(PublishStatus.INELIGIBLE,
                    "仅已发布的当前版本允许重建索引");
        }

        Integer version = target.getVersion() == null ? 1 : target.getVersion();
        List<KbDocumentChunk> allVersionChunks = safeList(chunkRepository
                .findByDocumentIdAndDocumentVersionOrderByChunkIndexAsc(target.getId(), version));
        List<KbDocumentChunk> approved = approvedChunks(allVersionChunks);
        if (approved.isEmpty()) {
            return PublishResult.of(PublishStatus.NOT_READY, "没有已审核通过的分块，拒绝重建索引");
        }
        if (!allReady(approved)) {
            return PublishResult.of(PublishStatus.NOT_READY, "重建索引未全部就绪，保留原发布状态");
        }

        TaskOwnership ownership = checkTaskOwnership(taskId, documentId, workerId);
        if (!ownership.ok()) {
            return PublishResult.of(PublishStatus.OWNERSHIP_LOST, ownership.message());
        }

        target.setChunkCount(approved.size());
        target.setLockVersion(nextLock(target));
        documentRepository.save(target);

        Set<String> keep = keepVectorIds(target, approved);
        List<KbDocument> single = List.of(target);
        Set<String> stale = collectStaleVectorIds(single, target, keep);
        if (!stale.isEmpty()) {
            String key = "cleanup:doc:" + target.getId() + ":v" + version
                    + ":reindex:" + IngestionTaskKeys.sha256(String.join("\n", stale)).substring(0, 12);
            vectorCleanupService.enqueueStaleCleanup(target.getId(), key, stale);
        }

        finishTask(taskId, workerId, approved.size());
        log.info("文档重建索引发布成功 documentId={} version={} chunks={}",
                target.getId(), version, approved.size());
        return PublishResult.of(PublishStatus.REINDEXED, "重建索引完成");
    }

    // -------------------------------------------------------------- 内部实现

    private LockedLineage lockLineage(Long documentId) {
        KbDocument probe = documentRepository.findById(documentId).orElse(null);
        if (probe == null) {
            return null;
        }
        String fileHash = probe.getFileHash();
        List<KbDocument> lineage = null;
        if (fileHash != null && !fileHash.isBlank()) {
            lineage = documentRepository.findByFileHashForUpdate(fileHash);
        }
        if (lineage == null || lineage.isEmpty()) {
            KbDocument locked = documentRepository.findByIdForUpdate(documentId).orElse(null);
            if (locked == null) {
                return null;
            }
            lineage = List.of(locked);
        }
        KbDocument target = lineage.stream()
                .filter(doc -> Objects.equals(doc.getId(), documentId))
                .findFirst()
                .orElse(null);
        return new LockedLineage(target, lineage);
    }

    private TaskOwnership checkTaskOwnership(Long taskId, Long documentId, String workerId) {
        if (taskId == null || workerId == null) {
            return new TaskOwnership(false, "缺少任务或执行者标识");
        }
        KbIngestionTask task = taskRepository.findById(taskId).orElse(null);
        if (task == null) {
            return new TaskOwnership(false, "索引任务不存在: " + taskId);
        }
        if (!Objects.equals(task.getDocumentId(), documentId)) {
            return new TaskOwnership(false, "索引任务与文档不匹配");
        }
        if (!TASK_PROCESSING.equals(upper(task.getTaskStatus()))) {
            return new TaskOwnership(false, "索引任务状态不是 PROCESSING: " + task.getTaskStatus());
        }
        if (!Objects.equals(workerId, task.getWorkerId())) {
            return new TaskOwnership(false, "索引任务所有权已变化");
        }
        return new TaskOwnership(true, "");
    }

    private void finishTask(Long taskId, String workerId, int chunks) {
        int rows = taskRepository.finishSuccess(taskId, workerId, LocalDateTime.now(), chunks, chunks);
        if (rows != 1) {
            throw new PublishAbortException("任务所有权已丢失，发布事务回滚");
        }
    }

    private List<KbDocumentChunk> approvedChunks(List<KbDocumentChunk> chunks) {
        List<KbDocumentChunk> approved = new ArrayList<>();
        for (KbDocumentChunk chunk : chunks) {
            if (CHUNK_ACTIVE.equals(upper(chunk.getChunkStatus()))
                    && REVIEW_APPROVED.equals(upper(chunk.getReviewStatus()))) {
                approved.add(chunk);
            }
        }
        return approved;
    }

    private boolean allReady(List<KbDocumentChunk> approved) {
        for (KbDocumentChunk chunk : approved) {
            if (!readyOrSkipped(chunk.getVectorIndexStatus())
                    || !readyOrSkipped(chunk.getBm25IndexStatus())) {
                return false;
            }
        }
        return true;
    }

    private boolean readyOrSkipped(String status) {
        String normalized = upper(status);
        return STATUS_READY.equals(normalized) || STATUS_SKIPPED.equals(normalized);
    }

    private Set<String> keepVectorIds(KbDocument target, List<KbDocumentChunk> approved) {
        Set<String> keep = new LinkedHashSet<>();
        for (KbDocumentChunk chunk : approved) {
            if (!readyOrSkipped(chunk.getVectorIndexStatus())) {
                continue;
            }
            if (STATUS_SKIPPED.equals(upper(chunk.getVectorIndexStatus()))) {
                continue;
            }
            if (chunk.getVectorId() != null && !chunk.getVectorId().isBlank()) {
                keep.add(chunk.getVectorId());
            }
            keep.add(vectorIdOf(chunk, target.getModelVersion()));
        }
        return keep;
    }

    private Set<String> collectStaleVectorIds(List<KbDocument> documents, KbDocument target, Set<String> keep) {
        Set<String> all = new LinkedHashSet<>();
        for (KbDocument document : documents) {
            if (document == null || document.getId() == null) {
                continue;
            }
            if (!Objects.equals(document.getId(), target.getId())) {
                String docStatus = upper(document.getDocumentStatus());
                // 仅清理已被替代的已发布/停用旧版本；不得提前清理仍待发布的 INDEXING/审核中版本向量
                if (!DOC_PUBLISHED.equals(docStatus) && !"OFFLINE".equals(docStatus)) {
                    continue;
                }
            }
            List<KbDocumentChunk> chunks = safeList(chunkRepository
                    .findByDocumentIdOrderByChunkIndexAsc(document.getId()));
            for (KbDocumentChunk chunk : chunks) {
                if (chunk.getVectorId() != null && !chunk.getVectorId().isBlank()) {
                    all.add(chunk.getVectorId());
                }
            }
        }
        all.removeAll(keep);
        return all;
    }

    private String vectorIdOf(KbDocumentChunk chunk, String fallbackModelVersion) {
        if (chunk.getVectorId() != null && !chunk.getVectorId().isBlank()) {
            return chunk.getVectorId();
        }
        String modelVersion = chunk.getModelVersion() != null && !chunk.getModelVersion().isBlank()
                ? chunk.getModelVersion() : fallbackModelVersion;
        return "kbdoc:" + chunk.getId() + ":" + modelVersion;
    }

    private int versionOf(KbDocument document) {
        return document.getVersion() == null ? 1 : document.getVersion();
    }

    private int nextLock(KbDocument document) {
        return document.getLockVersion() == null ? 1 : document.getLockVersion() + 1;
    }

    private List<KbDocumentChunk> safeList(List<KbDocumentChunk> chunks) {
        return chunks == null ? List.of() : chunks;
    }

    private String upper(String value) {
        return value == null ? "" : value.toUpperCase(Locale.ROOT);
    }

    private record LockedLineage(KbDocument target, List<KbDocument> lineage) {
    }

    private record TaskOwnership(boolean ok, String message) {
    }

    static final class PublishAbortException extends RuntimeException {
        PublishAbortException(String message) {
            super(message);
        }
    }
}
