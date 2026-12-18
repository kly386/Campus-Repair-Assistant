package com.example.campusrepair.service;

/**
 * 文档发布 / 版本切换服务。
 *
 * <p>发布与当前版本切换在单个数据库事务中完成，旧版本向量清理只生成可重试任务，
 * 不在事务内执行外部 Chroma 删除。</p>
 */
public interface DocumentPublishService {

    PublishResult publishVersion(Long documentId, Long taskId, String workerId);

    PublishResult publishReindex(Long documentId, Long taskId, String workerId);

    enum PublishStatus {
        PUBLISHED,
        REINDEXED,
        SUPERSEDED,
        INELIGIBLE,
        NOT_READY,
        OWNERSHIP_LOST,
        FAILED
    }

    record PublishResult(PublishStatus status, String message) {
        public boolean success() {
            return status == PublishStatus.PUBLISHED
                    || status == PublishStatus.REINDEXED
                    || status == PublishStatus.SUPERSEDED;
        }

        public static PublishResult of(PublishStatus status, String message) {
            return new PublishResult(status, message);
        }
    }
}
