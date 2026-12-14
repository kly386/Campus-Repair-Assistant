-- AI 会话/消息/附件表（增量迁移，不影响现有 diagnosis_session / knowledge_* 表）
-- 执行前请确认已选中目标库：USE campus_repair;

CREATE TABLE IF NOT EXISTS ai_conversation (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '会话ID',
    user_id BIGINT UNSIGNED NOT NULL COMMENT '用户ID',
    title VARCHAR(100) NOT NULL DEFAULT '新会话' COMMENT '会话标题',
    conversation_key VARCHAR(64) NULL COMMENT '前端会话键（兼容现有 diagnosis_session.conversation_id）',
    channel VARCHAR(20) NOT NULL DEFAULT 'WEB' COMMENT '来源渠道 WEB/WECHAT',
    pinned TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否置顶',
    archived TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否归档',
    favorited TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否收藏',
    last_message_at DATETIME NULL COMMENT '最近消息时间',
    last_message_preview VARCHAR(255) NULL COMMENT '最近消息摘要',
    deleted_at DATETIME NULL COMMENT '软删除时间',
    gmt_create DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    gmt_modified DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_ai_conv_user_time (user_id, last_message_at),
    KEY idx_ai_conv_user_deleted (user_id, deleted_at),
    UNIQUE KEY uk_ai_conv_user_key (user_id, conversation_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI会话';

CREATE TABLE IF NOT EXISTS ai_message (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '消息ID',
    conversation_id BIGINT UNSIGNED NOT NULL COMMENT '会话ID',
    user_id BIGINT UNSIGNED NOT NULL COMMENT '所属用户ID（冗余，便于鉴权）',
    role VARCHAR(20) NOT NULL COMMENT 'USER/ASSISTANT/SYSTEM',
    content TEXT NULL COMMENT '消息文本',
    message_type VARCHAR(20) NOT NULL DEFAULT 'TEXT' COMMENT 'TEXT/IMAGE/AUDIO/VIDEO/MIXED',
    structured_data JSON NULL COMMENT '结构化诊断卡片/扩展数据',
    citations JSON NULL COMMENT '知识引用',
    diagnosis_session_id BIGINT UNSIGNED NULL COMMENT '关联 diagnosis_session.id（兼容现有诊断链路）',
    status VARCHAR(20) NOT NULL DEFAULT 'COMPLETED' COMMENT 'PENDING/STREAMING/COMPLETED/FAILED/ABORTED',
    model_info VARCHAR(255) NULL COMMENT '模型信息',
    token_usage JSON NULL COMMENT 'token/耗时等用量',
    error_message VARCHAR(500) NULL COMMENT '失败原因',
    gmt_create DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    gmt_modified DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_ai_msg_conv_time (conversation_id, gmt_create),
    KEY idx_ai_msg_user_time (user_id, gmt_create),
    KEY idx_ai_msg_diag_session (diagnosis_session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI消息';

CREATE TABLE IF NOT EXISTS ai_attachment (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '附件ID',
    user_id BIGINT UNSIGNED NOT NULL COMMENT '上传用户ID',
    storage_key VARCHAR(500) NOT NULL COMMENT '对象存储key',
    original_filename VARCHAR(255) NULL COMMENT '原始文件名',
    mime_type VARCHAR(100) NULL COMMENT 'MIME类型',
    file_size BIGINT UNSIGNED NULL COMMENT '字节数',
    media_type VARCHAR(20) NOT NULL DEFAULT 'FILE' COMMENT 'IMAGE/AUDIO/VIDEO/FILE',
    duration_seconds INT UNSIGNED NULL COMMENT '音视频时长（秒）',
    width INT UNSIGNED NULL COMMENT '图片/视频宽',
    height INT UNSIGNED NULL COMMENT '图片/视频高',
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/PENDING_CLEANUP/DELETED',
    expires_at DATETIME NULL COMMENT '过期时间',
    deleted_at DATETIME NULL COMMENT '删除时间',
    gmt_create DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    gmt_modified DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (id),
    KEY idx_ai_att_user_time (user_id, gmt_create),
    KEY idx_ai_att_status_expire (status, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI附件';

CREATE TABLE IF NOT EXISTS ai_message_attachment (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    message_id BIGINT UNSIGNED NOT NULL COMMENT '消息ID',
    attachment_id BIGINT UNSIGNED NOT NULL COMMENT '附件ID',
    gmt_create DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_ai_msg_att (message_id, attachment_id),
    KEY idx_ai_msg_att_att (attachment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI消息附件关联';

CREATE TABLE IF NOT EXISTS ai_conversation_feedback (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    conversation_id BIGINT UNSIGNED NOT NULL COMMENT '会话ID',
    message_id BIGINT UNSIGNED NULL COMMENT '消息ID',
    user_id BIGINT UNSIGNED NOT NULL COMMENT '用户ID',
    rating VARCHAR(10) NULL COMMENT 'UP/DOWN',
    reason VARCHAR(255) NULL COMMENT '反馈原因',
    comment TEXT NULL COMMENT '补充说明',
    gmt_create DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    PRIMARY KEY (id),
    KEY idx_ai_fb_conv (conversation_id),
    KEY idx_ai_fb_msg (message_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI会话反馈';

