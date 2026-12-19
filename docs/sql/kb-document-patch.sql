-- ============================================================
-- RAG 文档解析与入库 · V1 数据库迁移（增量补丁）
--
-- 说明：
--   1. 本脚本只新增三张表及索引，不修改、不重建、不清空任何现有表。
--   2. 不触碰 docs/sql/install.sql；可在已装机环境直接执行。
--   3. MySQL 保存原始文档与分块的权威记录，Chroma / BM25 为派生索引。
-- ============================================================

-- ------------------------------------------------------------
-- 1. kb_document：原始文档（权威记录）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS kb_document (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    document_name       VARCHAR(255) NOT NULL COMMENT '原始文件名',
    file_type           VARCHAR(20)  NOT NULL COMMENT 'pdf / docx / txt',
    file_path           VARCHAR(512) NOT NULL COMMENT 'MinIO objectKey',
    file_hash           CHAR(64)     NOT NULL COMMENT 'SHA-256 文件哈希',
    category_id         BIGINT       NULL     COMMENT '关联 repair_category.id',
    upload_user_id      BIGINT       NOT NULL COMMENT '上传人',
    document_status     VARCHAR(20)  NOT NULL DEFAULT 'UPLOADED'
                        COMMENT 'UPLOADED/PARSING/CHUNKED/REVIEWING/INDEXING/PUBLISHED/REJECTED/FAILED/OFFLINE',
    version             INT          NOT NULL DEFAULT 1    COMMENT '文档版本号',
    model_version       VARCHAR(50)  NOT NULL DEFAULT 'bge-m3-1024'
                        COMMENT 'Embedding 模型版本，与向量 ID 绑定',
    chunk_count         INT          NOT NULL DEFAULT 0,
    current_version_flag TINYINT     NOT NULL DEFAULT 1    COMMENT '是否当前版本',
    lock_version        INT          NOT NULL DEFAULT 0    COMMENT '乐观锁',
    created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_kb_document_hash_version (file_hash, version),
    KEY idx_kb_document_status (document_status),
    KEY idx_kb_document_category (category_id),
    KEY idx_kb_document_current (current_version_flag)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库原始文档';

-- ------------------------------------------------------------
-- 2. kb_document_chunk：解析后的知识分块（一等检索单元）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS kb_document_chunk (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    document_id         BIGINT       NOT NULL,
    document_version    INT          NOT NULL COMMENT '关联 kb_document.version',
    chunk_index         INT          NOT NULL COMMENT '文档内分块序号',
    chunk_content       TEXT         NOT NULL COMMENT '解析原始文本',
    edited_content      TEXT         NULL     COMMENT '管理员编辑后的文本（优先使用）',
    content_hash        CHAR(64)     NOT NULL COMMENT '分块内容哈希，用于幂等 upsert',
    page_number         INT          NULL     COMMENT '页码（Tika 可获得时）',
    section_title       VARCHAR(255) NULL     COMMENT '章节标题（Tika 可获得时）',
    vector_id           VARCHAR(128) NULL     COMMENT 'Chroma 向量 ID：kbdoc:{chunkId}:{modelVersion}',
    chunk_status        VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE'
                        COMMENT 'ACTIVE / INACTIVE / DELETED',
    review_status       VARCHAR(20)  NOT NULL DEFAULT 'PENDING'
                        COMMENT 'PENDING / APPROVED / REJECTED',
    vector_index_status VARCHAR(20)  NOT NULL DEFAULT 'PENDING'
                        COMMENT 'PENDING / READY / FAILED / SKIPPED（通道未启用）',
    bm25_index_status   VARCHAR(20)  NOT NULL DEFAULT 'PENDING'
                        COMMENT 'PENDING / READY / FAILED / SKIPPED',
    token_count         INT          NULL,
    model_version       VARCHAR(50)  NULL,
    created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_kb_chunk_doc_version_index (document_id, document_version, chunk_index),
    KEY idx_kb_chunk_document (document_id),
    KEY idx_kb_chunk_visible (chunk_status, review_status),
    KEY idx_kb_chunk_vector (vector_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文档解析分块';

-- ------------------------------------------------------------
-- 3. kb_ingestion_task：解析与索引任务（失败恢复 / 断点续跑）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS kb_ingestion_task (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    document_id         BIGINT       NOT NULL,
    task_status         VARCHAR(20)  NOT NULL DEFAULT 'WAITING'
                        COMMENT 'WAITING / PROCESSING / SUCCESS / FAILED',
    stage               VARCHAR(20)  NOT NULL DEFAULT 'PARSE'
                        COMMENT 'PARSE / CHUNK / EMBED / VECTOR_INDEX / BM25_INDEX',
    progress            INT          NOT NULL DEFAULT 0,
    total_chunks        INT          NOT NULL DEFAULT 0,
    processed_chunks    INT          NOT NULL DEFAULT 0,
    error_message       TEXT         NULL,
    idempotency_key     VARCHAR(128) NULL     COMMENT '幂等键，重试不重复计数',
    retry_count         INT          NOT NULL DEFAULT 0,
    max_retry           INT          NOT NULL DEFAULT 3,
    heartbeat           DATETIME     NULL     COMMENT '重启恢复时判活',
    start_time          DATETIME     NULL,
    finish_time         DATETIME     NULL,
    created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_kb_task_document (document_id),
    KEY idx_kb_task_status_stage (task_status, stage),
    KEY idx_kb_task_idempotency (idempotency_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文档入库任务';
