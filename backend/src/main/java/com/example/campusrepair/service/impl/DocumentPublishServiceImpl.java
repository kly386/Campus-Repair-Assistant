package com.example.campusrepair.service.impl;

import com.example.campusrepair.service.DocumentPublishService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 发布服务入口：调用事务实现并把回滚异常转换为明确结果。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentPublishServiceImpl implements DocumentPublishService {

    private final DocumentPublishTxService txService;

/** 发布指定版本：转调事务实现；所有权丢失/中止转 OWNERSHIP_LOST，其他异常转 FAILED 并保留原因，不向调用方抛出。 */
    @Override
    public PublishResult publishVersion(Long documentId, Long taskId, String workerId) {
        try {
            return txService.publishVersion(documentId, taskId, workerId);
        } catch (DocumentPublishTxService.PublishAbortException e) {
            log.warn("文档发布事务中止 documentId={} taskId={}: {}", documentId, taskId, e.getMessage());
            return PublishResult.of(PublishStatus.OWNERSHIP_LOST, e.getMessage());
        } catch (Exception e) {
            log.warn("文档发布事务失败 documentId={} taskId={}: {}", documentId, taskId, e.getMessage());
            return PublishResult.of(PublishStatus.FAILED,
                    "文档发布失败: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

/** 重建索引后的发布：与 publishVersion 相同的异常归一化策略，失败不影响调用方继续调度/重试。 */
    @Override
    public PublishResult publishReindex(Long documentId, Long taskId, String workerId) {
        try {
            return txService.publishReindex(documentId, taskId, workerId);
        } catch (DocumentPublishTxService.PublishAbortException e) {
            log.warn("文档重建索引发布事务中止 documentId={} taskId={}: {}", documentId, taskId, e.getMessage());
            return PublishResult.of(PublishStatus.OWNERSHIP_LOST, e.getMessage());
        } catch (Exception e) {
            log.warn("文档重建索引发布事务失败 documentId={} taskId={}: {}", documentId, taskId, e.getMessage());
            return PublishResult.of(PublishStatus.FAILED,
                    "重建索引发布失败: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }
}
