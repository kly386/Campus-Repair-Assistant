-- ============================================================
-- 文档发布状态一致性增量补丁（阶段 2.3）
-- 说明：
--   1. 必须在 docs/sql/kb-document-patch.sql 与
--      docs/sql/kb-ingestion-reliability-patch.sql 之后执行；
--   2. 不修改 docs/sql/install.sql；
--   3. 不修改、不重建任何现有表的历史数据。
-- ============================================================

-- 前置检查（应返回 0 行）：
-- 同一 file_hash 下不允许存在多条 current_version_flag=1 的历史脏数据，
-- 否则新增唯一索引会失败，请先人工确认并修正后再执行本补丁。
-- SELECT file_hash, COUNT(*) AS c
-- FROM kb_document
-- WHERE current_version_flag = 1
-- GROUP BY file_hash
-- HAVING c > 1;

-- 1. 同一文件血缘最多只有一个当前发布版本（数据库级兜底）
--    非当前版本生成列为 NULL，MySQL 唯一索引允许多个 NULL。
ALTER TABLE kb_document
    ADD COLUMN current_lineage_key VARCHAR(64)
        GENERATED ALWAYS AS (
            CASE WHEN current_version_flag = 1 THEN file_hash ELSE NULL END
        ) STORED;

ALTER TABLE kb_document
    ADD UNIQUE KEY uk_kb_document_current_lineage (current_lineage_key);

-- 2. 版本发布锁与文档查询辅助索引
ALTER TABLE kb_document
    ADD KEY idx_kb_document_file_hash (file_hash);

-- 3. 检索可见性过滤辅助索引
ALTER TABLE kb_document_chunk
    ADD KEY idx_kb_chunk_doc_ver_status
        (document_id, document_version, chunk_status, review_status);

-- 4. 向量清理补偿任务（停用/旧版本切换后删除失败可重试）
CREATE TABLE IF NOT EXISTS kb_vector_cleanup_task (
    id               BIGINT        NOT NULL AUTO_INCREMENT,
    document_id      BIGINT        NOT NULL,
    cleanup_type     VARCHAR(20)   NOT NULL DEFAULT 'OFFLINE'
                     COMMENT 'OFFLINE / STALE',
    idempotency_key  VARCHAR(160)  NOT NULL COMMENT '清理任务幂等键',
    payload          TEXT          NULL COMMENT '待删除 vectorId 快照（按行分隔）',
    task_status      VARCHAR(20)   NOT NULL DEFAULT 'WAITING'
                     COMMENT 'WAITING / PROCESSING / SUCCESS / FAILED',
    retry_count      INT           NOT NULL DEFAULT 0,
    max_retry        INT           NOT NULL DEFAULT 5,
    worker_id        VARCHAR(128)  NULL COMMENT '当前抢占执行者 ID',
    heartbeat        DATETIME      NULL,
    next_retry_at    DATETIME      NULL,
    error_message    VARCHAR(1000) NULL,
    start_time       DATETIME      NULL,
    finish_time      DATETIME      NULL,
    created_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_kb_cleanup_idempotency (idempotency_key),
    KEY idx_kb_cleanup_status_retry (task_status, next_retry_at, id),
    KEY idx_kb_cleanup_document (document_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='向量清理补偿任务';
