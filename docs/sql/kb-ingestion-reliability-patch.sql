-- ============================================================
-- 文档入库可靠性增量补丁（阶段 2.1 + 2.2）
-- 说明：
--   1. 必须在 docs/sql/kb-document-patch.sql 之后执行；
--   2. 不修改 docs/sql/install.sql；
--   3. 若历史 kb_ingestion_task 存在重复非空 idempotency_key，
--      请先人工确认处理后再执行唯一索引变更。
-- ============================================================

-- 前置检查（应返回 0 行）：
-- SELECT idempotency_key, COUNT(*) AS c
-- FROM kb_ingestion_task
-- WHERE idempotency_key IS NOT NULL
-- GROUP BY idempotency_key
-- HAVING c > 1;

-- 1. chunk 级向量索引失败原因
ALTER TABLE kb_document_chunk
    ADD COLUMN vector_index_error VARCHAR(500) NULL
        COMMENT '向量索引失败原因（chunk 级失败记录）';

-- 2. 任务抢占执行者 ID
ALTER TABLE kb_ingestion_task
    ADD COLUMN worker_id VARCHAR(128) NULL
        COMMENT '当前抢占执行者 ID（实例 + 执行令牌）';

-- 3. 恢复扫描索引：按状态 + heartbeat 找失活 PROCESSING 任务
ALTER TABLE kb_ingestion_task
    ADD KEY idx_kb_task_recovery (task_status, heartbeat);

-- 4. 幂等键唯一索引：防止并发重复创建同一任务
ALTER TABLE kb_ingestion_task
    DROP INDEX idx_kb_task_idempotency,
    ADD UNIQUE KEY uk_kb_task_idempotency (idempotency_key);
