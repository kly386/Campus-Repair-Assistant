-- RAG 检索日志（增量迁移）
-- 用于管理端排查“为什么命中/为什么没命中”，并支持评估指标统计。

CREATE TABLE IF NOT EXISTS knowledge_retrieval_log (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    user_id BIGINT UNSIGNED NULL COMMENT '提问用户ID',
    conversation_id VARCHAR(64) NULL COMMENT '会话ID',
    diagnosis_session_id BIGINT UNSIGNED NULL COMMENT '关联诊断会话ID',
    query_text TEXT NOT NULL COMMENT '用户原始问题',
    rewritten_query TEXT NULL COMMENT '改写后的查询',
    search_mode VARCHAR(30) NULL COMMENT 'VECTOR/LIKE/HYBRID/BM25/...',
    top_k INT NULL COMMENT '最终返回条数',
    bm25_hits JSON NULL COMMENT 'BM25候选（id/score）',
    vector_hits JSON NULL COMMENT '向量候选（id/score）',
    fused_hits JSON NULL COMMENT '融合结果（id/score/source）',
    reranked_hits JSON NULL COMMENT '重排结果（id/score）',
    final_hits JSON NULL COMMENT '最终采用证据',
    answer_preview VARCHAR(500) NULL COMMENT '答案摘要',
    confidence_score DECIMAL(6,4) NULL COMMENT '置信度',
    has_reliable_evidence TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否有可靠证据',
    latency_ms INT NULL COMMENT '总耗时ms',
    model_latency_ms INT NULL COMMENT '模型耗时ms',
    error_message VARCHAR(500) NULL COMMENT '异常信息',
    gmt_create DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_krlog_user_time (user_id, gmt_create),
    KEY idx_krlog_conv_time (conversation_id, gmt_create),
    KEY idx_krlog_session (diagnosis_session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识检索日志';
