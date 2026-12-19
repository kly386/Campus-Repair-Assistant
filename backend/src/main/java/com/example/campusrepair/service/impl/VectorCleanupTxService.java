package com.example.campusrepair.service.impl;

import com.example.campusrepair.entity.KbDocumentChunk;
import com.example.campusrepair.entity.KbVectorCleanupTask;
import com.example.campusrepair.repository.KbDocumentChunkRepository;
import com.example.campusrepair.repository.KbVectorCleanupTaskRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

/**
 * 清理任务收尾事务：清空 chunk.vector_id 与任务 SUCCESS/重试状态原子提交。
 */
@Service
@RequiredArgsConstructor
public class VectorCleanupTxService {

    private final KbDocumentChunkRepository chunkRepository;
    private final KbVectorCleanupTaskRepository cleanupTaskRepository;

    @Transactional
    public boolean completeSuccess(Long taskId, Long documentId, String workerId, Set<String> deletedIds) {
        if (documentId != null && deletedIds != null && !deletedIds.isEmpty()) {
            List<KbDocumentChunk> chunks = chunkRepository.findByDocumentIdOrderByChunkIndexAsc(documentId);
            if (chunks != null && !chunks.isEmpty()) {
                boolean changed = false;
                for (KbDocumentChunk chunk : chunks) {
                    String vectorId = chunk.getVectorId();
                    if (vectorId != null && deletedIds.contains(vectorId)) {
                        chunk.setVectorId(null);
                        changed = true;
                    }
                }
                if (changed) {
                    chunkRepository.saveAll(chunks);
                }
            }
        }
        int rows = cleanupTaskRepository.finishSuccess(taskId, workerId, LocalDateTime.now());
        if (rows != 1) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return false;
        }
        return true;
    }

    @Transactional
    public void recordFailure(Long taskId, String workerId, String reason) {
        KbVectorCleanupTask task = cleanupTaskRepository.findById(taskId).orElse(null);
        if (task == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        String safeReason = truncate(reason, 1000);
        // next_retry_at 为 DATETIME(0)，截断到秒避免四舍五入到未来导致下一轮扫描取不到任务。
        int retry = cleanupTaskRepository.markWaitingRetry(taskId, workerId, now, safeReason);
        if (retry != 1) {
            cleanupTaskRepository.markFailed(taskId, workerId, now, safeReason);
        }
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
