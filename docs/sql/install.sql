-- ============================================================
-- 校园快修助手：数据库增量对齐脚本（唯一 SQL 文件）
--
-- 适用对象：已经拥有 29 张基础表的组员机器（本地库或集群主库）。
-- 本文件只包含“她们已有的表之外”的差异，不重复创建已有表：
--   1) knowledge_base / knowledge_history 的 V2 字段与索引
--   2) 新增表 knowledge_step（步骤表）
--   3) 5 张 AI 会话/附件表 + knowledge_retrieval_log（共 7 张新表）
--   4) order_status_log.request_key 与两个缺失权限
--   5) 全量知识库种子：清空三表后写入 200 条知识 + 600 条步骤
--
-- 用法（仓库根目录）：
--   mysql -uroot -p --default-character-set=utf8mb4 < docs\sql\install.sql
--
-- 执行后需同步 Chroma（启动后端自动同步或管理页点“同步 Chroma”）。
-- ============================================================

USE campus_repair;
SET NAMES utf8mb4;

-- ------------------------------------------------------------
-- [01] knowledge-upgrade-v2.sql（仅 V2 字段/索引/knowledge_step）
-- ------------------------------------------------------------
-- ============================================================
-- 校园快修助手：知识库 V2 结构化升级（阶段二）
--
-- 目标：
--   1. knowledge_base 增加结构化维修字段与索引状态
--   2. knowledge_history 增加 V2 快照字段与 steps_json
--   3. 新建 knowledge_step 步骤表
--   4. 为旧数据补默认值（不推断未知设备/安全等级）
--
-- 安全/兼容：
--   - 幂等：可重复执行
--   - 不删除旧字段、不改旧数据语义
--   - 不自动推断 equipment_type/safety_level 等未知业务字段
--   - 不覆盖已有知识内容
--
-- 用法（仓库根目录，必须显式 utf8mb4）：
--   mysql -uroot -p --default-character-set=utf8mb4 < docs/sql/knowledge-upgrade-v2.sql
-- ============================================================



SET NAMES utf8mb4;

-- ------------------------------------------------------------
-- [01] knowledge_base: V2 结构化字段
-- ------------------------------------------------------------
SET @db := DATABASE();

-- equipment_type
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='equipment_type'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `equipment_type` VARCHAR(50) DEFAULT NULL COMMENT ''设备类型'' AFTER `is_deleted`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- fault_type
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='fault_type'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `fault_type` VARCHAR(80) DEFAULT NULL COMMENT ''故障类型'' AFTER `equipment_type`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- symptom
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='symptom'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `symptom` TEXT DEFAULT NULL COMMENT ''规范化故障现象'' AFTER `fault_type`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- synonyms
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='synonyms'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `synonyms` JSON DEFAULT NULL COMMENT ''口语同义表达(JSON数组)'' AFTER `symptom`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- possible_causes
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='possible_causes'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `possible_causes` JSON DEFAULT NULL COMMENT ''可能原因(JSON数组)'' AFTER `synonyms`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- safety_level
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='safety_level'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `safety_level` VARCHAR(20) DEFAULT NULL COMMENT ''安全等级: LOW/MEDIUM/HIGH'' AFTER `possible_causes`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- self_check_allowed
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='self_check_allowed'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `self_check_allowed` TINYINT(1) DEFAULT NULL COMMENT ''是否允许学生简单观察/检查'' AFTER `safety_level`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- report_condition
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='report_condition'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `report_condition` TEXT DEFAULT NULL COMMENT ''必须报修条件'' AFTER `self_check_allowed`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- content_version
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='content_version'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `content_version` INT UNSIGNED NOT NULL DEFAULT 1 COMMENT ''内容版本号'' AFTER `report_condition`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- index_status
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='index_status'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `index_status` VARCHAR(20) NOT NULL DEFAULT ''PENDING'' COMMENT ''索引状态: PENDING/READY/FAILED/OFFLINE'' AFTER `content_version`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- index_modified_at
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='index_modified_at'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD COLUMN `index_modified_at` DATETIME DEFAULT NULL COMMENT ''最近索引时间'' AFTER `index_status`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- [02] knowledge_history: V2 快照字段
-- ------------------------------------------------------------
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='keyword'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `keyword` VARCHAR(100) DEFAULT NULL COMMENT ''快照:关键词'' AFTER `operator_id`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='category_id'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `category_id` BIGINT UNSIGNED DEFAULT NULL COMMENT ''快照:故障类别ID'' AFTER `keyword`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='equipment_type'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `equipment_type` VARCHAR(50) DEFAULT NULL COMMENT ''快照:设备类型'' AFTER `operator_id`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='fault_type'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `fault_type` VARCHAR(80) DEFAULT NULL COMMENT ''快照:故障类型'' AFTER `equipment_type`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='symptom'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `symptom` TEXT DEFAULT NULL COMMENT ''快照:规范化故障现象'' AFTER `fault_type`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='synonyms'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `synonyms` JSON DEFAULT NULL COMMENT ''快照:口语同义表达'' AFTER `symptom`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='possible_causes'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `possible_causes` JSON DEFAULT NULL COMMENT ''快照:可能原因'' AFTER `synonyms`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='safety_level'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `safety_level` VARCHAR(20) DEFAULT NULL COMMENT ''快照:安全等级'' AFTER `possible_causes`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='self_check_allowed'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `self_check_allowed` TINYINT(1) DEFAULT NULL COMMENT ''快照:是否允许学生检查'' AFTER `safety_level`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='report_condition'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `report_condition` TEXT DEFAULT NULL COMMENT ''快照:必须报修条件'' AFTER `self_check_allowed`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='content_version'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `content_version` INT UNSIGNED DEFAULT NULL COMMENT ''快照:内容版本号'' AFTER `report_condition`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='steps_json'),
  'SELECT 1',
  'ALTER TABLE `knowledge_history` ADD COLUMN `steps_json` JSON DEFAULT NULL COMMENT ''快照:步骤JSON'' AFTER `content_version`'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- [03] knowledge_step 步骤表
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `knowledge_step` (
  `id`                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '步骤ID',
  `knowledge_id`          BIGINT UNSIGNED NOT NULL COMMENT '知识ID(逻辑关联knowledge_base.id)',
  `step_order`            INT UNSIGNED    NOT NULL COMMENT '步骤顺序，从1开始',
  `instruction`           TEXT            NOT NULL COMMENT '操作或观察说明',
  `success_criteria`      TEXT            DEFAULT NULL COMMENT '成功判据',
  `risk_level`            VARCHAR(20)     DEFAULT NULL COMMENT '风险等级: LOW/MEDIUM/HIGH',
  `requires_professional` TINYINT(1)      NOT NULL DEFAULT 0 COMMENT '是否必须由专业人员处理',
  `gmt_create`            DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `gmt_modified`          DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  CONSTRAINT `pk_knowledge_step_id` PRIMARY KEY (`id`),
  KEY `idx_knowledge_step_kid_order` (`knowledge_id`, `step_order`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库结构化步骤表';

-- ------------------------------------------------------------
-- [04] 索引（幂等）
-- ------------------------------------------------------------
SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND INDEX_NAME='idx_kb_equipment_type'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD INDEX `idx_kb_equipment_type` (`equipment_type`)'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND INDEX_NAME='idx_kb_safety_level'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD INDEX `idx_kb_safety_level` (`safety_level`)'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @sql := (SELECT IF(
  EXISTS(SELECT 1 FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND INDEX_NAME='idx_kb_index_status'),
  'SELECT 1',
  'ALTER TABLE `knowledge_base` ADD INDEX `idx_kb_index_status` (`index_status`)'
));
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- [05] 旧数据兼容默认值（不推断未知业务字段）
-- ------------------------------------------------------------
UPDATE `knowledge_base`
SET `content_version` = 1
WHERE `content_version` IS NULL;

UPDATE `knowledge_base`
SET `index_status` = CASE
  WHEN `review_status` = 'APPROVED' AND `is_deleted` = 0 THEN 'PENDING'
  WHEN `review_status` = 'PENDING' THEN 'PENDING'
  ELSE 'OFFLINE'
END
WHERE `index_status` IS NULL OR `index_status` = '' OR `index_status` = 'PENDING';

-- 已有 APPROVED 知识标记为待索引，后续由缓存重建/启动加载进入正式检索。
-- 不设置 index_modified_at，不推断 equipment_type/safety_level/self_check_allowed。

-- ------------------------------------------------------------
-- [06] 校验
-- ------------------------------------------------------------
SELECT
  (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='content_version') AS kb_content_version_col,
  (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_base' AND COLUMN_NAME='index_status') AS kb_index_status_col,
  (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='keyword') AS kh_keyword_col,
  (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='category_id') AS kh_category_id_col,
  (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_history' AND COLUMN_NAME='steps_json') AS kh_steps_json_col,
  (SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA=@db AND TABLE_NAME='knowledge_step') AS knowledge_step_table;

-- ------------------------------------------------------------
-- [02] ai-conversation-patch.sql（5 张 AI 会话/附件表）
-- ------------------------------------------------------------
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

-- ------------------------------------------------------------
-- [03] ai-rag-log-patch.sql（检索日志表）
-- ------------------------------------------------------------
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

-- ------------------------------------------------------------
-- [04] progress-tracking-patch.sql（幂等键 + order:progress）
-- ------------------------------------------------------------
-- =====================================================================
-- 进度跟踪模块增量脚本（可重复执行）
-- 前置：docs/sql/init.sql、auth-rbac.sql、auth-seed.sql
-- 内容：状态日志幂等键、order:progress 权限、学生/师傅角色授权
-- 说明：init.sql 已内置 request_key 与唯一键，本脚本只对旧库补齐，重复执行安全。
-- =====================================================================
SET NAMES utf8mb4;

SET @col_exists = (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_status_log'
      AND COLUMN_NAME = 'request_key'
);
SET @ddl = IF(@col_exists = 0,
    'ALTER TABLE `order_status_log` ADD COLUMN `request_key` VARCHAR(64) DEFAULT NULL AFTER `remark`',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @idx_exists = (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_status_log'
      AND INDEX_NAME = 'uk_order_request'
);
SET @ddl = IF(@idx_exists = 0,
    'ALTER TABLE `order_status_log` ADD UNIQUE KEY `uk_order_request` (`order_id`, `request_key`)',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
SELECT 'order:progress', '推进工单进度', 'API', NULL, NULL, NULL,
       '/api/orders/*/status', 'PUT', NULL, 14
WHERE NOT EXISTS (SELECT 1 FROM `permission` p WHERE p.`code` = 'order:progress');

INSERT INTO `role_permission` (`role_id`, `permission_id`)
SELECT r.`id`, p.`id`
FROM `role` r, `permission` p
WHERE r.`code` IN ('STUDENT', 'WORKER')
  AND p.`code` = 'order:progress'
  AND NOT EXISTS (
      SELECT 1 FROM `role_permission` rp
      WHERE rp.`role_id` = r.`id` AND rp.`permission_id` = p.`id`
  );

-- ------------------------------------------------------------
-- [05] evaluation-patch.sql（仅 order:evaluate 权限）
-- ------------------------------------------------------------
-- order:evaluate 权限（学生可提交服务评价）
INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
SELECT 'order:evaluate', '提交服务评价', 'API', NULL, NULL, NULL,
       '/api/evaluations', 'POST', NULL, 15
WHERE NOT EXISTS (SELECT 1 FROM `permission` p WHERE p.`code` = 'order:evaluate');

INSERT INTO `role_permission` (`role_id`, `permission_id`)
SELECT r.`id`, p.`id`
FROM `role` r, `permission` p
WHERE r.`code` = 'STUDENT'
  AND p.`code` = 'order:evaluate'
  AND NOT EXISTS (
      SELECT 1 FROM `role_permission` rp
      WHERE rp.`role_id` = r.`id` AND rp.`permission_id` = p.`id`
  );

-- ------------------------------------------------------------
-- [05.1] evaluation-center-menu.sql（服务评价 / 消息中心菜单与授权）
-- ------------------------------------------------------------
INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `icon`, `sort_no`, `is_deleted`, `gmt_create`, `gmt_modified`)
VALUES ('menu:evaluation', '服务评价', 'MENU', NULL, '/evaluations', 'Evaluations', 'Star', 10, 0, NOW(), NOW())
ON DUPLICATE KEY UPDATE
    `name` = VALUES(`name`),
    `route_path` = VALUES(`route_path`),
    `component` = VALUES(`component`),
    `icon` = VALUES(`icon`),
    `sort_no` = VALUES(`sort_no`),
    `is_deleted` = 0;

SET @eval_menu_id = (SELECT `id` FROM `permission` WHERE `code` = 'menu:evaluation' AND `type` = 'MENU' LIMIT 1);

INSERT INTO `role_permission` (`role_id`, `permission_id`, `gmt_create`)
SELECT r.`id`, @eval_menu_id, NOW()
FROM `role` r
WHERE r.`is_deleted` = 0
  AND r.`code` IN ('STUDENT', 'ADMIN')
  AND NOT EXISTS (
      SELECT 1 FROM `role_permission` rp
      WHERE rp.`role_id` = r.`id` AND rp.`permission_id` = @eval_menu_id
  );

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `icon`, `sort_no`, `is_deleted`, `gmt_create`, `gmt_modified`)
VALUES ('menu:notifications', '消息中心', 'MENU', NULL, '/notifications', 'Notifications', 'Bell', 11, 0, NOW(), NOW())
ON DUPLICATE KEY UPDATE
    `name` = VALUES(`name`),
    `route_path` = VALUES(`route_path`),
    `component` = VALUES(`component`),
    `icon` = VALUES(`icon`),
    `sort_no` = VALUES(`sort_no`),
    `is_deleted` = 0;

SET @notice_menu_id = (SELECT `id` FROM `permission` WHERE `code` = 'menu:notifications' AND `type` = 'MENU' LIMIT 1);

INSERT INTO `role_permission` (`role_id`, `permission_id`, `gmt_create`)
SELECT r.`id`, @notice_menu_id, NOW()
FROM `role` r
WHERE r.`is_deleted` = 0
  AND NOT EXISTS (
      SELECT 1 FROM `role_permission` rp
      WHERE rp.`role_id` = r.`id` AND rp.`permission_id` = @notice_menu_id
  );

-- ------------------------------------------------------------
-- [05.2] evaluation-event-mq.sql（评价事件 Kafka Outbox + 幂等日志）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `mq_outbox` (
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `message_id`    VARCHAR(64)  NOT NULL COMMENT '稳定消息ID(消费幂等键)',
    `topic`         VARCHAR(100) NOT NULL COMMENT '目标Kafka topic',
    `message_key`   VARCHAR(100) NOT NULL COMMENT '分区键(评价事件=orderId)',
    `payload`       LONGTEXT     NOT NULL COMMENT '事件JSON',
    `status`        VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SENT/FAILED',
    `retry_count`   INT          NOT NULL DEFAULT 0 COMMENT '已重试次数',
    `next_retry_at` DATETIME     DEFAULT NULL COMMENT '下次重试时间',
    `last_error`    VARCHAR(500) DEFAULT NULL COMMENT '最近一次失败原因',
    `gmt_create`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `gmt_modified`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_mq_outbox_message` (`message_id`),
    KEY `idx_mq_outbox_status_retry` (`status`, `next_retry_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='本地消息表(Outbox)';

CREATE TABLE IF NOT EXISTS `mq_consume_log` (
    `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `message_id` VARCHAR(64)  NOT NULL COMMENT '消息ID',
    `topic`      VARCHAR(100) DEFAULT NULL COMMENT '来源topic',
    `status`     VARCHAR(20)  NOT NULL DEFAULT 'DONE' COMMENT '处理状态',
    `gmt_create` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_mq_consume_message` (`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消费幂等去重日志';

-- ------------------------------------------------------------
-- [05.3] security-encryption-patch.sql（数据库敏感字段加密列宽 + 盲索引列）
-- ------------------------------------------------------------
ALTER TABLE `user`
    MODIFY COLUMN `real_name` VARCHAR(255) NOT NULL COMMENT '姓名（开启DB_CRYPTO_KEY后为AES-GCM密文）',
    MODIFY COLUMN `phone` VARCHAR(255) DEFAULT NULL COMMENT '手机号（可加密）',
    MODIFY COLUMN `email` VARCHAR(255) DEFAULT NULL COMMENT '邮箱（可加密）',
    MODIFY COLUMN `wx_openid` VARCHAR(255) DEFAULT NULL COMMENT '微信openid（可加密）';

ALTER TABLE `repair_order`
    MODIFY COLUMN `contact_phone` VARCHAR(255) DEFAULT NULL COMMENT '联系电话（开启DB_CRYPTO_KEY后为AES-GCM密文）',
    MODIFY COLUMN `backup_phone` VARCHAR(255) DEFAULT NULL COMMENT '备用电话（开启DB_CRYPTO_KEY后为AES-GCM密文）';

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD COLUMN `phone_hash` VARCHAR(64) DEFAULT NULL', 'SELECT 1')
            FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND COLUMN_NAME='phone_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD COLUMN `email_hash` VARCHAR(64) DEFAULT NULL', 'SELECT 1')
            FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND COLUMN_NAME='email_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD COLUMN `wx_hash` VARCHAR(64) DEFAULT NULL', 'SELECT 1')
            FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND COLUMN_NAME='wx_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD KEY `idx_user_phone_hash` (`phone_hash`)', 'SELECT 1')
            FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND INDEX_NAME='idx_user_phone_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD KEY `idx_user_email_hash` (`email_hash`)', 'SELECT 1')
            FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND INDEX_NAME='idx_user_email_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD KEY `idx_user_wx_hash` (`wx_hash`)', 'SELECT 1')
            FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND INDEX_NAME='idx_user_wx_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

-- ------------------------------------------------------------
-- [06] knowledge-full-seed.sql（全量统一种子）
-- ------------------------------------------------------------
-- 校园快修助手：全量知识库统一种子（三表清空后写入约 200 条）
-- 警告：本脚本会 TRUNCATE knowledge_base / knowledge_history / knowledge_step，请勿在已手工修改知识的库上直接执行。
-- 所有机器执行同一脚本后，知识 ID 与 Chroma kb:<id> 完全一致；执行后同步 Chroma。
SET FOREIGN_KEY_CHECKS=0;
TRUNCATE TABLE `knowledge_step`;
TRUNCATE TABLE `knowledge_history`;
TRUNCATE TABLE `knowledge_base`;
ALTER TABLE `knowledge_base` AUTO_INCREMENT=2;
ALTER TABLE `knowledge_step` AUTO_INCREMENT=1001;
SET FOREIGN_KEY_CHECKS=1;

INSERT INTO `knowledge_base` (`id`,`title`,`keyword`,`question`,`answer`,`category_id`,`source`,`source_order_id`,`helpful`,`review_status`,`embedding`,`is_deleted`,`equipment_type`,`fault_type`,`symptom`,`synonyms`,`possible_causes`,`safety_level`,`self_check_allowed`,`report_condition`,`content_version`,`index_status`,`index_modified_at`) VALUES
(2,_utf8mb4'电热水器不加热',_utf8mb4'热水器,不加热,温控器,加热管',_utf8mb4'电热水器插电后不加热，指示灯亮但不升温怎么办？',_utf8mb4'1.检查温控器档位是否调到最低；2.复位漏电保护开关（按一下复位按钮即可）；3.若仍不加热，多为加热管烧断，需要更换加热管，建议报修师傅处理。成功判据：加热指示灯亮起且水温逐步上升即为成功；档位与漏保都正常仍不升温，即可判定需报修换加热管。',1,_utf8mb4'MANUAL',NULL,2,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热',_utf8mb4'水器不加热',_utf8mb4'电热水器插电后不加热，指示灯亮但不升温怎么办？',_utf8mb4'["热水器,不加热,温控器,加热管", "电热水器不加热", "电热水器插电后不加热，指示灯亮但不升温怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(3,_utf8mb4'电热水器水温忽冷忽热',_utf8mb4'热水器,水温,忽冷忽热,水压',_utf8mb4'洗澡时热水器水温忽冷忽热怎么办？',_utf8mb4'1.确认热水阀门是否全开，避免洗澡时同时开多个水龙头；2.检查混水阀是否松动，向冷水侧微调；3.若水压波动大或热水器频繁启停，属于设备故障，建议报修。成功判据：同一时间只用一个热水龙头时水温稳定即为成功；水压波动仍明显即判为设备故障需报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热',_utf8mb4'水器水温忽冷忽热',_utf8mb4'洗澡时热水器水温忽冷忽热怎么办？',_utf8mb4'["热水器,水温,忽冷忽热,水压", "电热水器水温忽冷忽热", "洗澡时热水器水温忽冷忽热怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(4,_utf8mb4'路由器亮红灯断网',_utf8mb4'路由器,红灯,断网,校园网',_utf8mb4'宿舍路由器亮红灯，全屋断网怎么办？',_utf8mb4'1.断电重启光猫和路由器，等待 2 分钟；2.检查网线是否插紧；3.登录校园网认证页面重新认证；4.若光猫亮红灯说明线路故障，报修运营商。成功判据：重启后路由指示灯恢复常亮、网页能打开即为成功；光猫仍亮红灯即判为线路故障。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由',_utf8mb4'器亮红灯断网',_utf8mb4'宿舍路由器亮红灯，全屋断网怎么办？',_utf8mb4'["路由器,红灯,断网,校园网", "路由器亮红灯断网", "宿舍路由器亮红灯，全屋断网怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(5,_utf8mb4'宿舍断电跳闸',_utf8mb4'跳闸,断电,空开,电闸',_utf8mb4'宿舍突然全部断电了怎么办？',_utf8mb4'1.找到宿舍电闸箱，查看空气开关是否跳到 OFF 位；2.先拔掉大功率电器（电吹风、电煮锅等）再合闸；3.反复跳闸说明有短路或漏电，立即报修。成功判据：拔掉大功率电器后合闸不再跳即为成功；反复跳闸即判为短路或漏电，停止合闸并报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'宿舍',_utf8mb4'断电跳闸',_utf8mb4'宿舍突然全部断电了怎么办？',_utf8mb4'["跳闸,断电,空开,电闸", "宿舍断电跳闸", "宿舍突然全部断电了怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(6,_utf8mb4'水龙头漏水',_utf8mb4'水龙头,漏水,阀门,垫片',_utf8mb4'水龙头关不紧一直滴水怎么办？',_utf8mb4'1.顺时针拧紧阀芯试试；2.滴水不止说明阀芯垫片老化，可自行更换阀芯；3.动手能力有限建议报修，师傅带全套工具可快速换好。成功判据：拧紧阀芯后不再滴水即为成功；仍持续滴水即判为垫片老化，需报修更换。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙',_utf8mb4'头漏水',_utf8mb4'水龙头关不紧一直滴水怎么办？',_utf8mb4'["水龙头,漏水,阀门,垫片", "水龙头漏水", "水龙头关不紧一直滴水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(7,_utf8mb4'门锁打不开',_utf8mb4'门锁,打不开,锁芯,钥匙',_utf8mb4'宿舍门锁钥匙拧不动打不开怎么办？',_utf8mb4'1.往锁孔里滴少量铅笔芯粉或润滑油再试；2.检查是否门体变形导致锁舌卡住，可轻轻推门同时拧钥匙；3.切勿暴力踹门，直接报修换锁芯更安全。成功判据：润滑或推门辅助后钥匙能顺畅转动即为成功；仍打不开即报修换锁芯，不要暴力开门。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门锁',_utf8mb4'打不开',_utf8mb4'宿舍门锁钥匙拧不动打不开怎么办？',_utf8mb4'["门锁,打不开,锁芯,钥匙", "门锁打不开", "宿舍门锁钥匙拧不动打不开怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(8,_utf8mb4'台灯不亮',_utf8mb4'台灯,不亮,灯泡,接触不良',_utf8mb4'台灯突然不亮了怎么排查？',_utf8mb4'1.先换一个灯泡测试，这是最常见原因；2.检查插头和开关处接触是否松动；3.若灯泡和接触都正常，是灯座线路问题，报修处理。成功判据：换灯泡后能正常亮即为成功；灯泡与接触均正常仍不亮，即判为灯座线路故障。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'台灯',_utf8mb4'不亮',_utf8mb4'台灯突然不亮了怎么排查？',_utf8mb4'["台灯,不亮,灯泡,接触不良", "台灯不亮", "台灯突然不亮了怎么排查？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(9,_utf8mb4'马桶堵塞',_utf8mb4'马桶,堵塞,疏通,皮搋子',_utf8mb4'宿舍马桶堵了怎么办？',_utf8mb4'1.用皮搋子对准排水口反复抽压 5 到 10 次；2.倒入热水加洗洁精静置 20 分钟再冲；3.不要用铁丝乱捅会刮伤陶瓷；4.疏通无效报修专业疏通。成功判据：皮搋子疏通后能正常冲水即为成功；仍不下水即报修专业疏通。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶',_utf8mb4'堵塞',_utf8mb4'宿舍马桶堵了怎么办？',_utf8mb4'["马桶,堵塞,疏通,皮搋子", "马桶堵塞", "宿舍马桶堵了怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(10,_utf8mb4'水龙头出水量小',_utf8mb4'水龙头,出水小,水压,滤网',_utf8mb4'水龙头出水越来越小，水流很细怎么办？',_utf8mb4'1.拆下水龙头起泡器，冲洗滤网上的水垢和泥沙；2.检查角阀是否完全打开；3.整间宿舍都变小可能是水压问题，报修师傅上门检查。成功判据：清洗起泡器滤网后水流恢复即为成功；全屋出水都小即判为水压问题。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙',_utf8mb4'头出水量小',_utf8mb4'水龙头出水越来越小，水流很细怎么办？',_utf8mb4'["水龙头,出水小,水压,滤网", "水龙头出水量小", "水龙头出水越来越小，水流很细怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(11,_utf8mb4'花洒出水忽大忽小',_utf8mb4'花洒,出水不均,水压,堵塞',_utf8mb4'洗澡花洒出水忽大忽小还刺痛皮肤怎么办？',_utf8mb4'1.拆下花洒面板用白醋浸泡除水垢；2.检查花洒软管是否被压弯打结；3.清理后仍不稳定可能是混水阀或水压问题，报修处理。成功判据：除垢理顺软管后出水均匀即为成功；仍忽大忽小即报修检查混水阀或水压。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'花洒',_utf8mb4'出水忽大忽小',_utf8mb4'洗澡花洒出水忽大忽小还刺痛皮肤怎么办？',_utf8mb4'["花洒,出水不均,水压,堵塞", "花洒出水忽大忽小", "洗澡花洒出水忽大忽小还刺痛皮肤怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(12,_utf8mb4'洗手池下水管漏水',_utf8mb4'洗手池,下水管,漏水,存水弯',_utf8mb4'洗手池下面一直滴水怎么办？',_utf8mb4'1.先拧紧下水器与台盆之间的螺母；2.检查存水弯接口胶垫是否错位，重新旋紧；3.用干纸巾擦干后观察半小时，仍漏水就报修更换管件。成功判据：重新旋紧接口并用干纸巾观察后不再渗水即为成功；仍滴水即报修换管件。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗手',_utf8mb4'池下水管漏水',_utf8mb4'洗手池下面一直滴水怎么办？',_utf8mb4'["洗手池,下水管,漏水,存水弯", "洗手池下水管漏水", "洗手池下面一直滴水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(13,_utf8mb4'地漏反味返水',_utf8mb4'地漏,反味,返水,防臭芯',_utf8mb4'卫生间地漏有臭味还往上返水怎么办？',_utf8mb4'1.取出地漏芯清洗毛发和污垢，装回防臭芯；2.往地漏倒一盆清水建立水封；3.冲洗后仍返水说明管道堵塞，报修疏通。成功判据：清洗地漏芯补水后无臭味不返水即为成功；仍返水即判为管道堵塞报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'地漏',_utf8mb4'反味返水',_utf8mb4'卫生间地漏有臭味还往上返水怎么办？',_utf8mb4'["地漏,反味,返水,防臭芯", "地漏反味返水", "卫生间地漏有臭味还往上返水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(14,_utf8mb4'卫生间天花板渗水',_utf8mb4'天花板,渗水,漏水,楼上',_utf8mb4'卫生间天花板出现水渍、滴水怎么办？',_utf8mb4'1.先拍照记录渗水位置和时间；2.暂时避开渗水区域，防止滑倒；3.及时报修并说明是否楼上用水后加重，师傅会检查管道和防水层。成功判据：避开渗水区并拍照记录后即完成初步处理；渗水持续即需报修检查管道防水层。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'卫生',_utf8mb4'间天花板渗水',_utf8mb4'卫生间天花板出现水渍、滴水怎么办？',_utf8mb4'["天花板,渗水,漏水,楼上", "卫生间天花板渗水", "卫生间天花板出现水渍、滴水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(15,_utf8mb4'水管接头滴水',_utf8mb4'水管,接头,滴水,角阀',_utf8mb4'洗手台下面的水管接头一直渗水怎么办？',_utf8mb4'1.关闭角阀，用干布擦干接头；2.用扳手轻轻拧紧接口螺母，不要过度用力；3.拧紧后仍渗水说明密封圈老化，报修更换。成功判据：关闭角阀擦干后拧紧接头不再渗水即为成功；仍渗水即判为密封圈老化报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水管',_utf8mb4'接头滴水',_utf8mb4'洗手台下面的水管接头一直渗水怎么办？',_utf8mb4'["水管,接头,滴水,角阀", "水管接头滴水", "洗手台下面的水管接头一直渗水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(16,_utf8mb4'电热水器漏水',_utf8mb4'热水器,漏水,安全阀,进水阀',_utf8mb4'电热水器底部漏水还能继续用吗？',_utf8mb4'1.立即拔掉电源插头，关闭进水阀；2.不要继续洗澡或触摸漏电部位；3.拍照记录漏水位置并报修，师傅确认后再恢复使用。成功判据：拔电源关进水阀即完成安全处置；底部持续漏水必须报修确认后才能复用。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热',_utf8mb4'水器漏水',_utf8mb4'电热水器底部漏水还能继续用吗？',_utf8mb4'["热水器,漏水,安全阀,进水阀", "电热水器漏水", "电热水器底部漏水还能继续用吗？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(17,_utf8mb4'电热水器跳闸',_utf8mb4'热水器,跳闸,漏电保护,大功率',_utf8mb4'一开电热水器就跳闸怎么办？',_utf8mb4'1.先断开热水器电源，复位空开；2.检查是否同时使用电吹风等大功率电器；3.单独开启仍跳闸可能是漏电或加热管故障，停止使用并报修。成功判据：单独开启不再跳闸即为成功；仍跳闸即判为漏电或加热管故障，停用并报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热',_utf8mb4'水器跳闸',_utf8mb4'一开电热水器就跳闸怎么办？',_utf8mb4'["热水器,跳闸,漏电保护,大功率", "电热水器跳闸", "一开电热水器就跳闸怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(18,_utf8mb4'淋浴水温调节失灵',_utf8mb4'淋浴,水温,混水阀,调节失灵',_utf8mb4'淋浴开关调不动，水温只能烫或只能冷怎么办？',_utf8mb4'1.轻轻来回转动混水阀手柄，不要硬拧；2.清理阀柄周围水垢；3.阀芯损坏会导致无法调温，报修更换混水阀。成功判据：清理水垢后手柄能顺畅调温即为成功；阀芯损坏即报修更换混水阀。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'淋浴',_utf8mb4'水温调节失灵',_utf8mb4'淋浴开关调不动，水温只能烫或只能冷怎么办？',_utf8mb4'["淋浴,水温,混水阀,调节失灵", "淋浴水温调节失灵", "淋浴开关调不动，水温只能烫或只能冷怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(19,_utf8mb4'开水器不出热水',_utf8mb4'开水器,不出热水,指示灯,宿舍楼',_utf8mb4'宿舍楼开水器不出热水怎么办？',_utf8mb4'1.查看设备是否显示加热中或故障代码；2.确认刷卡或扫码流程是否完成；3.长时间无热水不要自行拆机，联系宿管或报修。成功判据：设备显示正常加热且能放出热水即为成功；长时间无热水不要拆机，联系宿管或报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'开水',_utf8mb4'器不出热水',_utf8mb4'宿舍楼开水器不出热水怎么办？',_utf8mb4'["开水器,不出热水,指示灯,宿舍楼", "开水器不出热水", "宿舍楼开水器不出热水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(20,_utf8mb4'饮水机漏水',_utf8mb4'饮水机,漏水,水桶,接口',_utf8mb4'饮水机不断漏水怎么处理？',_utf8mb4'1.先拔掉电源，检查水桶是否放正、桶口是否破损；2.擦干聪明座和接口后重新安装水桶；3.仍漏水可能是内部阀门损坏，报修更换。成功判据：水桶放正接口擦干后不再漏水即为成功；仍漏水即内部阀门损坏报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'饮水',_utf8mb4'机漏水',_utf8mb4'饮水机不断漏水怎么处理？',_utf8mb4'["饮水机,漏水,水桶,接口", "饮水机漏水", "饮水机不断漏水怎么处理？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(21,_utf8mb4'插座没电',_utf8mb4'插座,没电,空开,插排',_utf8mb4'墙上插座突然没电，充电器插上去没反应怎么办？',_utf8mb4'1.换一个已知正常的电器测试，排除电器本身故障；2.检查对应空开是否跳闸，复位后再试；3.单个插座仍无电不要自行拆开，报修检查线路。成功判据：换电器测试并复位空开后插座恢复供电即为成功；单插座仍无电不要拆开，报修查线。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座',_utf8mb4'没电',_utf8mb4'墙上插座突然没电，充电器插上去没反应怎么办？',_utf8mb4'["插座,没电,空开,插排", "插座没电", "墙上插座突然没电，充电器插上去没反应怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(22,_utf8mb4'插座发烫有焦味',_utf8mb4'插座,发烫,焦味,异味,安全',_utf8mb4'插座摸起来发烫还有塑料焦味怎么办？',_utf8mb4'1.立即停止使用并拔掉插头，必要时先断开对应空开；2.不要继续插电测试，也不要自行拆修；3.远离易燃物并尽快报修，由师傅检查更换。成功判据：停用断电并远离易燃物即完成安全处置；焦味未消除前不得再通电，尽快报修更换。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座',_utf8mb4'发烫有焦味',_utf8mb4'插座摸起来发烫还有塑料焦味怎么办？',_utf8mb4'["插座,发烫,焦味,异味,安全", "插座发烫有焦味", "插座摸起来发烫还有塑料焦味怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(23,_utf8mb4'空气开关反复跳闸',_utf8mb4'空开,反复跳闸,短路,漏电',_utf8mb4'空气开关合上几分钟又跳闸怎么办？',_utf8mb4'1.先拔掉所有大功率电器再试合一次；2.若仍跳闸，说明线路或设备存在短路、漏电；3.不要反复强行合闸，报修排查。成功判据：拔掉大功率电器后合闸稳定即为成功；仍跳闸即判为线路短路漏电，报修排查。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空气',_utf8mb4'开关反复跳闸',_utf8mb4'空气开关合上几分钟又跳闸怎么办？',_utf8mb4'["空开,反复跳闸,短路,漏电", "空气开关反复跳闸", "空气开关合上几分钟又跳闸怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(24,_utf8mb4'宿舍灯不亮',_utf8mb4'宿舍灯,不亮,灯管,镇流器',_utf8mb4'宿舍顶灯突然不亮了怎么办？',_utf8mb4'1.确认空开没有跳闸，开关是否接触良好；2.更换同规格灯管测试；3.换灯后仍不亮可能是镇流器或线路问题，报修处理。成功判据：换同规格灯管后能亮即为成功；仍不亮即判为镇流器或线路故障报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'宿舍',_utf8mb4'灯不亮',_utf8mb4'宿舍顶灯突然不亮了怎么办？',_utf8mb4'["宿舍灯,不亮,灯管,镇流器", "宿舍灯不亮", "宿舍顶灯突然不亮了怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(25,_utf8mb4'灯管闪烁',_utf8mb4'灯管,闪烁,接触不良,镇流器',_utf8mb4'日光灯一直闪烁，晃得难受怎么办？',_utf8mb4'1.关闭电源后重新安装灯管，检查两端卡口是否松动；2.仍闪烁多为镇流器老化，不要长期通电使用；3.报修更换镇流器或灯具。成功判据：断电重装灯管后不再闪烁即为成功；仍闪烁即镇流器老化，停用并报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'灯管',_utf8mb4'闪烁',_utf8mb4'日光灯一直闪烁，晃得难受怎么办？',_utf8mb4'["灯管,闪烁,接触不良,镇流器", "灯管闪烁", "日光灯一直闪烁，晃得难受怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(26,_utf8mb4'智能门锁没电',_utf8mb4'智能门锁,没电,应急钥匙,门锁',_utf8mb4'智能门锁没电打不开门怎么办？',_utf8mb4'1.用配套应急钥匙或机械钥匙开门；2.找到门外的应急充电接口，用充电宝临时供电；3.开门后及时更换电池，仍无法开则报修。成功判据：应急钥匙或充电宝供电后能开门即为成功；开门后换电池，仍打不开报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'智能',_utf8mb4'门锁没电',_utf8mb4'智能门锁没电打不开门怎么办？',_utf8mb4'["智能门锁,没电,应急钥匙,门锁", "智能门锁没电", "智能门锁没电打不开门怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(27,_utf8mb4'门禁刷卡无反应',_utf8mb4'门禁,刷卡无反应,校园卡,读卡器',_utf8mb4'宿舍门禁刷卡没反应进不去怎么办？',_utf8mb4'1.擦干净校园卡和读卡器表面再试；2.换一张卡测试，确认是否卡片消磁；3.多人都刷不开说明设备故障，联系宿管或报修。成功判据：擦净卡面换卡测试后能开门即为成功；多卡都失败即判为设备故障，联系宿管。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门禁',_utf8mb4'刷卡无反应',_utf8mb4'宿舍门禁刷卡没反应进不去怎么办？',_utf8mb4'["门禁,刷卡无反应,校园卡,读卡器", "门禁刷卡无反应", "宿舍门禁刷卡没反应进不去怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(28,_utf8mb4'窗户关不严',_utf8mb4'窗户,关不严,锁点,密封条',_utf8mb4'宿舍窗户关不严，刮风一直响怎么办？',_utf8mb4'1.检查窗框导轨是否有异物，清理后重新推拉；2.调节锁点螺丝让窗扇压紧；3.密封条脱落可先临时按回，仍漏风报修更换。成功判据：清理导轨并调锁点后窗户能压紧不响即为成功；仍漏风报修换密封条。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'窗户',_utf8mb4'关不严',_utf8mb4'宿舍窗户关不严，刮风一直响怎么办？',_utf8mb4'["窗户,关不严,锁点,密封条", "窗户关不严", "宿舍窗户关不严，刮风一直响怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(29,_utf8mb4'门合页异响下垂',_utf8mb4'门,合页,异响,下垂',_utf8mb4'宿舍门开关时嘎吱响还往下坠怎么办？',_utf8mb4'1.在合页处滴少量润滑油，开关几次；2.用螺丝刀拧紧合页固定螺丝；3.门体明显下垂影响上锁时报修调整合页。成功判据：滴润滑油紧螺丝后开关无异响即为成功；门体仍下垂影响上锁时报修调合页。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门合',_utf8mb4'页异响下垂',_utf8mb4'宿舍门开关时嘎吱响还往下坠怎么办？',_utf8mb4'["门,合页,异响,下垂", "门合页异响下垂", "宿舍门开关时嘎吱响还往下坠怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(30,_utf8mb4'抽屉滑轨卡住',_utf8mb4'抽屉,滑轨,卡住,家具',_utf8mb4'书桌抽屉拉不动或卡住了怎么办？',_utf8mb4'1.先清空抽屉，检查是否有异物卡住滑轨；2.轻拉轻推并用干布擦掉滑轨灰尘；3.滑轨变形或脱落时不要硬拽，报修更换。成功判据：清空异物擦净滑轨后能顺畅拉动即为成功；滑轨变形不要硬拽，报修更换。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'抽屉',_utf8mb4'滑轨卡住',_utf8mb4'书桌抽屉拉不动或卡住了怎么办？',_utf8mb4'["抽屉,滑轨,卡住,家具", "抽屉滑轨卡住", "书桌抽屉拉不动或卡住了怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(31,_utf8mb4'书桌晃动',_utf8mb4'书桌,晃动,螺丝,家具',_utf8mb4'书桌老是晃，写字很不稳怎么办？',_utf8mb4'1.检查桌腿和横撑螺丝是否松动，用扳手拧紧；2.地面不平可在桌脚垫硬纸板临时找平；3.桌体变形或焊点开裂报修处理。成功判据：拧紧螺丝垫平桌脚后不晃即为成功；桌体变形或焊点开裂报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'书桌',_utf8mb4'晃动',_utf8mb4'书桌老是晃，写字很不稳怎么办？',_utf8mb4'["书桌,晃动,螺丝,家具", "书桌晃动", "书桌老是晃，写字很不稳怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(32,_utf8mb4'床架异响',_utf8mb4'床架,异响,松动,螺丝',_utf8mb4'上下铺床架一翻身就吱呀响怎么办？',_utf8mb4'1.检查床架连接处螺丝，逐个拧紧；2.检查护栏和梯步是否松动，有松动立即停止攀爬；3.仍有异响或结构变形报修。成功判据：拧紧螺丝后翻身无异响、护栏牢固即为成功；结构变形立即停用并报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'床架',_utf8mb4'异响',_utf8mb4'上下铺床架一翻身就吱呀响怎么办？',_utf8mb4'["床架,异响,松动,螺丝", "床架异响", "上下铺床架一翻身就吱呀响怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(33,_utf8mb4'衣柜门脱轨',_utf8mb4'衣柜,门,脱轨,滑轨',_utf8mb4'衣柜推拉门滑不动或掉出来了怎么办？',_utf8mb4'1.不要强行推拉，先观察下轨是否有异物；2.把门扇抬起重回下轨，再装回上轨导向轮；3.轨道变形或滑轮损坏报修更换。成功判据：清轨后门扇能顺畅滑动即为成功；轨道变形滑轮损坏报修更换。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'衣柜',_utf8mb4'门脱轨',_utf8mb4'衣柜推拉门滑不动或掉出来了怎么办？',_utf8mb4'["衣柜,门,脱轨,滑轨", "衣柜门脱轨", "衣柜推拉门滑不动或掉出来了怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(34,_utf8mb4'窗帘杆掉落',_utf8mb4'窗帘杆,掉落,膨胀螺丝,墙面',_utf8mb4'窗帘杆掉了下来怎么临时处理？',_utf8mb4'1.先取下窗帘避免砸伤，妥善收好；2.检查墙面膨胀螺丝是否松脱，不要继续悬挂重物；3.报修师傅重新安装并加固。成功判据：取下窗帘避免砸伤即完成临时处置；墙面松脱不得继续挂重物，报修加固。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'窗帘',_utf8mb4'杆掉落',_utf8mb4'窗帘杆掉了下来怎么临时处理？',_utf8mb4'["窗帘杆,掉落,膨胀螺丝,墙面", "窗帘杆掉落", "窗帘杆掉了下来怎么临时处理？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(35,_utf8mb4'空调不制冷',_utf8mb4'空调,不制冷,滤网,外机',_utf8mb4'宿舍空调开着但不凉快怎么办？',_utf8mb4'1.清洗室内机滤网，检查出风口是否被遮挡；2.确认模式为制冷、温度设置合理；3.仍不制冷可能是缺氟或外机故障，报修检查。成功判据：清洗滤网设对制冷模式后出风明显变凉即为成功；仍不制冷即报修查缺氟或外机。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'不制冷',_utf8mb4'宿舍空调开着但不凉快怎么办？',_utf8mb4'["空调,不制冷,滤网,外机", "空调不制冷", "宿舍空调开着但不凉快怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(36,_utf8mb4'空调室内机漏水',_utf8mb4'空调,漏水,排水管,室内机',_utf8mb4'空调室内机一直往下滴水怎么办？',_utf8mb4'1.先接住滴水，避免地面湿滑；2.检查滤网是否太脏，清洗后观察；3.持续滴水多为排水管堵塞或安装倾斜，报修疏通调整。成功判据：接水防滑并清洗滤网后不再滴水即为成功；持续滴水即排水管堵塞或安装倾斜，报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'室内机漏水',_utf8mb4'空调室内机一直往下滴水怎么办？',_utf8mb4'["空调,漏水,排水管,室内机", "空调室内机漏水", "空调室内机一直往下滴水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(37,_utf8mb4'空调遥控器失灵',_utf8mb4'空调遥控器,失灵,电池,接收板',_utf8mb4'空调遥控器按了没反应怎么办？',_utf8mb4'1.更换电池并确认正负极方向；2.用手机摄像头检查遥控发射头是否亮紫光；3.遥控正常但空调无反应可能是接收板故障，报修处理。成功判据：换电池后遥控有反应即为成功；遥控正常空调无反应即接收板故障，报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'遥控器失灵',_utf8mb4'空调遥控器按了没反应怎么办？',_utf8mb4'["空调遥控器,失灵,电池,接收板", "空调遥控器失灵", "空调遥控器按了没反应怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(38,_utf8mb4'电风扇不转',_utf8mb4'电风扇,不转,电容,扇叶',_utf8mb4'电风扇通电但不转怎么办？',_utf8mb4'1.断电后转动扇叶，检查是否被卡住或积灰太多；2.通电后听到嗡嗡声但不转，多为电容损坏；3.不要自行拆电机，报修更换。成功判据：断电清灰后扇叶转动正常即为成功；嗡嗡响不转即电容损坏，报修换电容。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电风',_utf8mb4'扇不转',_utf8mb4'电风扇通电但不转怎么办？',_utf8mb4'["电风扇,不转,电容,扇叶", "电风扇不转", "电风扇通电但不转怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(39,_utf8mb4'WiFi能连上但没网',_utf8mb4'WiFi,连上没网,DNS,校园网',_utf8mb4'手机连上WiFi但网页打不开怎么办？',_utf8mb4'1.忘记网络后重新连接，确认密码正确；2.重启路由器和光猫，等待 2 分钟；3.检查是否完成校园网认证，仍无网报修。成功判据：重连 WiFi 并完成认证后能打开网页即为成功；仍无网即报修检查线路设备。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'Wi',_utf8mb4'Fi能连上但没网',_utf8mb4'手机连上WiFi但网页打不开怎么办？',_utf8mb4'["WiFi,连上没网,DNS,校园网", "WiFi能连上但没网", "手机连上WiFi但网页打不开怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(40,_utf8mb4'校园网认证失败',_utf8mb4'校园网,认证失败,账号,密码',_utf8mb4'校园网认证页面一直提示账号或密码错误怎么办？',_utf8mb4'1.确认使用学校统一账号，注意大小写和是否开启 Caps Lock；2.通过官方渠道重置密码后重试；3.账号正常但认证失败，报修网络故障。成功判据：重置密码后认证通过即为成功；账号正常仍认证失败即报修网络故障。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'校园',_utf8mb4'网认证失败',_utf8mb4'校园网认证页面一直提示账号或密码错误怎么办？',_utf8mb4'["校园网,认证失败,账号,密码", "校园网认证失败", "校园网认证页面一直提示账号或密码错误怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(41,_utf8mb4'网口灯不亮',_utf8mb4'网口,网灯不亮,网线,路由器',_utf8mb4'电脑插上网线但网口灯不亮怎么办？',_utf8mb4'1.换一根已知正常的网线测试；2.检查网线两端是否插到底；3.换路由器 LAN 口仍不亮，可能是网口或网卡故障，报修检测。成功判据：换网线换 LAN 口后网口灯亮即为成功；仍不亮即判为网口或网卡故障报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'网口',_utf8mb4'灯不亮',_utf8mb4'电脑插上网线但网口灯不亮怎么办？',_utf8mb4'["网口,网灯不亮,网线,路由器", "网口灯不亮", "电脑插上网线但网口灯不亮怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(42,_utf8mb4'网速慢延迟高',_utf8mb4'网速慢,延迟高,WiFi,带宽',_utf8mb4'宿舍网速很慢、游戏延迟高怎么办？',_utf8mb4'1.靠近路由器或改连 5GHz WiFi；2.暂停他人的下载和投屏，避开晚高峰；3.测速仍明显偏低，报修师傅检查线路和设备。成功判据：靠近路由器或换 5GHz 后测速恢复正常即为成功；仍明显偏低报修检查线路。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'网速',_utf8mb4'慢延迟高',_utf8mb4'宿舍网速很慢、游戏延迟高怎么办？',_utf8mb4'["网速慢,延迟高,WiFi,带宽", "网速慢延迟高", "宿舍网速很慢、游戏延迟高怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(43,_utf8mb4'路由器频繁掉线',_utf8mb4'路由器,掉线,重启,过热',_utf8mb4'路由器每隔几分钟就断一次网怎么办？',_utf8mb4'1.把路由器放到通风位置，清理灰尘避免过热；2.更新固件或恢复出厂设置后重新配置；3.仍频繁掉线可能是设备故障，报修更换。成功判据：通风清灰后不再频繁掉线即为成功；仍掉线即设备故障报修更换。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由',_utf8mb4'器频繁掉线',_utf8mb4'路由器每隔几分钟就断一次网怎么办？',_utf8mb4'["路由器,掉线,重启,过热", "路由器频繁掉线", "路由器每隔几分钟就断一次网怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(44,_utf8mb4'洗衣机不脱水',_utf8mb4'洗衣机,不脱水,衣物,平衡',_utf8mb4'宿舍洗衣机洗完不脱水怎么办？',_utf8mb4'1.把衣物重新抖散均匀分布，避免单侧堆积；2.确认机盖完全关好，安全开关是否弹回；3.仍不脱水可能是皮带或电机故障，报修。成功判据：衣物抖散关好机盖后能正常脱水即为成功；仍不脱水即皮带电机故障报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣',_utf8mb4'机不脱水',_utf8mb4'宿舍洗衣机洗完不脱水怎么办？',_utf8mb4'["洗衣机,不脱水,衣物,平衡", "洗衣机不脱水", "宿舍洗衣机洗完不脱水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(45,_utf8mb4'洗衣机不排水',_utf8mb4'洗衣机,不排水,过滤器,排水管',_utf8mb4'洗衣机洗完后桶里还有水怎么办？',_utf8mb4'1.检查排水管是否弯折或插得太高；2.断电后清理右下角过滤器里的硬币和毛发；3.仍不排水报修检修排水泵。成功判据：理顺排水管清理过滤器后能正常排水即为成功；仍积水即排水泵故障报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣',_utf8mb4'机不排水',_utf8mb4'洗衣机洗完后桶里还有水怎么办？',_utf8mb4'["洗衣机,不排水,过滤器,排水管", "洗衣机不排水", "洗衣机洗完后桶里还有水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(46,_utf8mb4'烘干机不工作',_utf8mb4'烘干机,不工作,滤网,电源',_utf8mb4'公共烘干机启动后不转也不加热怎么办？',_utf8mb4'1.检查是否投币或扫码成功，确认电源指示灯；2.清理滤网和绒毛，确认门已关紧；3.仍不工作不要反复投币，联系宿管或报修。成功判据：确认支付清滤网关门后能启动即为成功；仍不工作不要重复投币，联系宿管报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'烘干',_utf8mb4'机不工作',_utf8mb4'公共烘干机启动后不转也不加热怎么办？',_utf8mb4'["烘干机,不工作,滤网,电源", "烘干机不工作", "公共烘干机启动后不转也不加热怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(47,_utf8mb4'微波炉不加热',_utf8mb4'微波炉,不加热,门,磁控管',_utf8mb4'微波炉灯亮转盘转但食物不热怎么办？',_utf8mb4'1.确认炉门完全关好，门钩是否损坏；2.不要空载运行，检查是否误设了解冻或低火档；3.仍不加热可能是磁控管故障，停止使用并报修。成功判据：关好炉门选对火力后能正常加热即为成功；仍不加热即磁控管故障，停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'微波',_utf8mb4'炉不加热',_utf8mb4'微波炉灯亮转盘转但食物不热怎么办？',_utf8mb4'["微波炉,不加热,门,磁控管", "微波炉不加热", "微波炉灯亮转盘转但食物不热怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(48,_utf8mb4'电梯故障困人',_utf8mb4'电梯,困人,故障,报警',_utf8mb4'被困在电梯里应该怎么办？',_utf8mb4'1.保持冷静，按紧急报警按钮并拨打值班电话；2.不要扒门或自行攀爬；3.等待专业人员救援，脱困后向宿管反馈并记录电梯编号。成功判据：按报警按钮并拨打值班电话等待救援即完成正确处置；切勿扒门攀爬。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电梯',_utf8mb4'故障困人',_utf8mb4'被困在电梯里应该怎么办？',_utf8mb4'["电梯,困人,故障,报警", "电梯故障困人", "被困在电梯里应该怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(49,_utf8mb4'公共区域漏水',_utf8mb4'走廊,漏水,水表间,公共区域',_utf8mb4'走廊或水表间一直滴水，地面很滑怎么办？',_utf8mb4'1.避开积水区域，提醒周围同学防滑；2.拍照记录位置和滴水量；3.及时报修，说明具体楼层和房间附近位置。成功判据：避开积水拍照记录并提醒同学即完成现场处置；地面持续滴水及时报修。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'公共',_utf8mb4'区域漏水',_utf8mb4'走廊或水表间一直滴水，地面很滑怎么办？',_utf8mb4'["走廊,漏水,水表间,公共区域", "公共区域漏水", "走廊或水表间一直滴水，地面很滑怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(50,_utf8mb4'报修进度查询',_utf8mb4'报修进度,工单,查询,处理中',_utf8mb4'之前提交的报修单，在哪里看处理进度？',_utf8mb4'1.打开系统的报修工单页面，查看状态是待接单、处理中还是已完成；2.状态长时间不变可联系宿管确认；3.紧急情况不要等工单，直接联系值班人员。成功判据：在工单页确认状态即完成查询；状态长期不变联系宿管，紧急情况直接找值班人员。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修',_utf8mb4'进度查询',_utf8mb4'之前提交的报修单，在哪里看处理进度？',_utf8mb4'["报修进度,工单,查询,处理中", "报修进度查询", "之前提交的报修单，在哪里看处理进度？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(51,_utf8mb4'报修需要准备什么',_utf8mb4'报修,准备信息,照片,位置',_utf8mb4'第一次使用报修，需要准备哪些信息？',_utf8mb4'1.写清楚宿舍楼栋、房间号和故障位置；2.描述故障现象和开始时间，尽量上传照片；3.留下联系电话，方便师傅上门前联系。成功判据：写清楼栋房间现象并上传照片、留电话即为完整报修信息。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修',_utf8mb4'需要准备什么',_utf8mb4'第一次使用报修，需要准备哪些信息？',_utf8mb4'["报修,准备信息,照片,位置", "报修需要准备什么", "第一次使用报修，需要准备哪些信息？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(52,_utf8mb4'马桶水箱一直流水',_utf8mb4'马桶,水箱,流水,浮球',_utf8mb4'马桶冲完后水箱一直哗哗流水怎么办？',_utf8mb4'1.打开水箱盖，检查浮球是否卡住或位置过高；2.轻压浮球、调整水位到溢流管下方；3.若排水阀密封圈老化导致一直漏水，报修更换。成功判据：调整浮球后水位停止上升且不再从溢流管流水即为成功；密封圈老化漏水报修更换。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶',_utf8mb4'水箱一直流水',_utf8mb4'马桶冲完后水箱一直哗哗流水怎么办？',_utf8mb4'["马桶,水箱,流水,浮球", "马桶水箱一直流水", "马桶冲完后水箱一直哗哗流水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(53,_utf8mb4'马桶冲水无力',_utf8mb4'马桶,冲水无力,水位,堵塞',_utf8mb4'马桶按下冲水后冲不干净怎么办？',_utf8mb4'1.检查水箱水位是否过低，调整浮球提高水位；2.用马桶刷清理出水口水垢；3.仍冲不干净可能是管道堵塞，报修疏通。成功判据：水位正常且出水通畅能一次冲净即为成功；反复堵塞报修疏通。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶',_utf8mb4'冲水无力',_utf8mb4'马桶按下冲水后冲不干净怎么办？',_utf8mb4'["马桶,冲水无力,水位,堵塞", "马桶冲水无力", "马桶按下冲水后冲不干净怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(54,_utf8mb4'地漏排水慢',_utf8mb4'地漏,排水慢,堵塞,毛发',_utf8mb4'卫生间地漏下水很慢，洗澡水排不走怎么办？',_utf8mb4'1.取出地漏芯，清理毛发和杂物；2.用热水加少量洗洁精冲洗管道；3.排水仍慢说明管道有堵塞，报修疏通。成功判据：倒水后能快速流走且不积水即为成功；持续积水报修疏通。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'地漏',_utf8mb4'排水慢',_utf8mb4'卫生间地漏下水很慢，洗澡水排不走怎么办？',_utf8mb4'["地漏,排水慢,堵塞,毛发", "地漏排水慢", "卫生间地漏下水很慢，洗澡水排不走怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(55,_utf8mb4'洗手池下水堵塞',_utf8mb4'洗手池,下水堵塞,皮搋子,返水',_utf8mb4'洗手池放水后一直不下去还往上返水怎么办？',_utf8mb4'1.先清空台盆积水，取出下水口的滤网和堵头；2.用皮搋子对准下水口抽压数次；3.不要用强腐蚀剂，堵塞未通报修疏通。成功判据：放水后水位快速下降且无返水即为成功；仍堵塞报修疏通。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗手',_utf8mb4'池下水堵塞',_utf8mb4'洗手池放水后一直不下去还往上返水怎么办？',_utf8mb4'["洗手池,下水堵塞,皮搋子,返水", "洗手池下水堵塞", "洗手池放水后一直不下去还往上返水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(56,_utf8mb4'水管水锤异响',_utf8mb4'水管,异响,水锤,角阀',_utf8mb4'关水龙头时墙里咚咚响怎么办？',_utf8mb4'1.记录异响出现的用水时段，避免同时快速开关多个水龙头；2.检查水龙头和角阀是否松动，轻轻拧紧；3.持续剧烈敲击声报修检查管道固定和减压阀。成功判据：缓慢开关水龙头后异响消失即为成功；持续敲击声报修处理。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水管',_utf8mb4'水锤异响',_utf8mb4'关水龙头时墙里咚咚响怎么办？',_utf8mb4'["水管,异响,水锤,角阀", "水管水锤异响", "关水龙头时墙里咚咚响怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(57,_utf8mb4'阀门锈死拧不动',_utf8mb4'阀门,锈死,拧不动,角阀',_utf8mb4'水龙头下面的阀门锈死了拧不动怎么办？',_utf8mb4'1.不要用力硬拧，先喷少量除锈润滑剂等待几分钟；2.用干布防滑后轻轻转动阀门；3.阀门仍不动或滴水报修更换，避免拧断管件。成功判据：阀门能顺畅转动且接口不渗水即为成功；锈死或渗水报修更换。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'阀门',_utf8mb4'锈死拧不动',_utf8mb4'水龙头下面的阀门锈死了拧不动怎么办？',_utf8mb4'["阀门,锈死,拧不动,角阀", "阀门锈死拧不动", "水龙头下面的阀门锈死了拧不动怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(58,_utf8mb4'水龙头把手松动',_utf8mb4'水龙头,把手,松动,阀芯',_utf8mb4'水龙头开关把手松松垮垮怎么办？',_utf8mb4'1.关闭角阀，擦干水龙头根部；2.找到把手下方紧固螺丝并用合适螺丝刀拧紧；3.把手脱落或阀芯晃动报修更换阀芯。成功判据：把手牢固、开关顺畅且手柄不晃动即为成功；阀芯松动报修更换。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙',_utf8mb4'头把手松动',_utf8mb4'水龙头开关把手松松垮垮怎么办？',_utf8mb4'["水龙头,把手,松动,阀芯", "水龙头把手松动", "水龙头开关把手松松垮垮怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(59,_utf8mb4'漏电保护器复位不了',_utf8mb4'漏保,复位不了,跳闸,漏电',_utf8mb4'漏电保护器的复位按钮按不下去怎么办？',_utf8mb4'1.先拔掉该回路所有电器插头，再尝试按下漏电保护器复位按钮；2.若仍弹起，说明线路或设备存在漏电，不要反复硬按；3.立即报修排查，等待师傅处理后再用电。成功判据：断开电器后能稳定复位且不再跳闸即为成功；仍弹起严禁自行合闸并报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'漏电',_utf8mb4'保护器复位不了',_utf8mb4'漏电保护器的复位按钮按不下去怎么办？',_utf8mb4'["漏保,复位不了,跳闸,漏电", "漏电保护器复位不了", "漏电保护器的复位按钮按不下去怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(60,_utf8mb4'插排发热冒烟',_utf8mb4'插排,发热,冒烟,安全',_utf8mb4'插排摸起来发烫还冒烟了怎么办？',_utf8mb4'1.立即断开插排电源，拔掉所有插头；2.不要继续使用该插排，也不要用水浇；3.远离窗帘被褥等易燃物并尽快报修或更换合格插排。成功判据：断电后发热冒烟停止且环境安全即为成功；插排变形烧焦不得再次使用。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插排',_utf8mb4'发热冒烟',_utf8mb4'插排摸起来发烫还冒烟了怎么办？',_utf8mb4'["插排,发热,冒烟,安全", "插排发热冒烟", "插排摸起来发烫还冒烟了怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(61,_utf8mb4'楼道声控灯不亮',_utf8mb4'声控灯,楼道,不亮,开关',_utf8mb4'楼道声控灯拍手也不亮怎么办？',_utf8mb4'1.在灯下拍手或跺脚，确认是否超过声控延时时间；2.观察同层其他声控灯是否同样不亮；3.多盏灯都不亮或长明不灭，联系宿管或报修检查线路和声控开关。成功判据：拍手后灯能正常亮起并在延时后熄灭即为成功；整层异常报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'楼道',_utf8mb4'声控灯不亮',_utf8mb4'楼道声控灯拍手也不亮怎么办？',_utf8mb4'["声控灯,楼道,不亮,开关", "楼道声控灯不亮", "楼道声控灯拍手也不亮怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(62,_utf8mb4'认证成功仍无网',_utf8mb4'校园网,认证成功,无网,重连',_utf8mb4'校园网页面显示认证成功，但手机还是上不了网怎么办？',_utf8mb4'1.关闭 WiFi 后重新连接，让设备重新获取地址；2.打开浏览器访问任意网页触发认证跳转，确认没有停留在登录缓存页；3.重启路由器和光猫，仍无网报修网络故障。成功判据：重新连接后能打开网页即为成功；认证状态正常仍无法上网报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'认证',_utf8mb4'成功仍无网',_utf8mb4'校园网页面显示认证成功，但手机还是上不了网怎么办？',_utf8mb4'["校园网,认证成功,无网,重连", "认证成功仍无网", "校园网页面显示认证成功，但手机还是上不了网怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(63,_utf8mb4'内网正常外网不通',_utf8mb4'校园网,内网,外网,代理',_utf8mb4'电脑能打开校内网站但上不了外网怎么办？',_utf8mb4'1.确认校园网账号未欠费或过期；2.检查浏览器代理设置是否误开，关闭代理后重试；3.内网正常外网不通多为网关或 DNS 异常，报修处理。成功判据：内网资源可访问且外网网页能打开即为成功；仅内网可用报修网络。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'内网',_utf8mb4'正常外网不通',_utf8mb4'电脑能打开校内网站但上不了外网怎么办？',_utf8mb4'["校园网,内网,外网,代理", "内网正常外网不通", "电脑能打开校内网站但上不了外网怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(64,_utf8mb4'WiFi反复弹认证',_utf8mb4'WiFi,认证弹窗,缓存,校园网',_utf8mb4'手机连上 WiFi 后一直弹校园网认证怎么办？',_utf8mb4'1.先退出校园网账号再重新登录，避免旧会话冲突；2.忘记网络后重新连接，清除浏览器缓存；3.多台设备反复弹认证说明认证系统或设备异常，联系宿管并报修。成功判据：登录一次后能稳定上网且不再反复弹窗即为成功；多设备异常报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'Wi',_utf8mb4'Fi反复弹认证',_utf8mb4'手机连上 WiFi 后一直弹校园网认证怎么办？',_utf8mb4'["WiFi,认证弹窗,缓存,校园网", "WiFi反复弹认证", "手机连上 WiFi 后一直弹校园网认证怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(65,_utf8mb4'5GHz WiFi搜不到',_utf8mb4'5GHz,WiFi,路由器,搜不到',_utf8mb4'手机搜不到宿舍路由器的 5GHz 信号怎么办？',_utf8mb4'1.确认手机或电脑支持 5GHz，部分旧设备只能连 2.4GHz；2.登录路由器管理页检查 5GHz 开关是否开启、地区设置是否正确；3.近距离仍搜不到且路由器设置正常，报修检测设备。成功判据：设备能搜索并连接 5GHz 信号且速率正常即为成功；设备不支持时改用 2.4GHz。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'5G',_utf8mb4'Hz WiFi搜不到',_utf8mb4'手机搜不到宿舍路由器的 5GHz 信号怎么办？',_utf8mb4'["5GHz,WiFi,路由器,搜不到", "5GHz WiFi搜不到", "手机搜不到宿舍路由器的 5GHz 信号怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(66,_utf8mb4'光猫LOS红灯',_utf8mb4'光猫,LOS,红灯,光纤',_utf8mb4'光猫 LOS 灯亮红灯，宽带一直掉线怎么办？',_utf8mb4'1.检查光纤线是否松动或被弯折压住，保持自然弧度；2.断电重启光猫，等待光信号灯稳定；3.LOS 持续红灯说明入户线路故障，报修运营商或网络师傅。成功判据：LOS 灯熄灭、光信号灯稳定且能正常上网即为成功；持续红灯报修线路。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'光猫',_utf8mb4'LOS红灯',_utf8mb4'光猫 LOS 灯亮红灯，宽带一直掉线怎么办？',_utf8mb4'["光猫,LOS,红灯,光纤", "光猫LOS红灯", "光猫 LOS 灯亮红灯，宽带一直掉线怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(67,_utf8mb4'路由器WAN口灯不亮',_utf8mb4'路由器,WAN口,灯不亮,网线',_utf8mb4'电脑连上路由器但 WAN 口灯不亮怎么办？',_utf8mb4'1.检查网线是否从光猫网口接到路由器 WAN 口，并插到底；2.换一根网线或换光猫 LAN 口测试；3.端口灯仍不亮可能是路由器 WAN 口故障，报修更换设备。成功判据：WAN 口灯常亮或闪烁且能获取地址即为成功；端口无反应报修更换。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由',_utf8mb4'器WAN口灯不亮',_utf8mb4'电脑连上路由器但 WAN 口灯不亮怎么办？',_utf8mb4'["路由器,WAN口,灯不亮,网线", "路由器WAN口灯不亮", "电脑连上路由器但 WAN 口灯不亮怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(68,_utf8mb4'DNS解析失败',_utf8mb4'DNS,解析失败,网页打不开,校园网',_utf8mb4'网页提示 DNS 解析失败怎么办？',_utf8mb4'1.先判断其他同学同一网络是否也打不开网页；2.将 DNS 改为学校推荐地址或公共 DNS 后重试；3.更换 DNS 仍解析失败，报修检查网络配置。成功判据：输入网址能正常解析并打开页面即为成功；多人解析失败报修网络。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'DN',_utf8mb4'S解析失败',_utf8mb4'网页提示 DNS 解析失败怎么办？',_utf8mb4'["DNS,解析失败,网页打不开,校园网", "DNS解析失败", "网页提示 DNS 解析失败怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(69,_utf8mb4'网线水晶头松动',_utf8mb4'网线,水晶头,松动,网口灯',_utf8mb4'电脑插上网线后接触不良、网口灯忽亮忽灭怎么办？',_utf8mb4'1.捏住水晶头重新插到底，听到卡扣轻响；2.检查水晶头金属触点是否氧化发黑，可用橡皮轻擦；3.插槽松动或反复接触不良，报修更换网线或网口模块。成功判据：插紧后网口灯稳定亮起且网络不掉线即为成功；接触不良报修更换。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'网线',_utf8mb4'水晶头松动',_utf8mb4'电脑插上网线后接触不良、网口灯忽亮忽灭怎么办？',_utf8mb4'["网线,水晶头,松动,网口灯", "网线水晶头松动", "电脑插上网线后接触不良、网口灯忽亮忽灭怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(70,_utf8mb4'测速正常网页慢',_utf8mb4'测速,网页慢,浏览器,带宽',_utf8mb4'测速很快但打开网页很慢怎么办？',_utf8mb4'1.先换浏览器或无痕窗口测试，排除插件和缓存影响；2.关闭下载、投屏和云同步占用带宽的应用；3.测速正常但特定网站慢，多为外部服务问题；所有网页都慢报修网络。成功判据：常用网页能流畅打开且延迟稳定即为成功；全体异常报修网络。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'测速',_utf8mb4'正常网页慢',_utf8mb4'测速很快但打开网页很慢怎么办？',_utf8mb4'["测速,网页慢,浏览器,带宽", "测速正常网页慢", "测速很快但打开网页很慢怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(71,_utf8mb4'共享打印机连不上',_utf8mb4'打印机,共享,连不上,驱动',_utf8mb4'电脑搜索不到宿舍楼共享打印机怎么办？',_utf8mb4'1.确认打印机已开机且联网，电脑和打印机在同一网络；2.删除旧的打印机驱动后重新添加共享打印机；3.多人无法连接，报修检查打印机服务端。成功判据：电脑能发现打印机并成功打印测试页即为成功；多人失败报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'共享',_utf8mb4'打印机连不上',_utf8mb4'电脑搜索不到宿舍楼共享打印机怎么办？',_utf8mb4'["打印机,共享,连不上,驱动", "共享打印机连不上", "电脑搜索不到宿舍楼共享打印机怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(72,_utf8mb4'钥匙断在锁孔',_utf8mb4'钥匙,断,锁孔,门锁',_utf8mb4'门锁钥匙断在锁孔里了怎么办？',_utf8mb4'1.不要继续往里推，尝试用镊子夹住露出部分轻轻取出；2.断得太深不要自行掏挖，避免损坏锁芯；3.取不出或门无法上锁，报修师傅处理并更换钥匙。成功判据：断钥匙完整取出且钥匙能正常开锁即为成功；无法取出报修换锁芯。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'钥匙',_utf8mb4'断在锁孔',_utf8mb4'门锁钥匙断在锁孔里了怎么办？',_utf8mb4'["钥匙,断,锁孔,门锁", "钥匙断在锁孔", "门锁钥匙断在锁孔里了怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(73,_utf8mb4'门锁锁舌对不齐',_utf8mb4'门锁,锁舌,错位,门框',_utf8mb4'关门时锁舌对不上门框怎么办？',_utf8mb4'1.关门时轻轻推拉门扇，观察锁舌是否碰到门框；2.检查门框锁扣板螺丝是否松动，必要时拧紧；3.门体变形导致长期错位，报修调整门框或合页。成功判据：门锁能顺畅上锁且门扇无明显歪斜即为成功；持续错位报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门锁',_utf8mb4'锁舌对不齐',_utf8mb4'关门时锁舌对不上门框怎么办？',_utf8mb4'["门锁,锁舌,错位,门框", "门锁锁舌对不齐", "关门时锁舌对不上门框怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(74,_utf8mb4'窗户玻璃破损',_utf8mb4'窗户,玻璃,破损,安全',_utf8mb4'宿舍窗户玻璃裂了怎么临时处理？',_utf8mb4'1.先远离碎玻璃并提醒同学不要靠近；2.用胶带在裂纹处贴成网格，防止碎片掉落；3.拍照记录位置并尽快报修更换玻璃，不要自行拆卸。成功判据：临时固定后无碎片掉落且已提交报修即为成功；破损玻璃必须报修更换。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'窗户',_utf8mb4'玻璃破损',_utf8mb4'宿舍窗户玻璃裂了怎么临时处理？',_utf8mb4'["窗户,玻璃,破损,安全", "窗户玻璃破损", "宿舍窗户玻璃裂了怎么临时处理？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(75,_utf8mb4'纱窗脱落',_utf8mb4'纱窗,脱落,滑轨,卡扣',_utf8mb4'宿舍纱窗掉了出来怎么办？',_utf8mb4'1.先取下纱窗，检查边框是否变形；2.将纱窗沿滑轨重新装入，确认卡扣到位；3.边框变形或纱网破洞较大，报修更换纱窗。成功判据：纱窗能顺畅推拉且卡扣牢固即为成功；变形破损报修更换。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'纱窗',_utf8mb4'脱落',_utf8mb4'宿舍纱窗掉了出来怎么办？',_utf8mb4'["纱窗,脱落,滑轨,卡扣", "纱窗脱落", "宿舍纱窗掉了出来怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(76,_utf8mb4'椅子螺丝松',_utf8mb4'椅子,螺丝,松动,家具',_utf8mb4'椅子坐上去总是晃怎么办？',_utf8mb4'1.翻过椅子检查座面和椅腿连接螺丝，逐个拧紧；2.检查椅脚防滑垫是否脱落，缺失可临时垫平；3.椅背或支架开裂报修，不要继续承重。成功判据：椅子坐上去不摇晃且螺丝无松动即为成功；支架开裂报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'椅子',_utf8mb4'螺丝松',_utf8mb4'椅子坐上去总是晃怎么办？',_utf8mb4'["椅子,螺丝,松动,家具", "椅子螺丝松", "椅子坐上去总是晃怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(77,_utf8mb4'床护栏松动',_utf8mb4'床护栏,松动,安全,上铺',_utf8mb4'上铺床护栏晃得厉害怎么办？',_utf8mb4'1.立即停止攀爬上铺，检查护栏固定螺丝；2.用工具拧紧松动的连接件，确认护栏无明显晃动；3.护栏变形或焊点开裂报修，修复前不要睡上铺。成功判据：护栏牢固无晃动且螺丝拧紧即为成功；结构变形必须报修停用。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'床护',_utf8mb4'栏松动',_utf8mb4'上铺床护栏晃得厉害怎么办？',_utf8mb4'["床护栏,松动,安全,上铺", "床护栏松动", "上铺床护栏晃得厉害怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(78,_utf8mb4'衣柜隔板下垂',_utf8mb4'衣柜,隔板,下垂,层板托',_utf8mb4'衣柜隔板放了书以后往下弯怎么办？',_utf8mb4'1.取下隔板上的重物，查看层板托是否脱落；2.把层板托重新卡入预留孔位，轻轻压回隔板；3.孔位损坏或层板开裂报修更换配件。成功判据：隔板放平后能承重且不继续下垂即为成功；层板开裂报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'衣柜',_utf8mb4'隔板下垂',_utf8mb4'衣柜隔板放了书以后往下弯怎么办？',_utf8mb4'["衣柜,隔板,下垂,层板托", "衣柜隔板下垂", "衣柜隔板放了书以后往下弯怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(79,_utf8mb4'书架层板掉落',_utf8mb4'书架,层板,掉落,卡槽',_utf8mb4'书架层板突然掉下来怎么办？',_utf8mb4'1.先取下上方书籍，避免二次掉落砸伤；2.检查层板托和卡槽是否完好，按原位装回；3.卡槽断裂或层板变形报修处理。成功判据：层板装回后水平稳固且能正常放书即为成功；卡槽损坏报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'书架',_utf8mb4'层板掉落',_utf8mb4'书架层板突然掉下来怎么办？',_utf8mb4'["书架,层板,掉落,卡槽", "书架层板掉落", "书架层板突然掉下来怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(80,_utf8mb4'桌面板翘边开裂',_utf8mb4'书桌,翘边,开裂,封边',_utf8mb4'桌面封边翘起来还裂了怎么办？',_utf8mb4'1.清理桌面杂物，检查翘边处封边条是否脱落；2.可用木工胶临时粘合封边并压平，等待完全干燥；3.桌面大面积开裂或影响承重时报修更换。成功判据：封边粘牢后桌面平整无尖锐边角即为成功；大面积开裂报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'桌面',_utf8mb4'板翘边开裂',_utf8mb4'桌面封边翘起来还裂了怎么办？',_utf8mb4'["书桌,翘边,开裂,封边", "桌面板翘边开裂", "桌面封边翘起来还裂了怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(81,_utf8mb4'门把手脱落',_utf8mb4'门把手,脱落,锁体,方杆',_utf8mb4'宿舍门把手掉下来了怎么办？',_utf8mb4'1.捡回门把手和固定螺丝，检查门板孔位是否松动；2.用螺丝刀重新固定把手，确认方杆插入锁体；3.锁体损坏或孔位滑丝报修更换门锁配件。成功判据：把手牢固、开关门顺畅且能正常上锁即为成功；锁体故障报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门把',_utf8mb4'手脱落',_utf8mb4'宿舍门把手掉下来了怎么办？',_utf8mb4'["门把手,脱落,锁体,方杆", "门把手脱落", "宿舍门把手掉下来了怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(82,_utf8mb4'电饭煲不通电',_utf8mb4'电饭煲,不通电,插座,温控',_utf8mb4'电饭煲插上电没有任何反应怎么办？',_utf8mb4'1.换一个已知正常的插座测试，排除插座故障；2.检查电源线和锅底温控触点是否干净干燥；3.仍不通电多为内部保险或温控器损坏，停止使用并报修。成功判据：通电后指示灯亮且能正常加热即为成功；无反应报修检测。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电饭',_utf8mb4'煲不通电',_utf8mb4'电饭煲插上电没有任何反应怎么办？',_utf8mb4'["电饭煲,不通电,插座,温控", "电饭煲不通电", "电饭煲插上电没有任何反应怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(83,_utf8mb4'电煮锅一用就跳闸',_utf8mb4'电煮锅,跳闸,大功率,漏电',_utf8mb4'一插电煮锅宿舍就跳闸怎么办？',_utf8mb4'1.先断开电源，确认没有和其他大功率电器共用插排；2.检查锅底是否干烧变形、插头是否进水；3.单独使用仍跳闸说明设备漏电，停止使用并报修。成功判据：单独接入后能正常供电且空开不跳即为成功；反复跳闸停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电煮',_utf8mb4'锅一用就跳闸',_utf8mb4'一插电煮锅宿舍就跳闸怎么办？',_utf8mb4'["电煮锅,跳闸,大功率,漏电", "电煮锅一用就跳闸", "一插电煮锅宿舍就跳闸怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(84,_utf8mb4'电吹风不转有焦味',_utf8mb4'电吹风,不转,焦味,进风口',_utf8mb4'电吹风打开后不转还闻到焦味怎么办？',_utf8mb4'1.立即停止使用并拔掉插头，等待冷却；2.检查进风口是否被毛发堵住，清理后不要马上通电；3.有焦味或电机卡住不得继续使用，报修更换。成功判据：清理进风口后能正常出风且无异味即为成功；焦味或卡转必须停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电吹',_utf8mb4'风不转有焦味',_utf8mb4'电吹风打开后不转还闻到焦味怎么办？',_utf8mb4'["电吹风,不转,焦味,进风口", "电吹风不转有焦味", "电吹风打开后不转还闻到焦味怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(85,_utf8mb4'LED台灯闪烁',_utf8mb4'台灯,LED,闪烁,驱动',_utf8mb4'LED 台灯一直闪烁，看着眼睛难受怎么办？',_utf8mb4'1.确认灯泡与灯座规格匹配并拧紧；2.换一个插座或插排测试，排除接触不良；3.仍闪烁多为驱动电源故障，断电后报修更换。成功判据：灯光稳定不闪烁且无频闪感即为成功；持续闪烁报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'LE',_utf8mb4'D台灯闪烁',_utf8mb4'LED 台灯一直闪烁，看着眼睛难受怎么办？',_utf8mb4'["台灯,LED,闪烁,驱动", "LED台灯闪烁", "LED 台灯一直闪烁，看着眼睛难受怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(86,_utf8mb4'空调外机不转',_utf8mb4'空调,外机,不转,制冷',_utf8mb4'空调内机有风但室外机不转怎么办？',_utf8mb4'1.确认遥控器设置为制冷模式且温度低于室温；2.查看室外机是否被异物遮挡、散热片是否积灰；3.内机有风但外机不启动，报修检查压缩机和线路。成功判据：外机启动后出风口吹热风且室温下降即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'外机不转',_utf8mb4'空调内机有风但室外机不转怎么办？',_utf8mb4'["空调,外机,不转,制冷", "空调外机不转", "空调内机有风但室外机不转怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(87,_utf8mb4'空调有异味',_utf8mb4'空调,异味,滤网,接水盘',_utf8mb4'空调一开就有霉味或焦糊味怎么办？',_utf8mb4'1.关闭电源后清洗室内机滤网和接水盘；2.连续开启送风模式半小时，保持门窗通风；3.霉味或焦糊味持续不散，报修深度清洗或检查线路。成功判据：运行一段时间后异味明显消失且出风正常即为成功；焦糊味立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'有异味',_utf8mb4'空调一开就有霉味或焦糊味怎么办？',_utf8mb4'["空调,异味,滤网,接水盘", "空调有异味", "空调一开就有霉味或焦糊味怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(88,_utf8mb4'洗衣机门打不开',_utf8mb4'洗衣机,门打不开,应急拉绳,排水',_utf8mb4'洗衣机洗完后门打不开怎么办？',_utf8mb4'1.先断电，等待滚筒停止并确认桶内无水；2.找到右下角应急拉绳或门禁拉杆，轻轻拉动开门；3.拉不开或桶内有水，报修处理，不要强行撬门。成功判据：安全断电排水后门能正常打开即为成功；无法打开报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣',_utf8mb4'机门打不开',_utf8mb4'洗衣机洗完后门打不开怎么办？',_utf8mb4'["洗衣机,门打不开,应急拉绳,排水", "洗衣机门打不开", "洗衣机洗完后门打不开怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(89,_utf8mb4'洗衣机有异味洗不净',_utf8mb4'洗衣机,异味,筒自洁,滤网',_utf8mb4'公共洗衣机洗完衣服有味道还洗不干净怎么办？',_utf8mb4'1.清理洗涤剂盒和滤网，取下衣物避免长期潮湿堆放；2.选择筒自洁模式运行一次，不加衣物和洗涤剂；3.仍有污垢或异味报修拆洗内筒。成功判据：自洁后桶内无明显异味且衣物洗净即为成功；持续异味报修清洗。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣',_utf8mb4'机有异味洗不净',_utf8mb4'公共洗衣机洗完衣服有味道还洗不干净怎么办？',_utf8mb4'["洗衣机,异味,筒自洁,滤网", "洗衣机有异味洗不净", "公共洗衣机洗完衣服有味道还洗不干净怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(90,_utf8mb4'开水器显示故障码',_utf8mb4'开水器,故障码,刷卡,宿管',_utf8mb4'公共开水器显示故障代码不出水怎么办？',_utf8mb4'1.记录屏幕上的故障代码和位置，停止接水；2.检查刷卡或扫码是否重复扣费，保留支付记录；3.不要自行拆机，联系宿管并按代码报修。成功判据：记录故障码并完成报修即为成功；设备异常不要继续使用。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'开水',_utf8mb4'器显示故障码',_utf8mb4'公共开水器显示故障代码不出水怎么办？',_utf8mb4'["开水器,故障码,刷卡,宿管", "开水器显示故障码", "公共开水器显示故障代码不出水怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(91,_utf8mb4'公共吹风机不工作',_utf8mb4'吹风机,扫码,不工作,出风口',_utf8mb4'公共吹风机扫码后不吹风怎么办？',_utf8mb4'1.确认扫码或投币成功、设备指示灯是否亮起；2.检查出风口是否被毛发堵塞，清理后重试；3.多次扣费仍不工作，停止使用并联系宿管报修。成功判据：扫码后能正常出风且扣费一次即为成功；异常扣费报修登记。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'公共',_utf8mb4'吹风机不工作',_utf8mb4'公共吹风机扫码后不吹风怎么办？',_utf8mb4'["吹风机,扫码,不工作,出风口", "公共吹风机不工作", "公共吹风机扫码后不吹风怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(92,_utf8mb4'报修后多久上门',_utf8mb4'报修,上门时间,接单,工单',_utf8mb4'提交报修后大概多久师傅会上门？',_utf8mb4'1.提交后可在工单页查看当前状态，一般先由调度匹配师傅；2.紧急故障会优先处理，页面会显示预计接单时间；3.超过页面承诺时间仍未接单，联系宿管催单。成功判据：工单状态更新为已接单或处理中即可视为调度成功；超时未接单联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修',_utf8mb4'后多久上门',_utf8mb4'提交报修后大概多久师傅会上门？',_utf8mb4'["报修,上门时间,接单,工单", "报修后多久上门", "提交报修后大概多久师傅会上门？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(93,_utf8mb4'取消报修工单',_utf8mb4'取消工单,待接单,报修,宿管',_utf8mb4'报修提交错了，怎么取消工单？',_utf8mb4'1.在工单详情查看是否仍处于待接单状态；2.待接单可在页面点击取消并填写原因；3.师傅已接单或上门后需要联系宿管协调，不要直接重复提交新工单。成功判据：工单状态变为已取消且收到提示即为成功；已接单取消需联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'取消',_utf8mb4'报修工单',_utf8mb4'报修提交错了，怎么取消工单？',_utf8mb4'["取消工单,待接单,报修,宿管", "取消报修工单", "报修提交错了，怎么取消工单？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(94,_utf8mb4'改约上门时间',_utf8mb4'改约,上门时间,工单,时间窗',_utf8mb4'师傅还没来，我想改个上门时间怎么办？',_utf8mb4'1.打开工单详情，查看是否提供改约入口；2.选择新的可用时间窗并提交，等待师傅确认；3.师傅已出发时直接电话沟通，不要让师傅白跑。成功判据：工单时间更新且师傅确认即为成功；无法线上改约联系宿管协调。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'改约',_utf8mb4'上门时间',_utf8mb4'师傅还没来，我想改个上门时间怎么办？',_utf8mb4'["改约,上门时间,工单,时间窗", "改约上门时间", "师傅还没来，我想改个上门时间怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(95,_utf8mb4'报修照片怎么拍',_utf8mb4'报修照片,拍照,近景,隐私',_utf8mb4'报修时要上传什么样的照片？',_utf8mb4'1.拍一张能看清故障整体位置的远景，再拍一张故障部位近景；2.漏水、渗水要拍到水流路径和周围参照物；3.光线不足可开闪光灯，但不要拍到他人隐私。成功判据：照片能看清位置、故障细节和参照物即为合格；模糊照片建议重拍。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修',_utf8mb4'照片怎么拍',_utf8mb4'报修时要上传什么样的照片？',_utf8mb4'["报修照片,拍照,近景,隐私", "报修照片怎么拍", "报修时要上传什么样的照片？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(96,_utf8mb4'紧急故障联系谁',_utf8mb4'紧急故障,漏水,漏电,值班电话',_utf8mb4'宿舍突然漏水漏电，应该先找谁？',_utf8mb4'1.漏水、漏电、冒烟、困人等紧急情况先离开危险区域；2.立即联系宿管或值班电话，并在系统提交工单留痕；3.不要自行处理高压电、燃气或电梯故障。成功判据：已撤离危险区域并联系值班人员、提交工单即为正确处置；严禁自行冒险处理。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'紧急',_utf8mb4'故障联系谁',_utf8mb4'宿舍突然漏水漏电，应该先找谁？',_utf8mb4'["紧急故障,漏水,漏电,值班电话", "紧急故障联系谁", "宿舍突然漏水漏电，应该先找谁？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(97,_utf8mb4'师傅上门准备',_utf8mb4'师傅上门,准备,工单,宿舍',_utf8mb4'师傅来修之前我需要准备什么？',_utf8mb4'1.保留工单编号和联系电话，确保宿舍有人；2.提前清理故障周围杂物，方便师傅操作；3.涉及水电时要告知是否停水停电，宠物或贵重物品妥善安置。成功判据：师傅到场后能直接进入并快速定位故障即为准备充分；无人等待会导致改约。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'师傅',_utf8mb4'上门准备',_utf8mb4'师傅来修之前我需要准备什么？',_utf8mb4'["师傅上门,准备,工单,宿舍", "师傅上门准备", "师傅来修之前我需要准备什么？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(98,_utf8mb4'报修是否收费',_utf8mb4'报修费用,收费,材料费,宿管',_utf8mb4'校园快修上门维修要收费吗？',_utf8mb4'1.日常小修一般由学校承担，具体以工单页面和宿管通知为准；2.人为损坏或额外材料费用可能另行说明，师傅上门前会告知；3.对费用有疑问可联系宿管确认，不要私下转账。成功判据：费用规则清楚且双方确认后再维修即为成功；私下收费应拒绝并反馈。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修',_utf8mb4'是否收费',_utf8mb4'校园快修上门维修要收费吗？',_utf8mb4'["报修费用,收费,材料费,宿管", "报修是否收费", "校园快修上门维修要收费吗？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(99,_utf8mb4'工单完成后怎么评价',_utf8mb4'工单评价,评分,已完成,反馈',_utf8mb4'维修完成后在哪里评价师傅？',_utf8mb4'1.在工单详情找到已完成工单，点击评价；2.按维修结果、态度和响应时间打分，可补充文字说明；3.评价提交后一般不能修改，有问题先联系宿管。成功判据：评价页面提交成功并显示已评价即为完成；有遗留问题先反馈再评价。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'工单',_utf8mb4'完成后怎么评价',_utf8mb4'维修完成后在哪里评价师傅？',_utf8mb4'["工单评价,评分,已完成,反馈", "工单完成后怎么评价", "维修完成后在哪里评价师傅？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(100,_utf8mb4'自助诊断没解决',_utf8mb4'自助诊断,没解决,去报修,已尝试',_utf8mb4'按自助诊断的步骤做完还是没修好怎么办？',_utf8mb4'1.按诊断回答逐项尝试后仍无效，点击诊断页的去报修，把已尝试步骤带过去；2.补充故障照片和宿舍位置，避免师傅重复询问；3.紧急情况不要继续自助尝试，直接联系值班人员。成功判据：携带着已尝试步骤提交完整工单即为成功；紧急问题直接求助值班人员。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'自助',_utf8mb4'诊断没解决',_utf8mb4'按自助诊断的步骤做完还是没修好怎么办？',_utf8mb4'["自助诊断,没解决,去报修,已尝试", "自助诊断没解决", "按自助诊断的步骤做完还是没修好怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(101,_utf8mb4'重复提交工单',_utf8mb4'重复报修,工单,合并,宿管',_utf8mb4'同一个故障我不小心提交了好几次怎么办？',_utf8mb4'1.先在工单页搜索同一故障，确认是否已有处理中的工单；2.已存在工单时不要重复提交，可在原工单下补充照片或说明；3.若旧工单已关闭但故障复发，说明复发情况后重新提交。成功判据：同一故障只保留一个处理中工单即为成功；重复工单联系宿管合并。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'重复',_utf8mb4'提交工单',_utf8mb4'同一个故障我不小心提交了好几次怎么办？',_utf8mb4'["重复报修,工单,合并,宿管", "重复提交工单", "同一个故障我不小心提交了好几次怎么办？"]',_utf8mb4'["设备老化", "使用不当", "部件松动", "线路或管道问题"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效或出现安全异常时必须报修',1,_utf8mb4'PENDING',NULL),
(102,_utf8mb4'电热水器加热速度变慢',_utf8mb4'电热水器,加热速度变慢,排查,报修',_utf8mb4'宿舍电热水器出现加热速度变慢，应该怎么处理？',_utf8mb4'1.先断电并关闭进水阀，检查机身有无渗水、焦味或松动。；2.清理接口与滤网，复位漏保和温控设置后重新试机。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：加热与出水恢复正常即为成功；反复异常立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热水器',_utf8mb4'加热速度变慢',_utf8mb4'宿舍电热水器出现加热速度变慢，应该怎么处理？',_utf8mb4'["加热速度变慢", "电热水器故障", "电热水器异常", "宿舍电热水器出现加热速度变慢，应该怎么处理？"]',_utf8mb4'["加热管结垢", "温控器失灵", "安全阀异常", "线路接触不良"]',_utf8mb4'MEDIUM',0,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(103,_utf8mb4'电热水器显示屏不亮',_utf8mb4'电热水器,显示屏不亮,排查,报修',_utf8mb4'宿舍电热水器出现显示屏不亮，应该怎么处理？',_utf8mb4'1.先断电并关闭进水阀，检查机身有无渗水、焦味或松动。；2.清理接口与滤网，复位漏保和温控设置后重新试机。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：加热与出水恢复正常即为成功；反复异常立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热水器',_utf8mb4'显示屏不亮',_utf8mb4'宿舍电热水器出现显示屏不亮，应该怎么处理？',_utf8mb4'["显示屏不亮", "电热水器故障", "电热水器异常", "宿舍电热水器出现显示屏不亮，应该怎么处理？"]',_utf8mb4'["加热管结垢", "温控器失灵", "安全阀异常", "线路接触不良"]',_utf8mb4'MEDIUM',0,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(104,_utf8mb4'电热水器旋钮卡住',_utf8mb4'电热水器,旋钮卡住,排查,报修',_utf8mb4'宿舍电热水器出现旋钮卡住，应该怎么处理？',_utf8mb4'1.先断电并关闭进水阀，检查机身有无渗水、焦味或松动。；2.清理接口与滤网，复位漏保和温控设置后重新试机。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：加热与出水恢复正常即为成功；反复异常立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热水器',_utf8mb4'旋钮卡住',_utf8mb4'宿舍电热水器出现旋钮卡住，应该怎么处理？',_utf8mb4'["旋钮卡住", "电热水器故障", "电热水器异常", "宿舍电热水器出现旋钮卡住，应该怎么处理？"]',_utf8mb4'["加热管结垢", "温控器失灵", "安全阀异常", "线路接触不良"]',_utf8mb4'MEDIUM',0,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(105,_utf8mb4'电热水器出水忽小忽大',_utf8mb4'电热水器,出水忽小忽大,排查,报修',_utf8mb4'宿舍电热水器出现出水忽小忽大，应该怎么处理？',_utf8mb4'1.先断电并关闭进水阀，检查机身有无渗水、焦味或松动。；2.清理接口与滤网，复位漏保和温控设置后重新试机。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：加热与出水恢复正常即为成功；反复异常立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热水器',_utf8mb4'出水忽小忽大',_utf8mb4'宿舍电热水器出现出水忽小忽大，应该怎么处理？',_utf8mb4'["出水忽小忽大", "电热水器故障", "电热水器异常", "宿舍电热水器出现出水忽小忽大，应该怎么处理？"]',_utf8mb4'["加热管结垢", "温控器失灵", "安全阀异常", "线路接触不良"]',_utf8mb4'MEDIUM',0,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(106,_utf8mb4'电热水器水温过热跳停',_utf8mb4'电热水器,水温过热跳停,排查,报修',_utf8mb4'宿舍电热水器出现水温过热跳停，应该怎么处理？',_utf8mb4'1.先断电并关闭进水阀，检查机身有无渗水、焦味或松动。；2.清理接口与滤网，复位漏保和温控设置后重新试机。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：加热与出水恢复正常即为成功；反复异常立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热水器',_utf8mb4'水温过热跳停',_utf8mb4'宿舍电热水器出现水温过热跳停，应该怎么处理？',_utf8mb4'["水温过热跳停", "电热水器故障", "电热水器异常", "宿舍电热水器出现水温过热跳停，应该怎么处理？"]',_utf8mb4'["加热管结垢", "温控器失灵", "安全阀异常", "线路接触不良"]',_utf8mb4'MEDIUM',0,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(107,_utf8mb4'电热水器内胆异响',_utf8mb4'电热水器,内胆异响,排查,报修',_utf8mb4'宿舍电热水器出现内胆异响，应该怎么处理？',_utf8mb4'1.先断电并关闭进水阀，检查机身有无渗水、焦味或松动。；2.清理接口与滤网，复位漏保和温控设置后重新试机。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：加热与出水恢复正常即为成功；反复异常立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热水器',_utf8mb4'内胆异响',_utf8mb4'宿舍电热水器出现内胆异响，应该怎么处理？',_utf8mb4'["内胆异响", "电热水器故障", "电热水器异常", "宿舍电热水器出现内胆异响，应该怎么处理？"]',_utf8mb4'["加热管结垢", "温控器失灵", "安全阀异常", "线路接触不良"]',_utf8mb4'MEDIUM',0,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(108,_utf8mb4'电热水器安全阀持续滴水',_utf8mb4'电热水器,安全阀持续滴水,排查,报修',_utf8mb4'宿舍电热水器出现安全阀持续滴水，应该怎么处理？',_utf8mb4'1.先断电并关闭进水阀，检查机身有无渗水、焦味或松动。；2.清理接口与滤网，复位漏保和温控设置后重新试机。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：加热与出水恢复正常即为成功；反复异常立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热水器',_utf8mb4'安全阀持续滴水',_utf8mb4'宿舍电热水器出现安全阀持续滴水，应该怎么处理？',_utf8mb4'["安全阀持续滴水", "电热水器故障", "电热水器异常", "宿舍电热水器出现安全阀持续滴水，应该怎么处理？"]',_utf8mb4'["加热管结垢", "温控器失灵", "安全阀异常", "线路接触不良"]',_utf8mb4'MEDIUM',0,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(109,_utf8mb4'电热水器加热时跳闸',_utf8mb4'电热水器,加热时跳闸,排查,报修',_utf8mb4'宿舍电热水器出现加热时跳闸，应该怎么处理？',_utf8mb4'1.先断电并关闭进水阀，检查机身有无渗水、焦味或松动。；2.清理接口与滤网，复位漏保和温控设置后重新试机。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：加热与出水恢复正常即为成功；反复异常立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热水器',_utf8mb4'加热时跳闸',_utf8mb4'宿舍电热水器出现加热时跳闸，应该怎么处理？',_utf8mb4'["加热时跳闸", "电热水器故障", "电热水器异常", "宿舍电热水器出现加热时跳闸，应该怎么处理？"]',_utf8mb4'["加热管结垢", "温控器失灵", "安全阀异常", "线路接触不良"]',_utf8mb4'MEDIUM',0,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(110,_utf8mb4'电热水器指示灯不亮',_utf8mb4'电热水器,指示灯不亮,排查,报修',_utf8mb4'宿舍电热水器出现指示灯不亮，应该怎么处理？',_utf8mb4'1.先断电并关闭进水阀，检查机身有无渗水、焦味或松动。；2.清理接口与滤网，复位漏保和温控设置后重新试机。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：加热与出水恢复正常即为成功；反复异常立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热水器',_utf8mb4'指示灯不亮',_utf8mb4'宿舍电热水器出现指示灯不亮，应该怎么处理？',_utf8mb4'["指示灯不亮", "电热水器故障", "电热水器异常", "宿舍电热水器出现指示灯不亮，应该怎么处理？"]',_utf8mb4'["加热管结垢", "温控器失灵", "安全阀异常", "线路接触不良"]',_utf8mb4'MEDIUM',0,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(111,_utf8mb4'电热水器关机后耗电',_utf8mb4'电热水器,关机后耗电,排查,报修',_utf8mb4'宿舍电热水器出现关机后耗电，应该怎么处理？',_utf8mb4'1.先断电并关闭进水阀，检查机身有无渗水、焦味或松动。；2.清理接口与滤网，复位漏保和温控设置后重新试机。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：加热与出水恢复正常即为成功；反复异常立即停用报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'电热水器',_utf8mb4'关机后耗电',_utf8mb4'宿舍电热水器出现关机后耗电，应该怎么处理？',_utf8mb4'["关机后耗电", "电热水器故障", "电热水器异常", "宿舍电热水器出现关机后耗电，应该怎么处理？"]',_utf8mb4'["加热管结垢", "温控器失灵", "安全阀异常", "线路接触不良"]',_utf8mb4'MEDIUM',0,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(112,_utf8mb4'空调外机不启动',_utf8mb4'空调,外机不启动,排查,报修',_utf8mb4'宿舍空调出现外机不启动，应该怎么处理？',_utf8mb4'1.断电后清洗滤网，确认模式、温度与风速设置正确。；2.检查外机散热与排水，重启后运行十分钟观察效果。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：出风温度与排水恢复正常即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'外机不启动',_utf8mb4'宿舍空调出现外机不启动，应该怎么处理？',_utf8mb4'["外机不启动", "空调故障", "空调异常", "宿舍空调出现外机不启动，应该怎么处理？"]',_utf8mb4'["滤网积灰", "外机散热不良", "缺氟", "遥控或主板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(113,_utf8mb4'空调遥控按键失灵',_utf8mb4'空调,遥控按键失灵,排查,报修',_utf8mb4'宿舍空调出现遥控按键失灵，应该怎么处理？',_utf8mb4'1.断电后清洗滤网，确认模式、温度与风速设置正确。；2.检查外机散热与排水，重启后运行十分钟观察效果。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：出风温度与排水恢复正常即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'遥控按键失灵',_utf8mb4'宿舍空调出现遥控按键失灵，应该怎么处理？',_utf8mb4'["遥控按键失灵", "空调故障", "空调异常", "宿舍空调出现遥控按键失灵，应该怎么处理？"]',_utf8mb4'["滤网积灰", "外机散热不良", "缺氟", "遥控或主板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(114,_utf8mb4'空调出风口结冰',_utf8mb4'空调,出风口结冰,排查,报修',_utf8mb4'宿舍空调出现出风口结冰，应该怎么处理？',_utf8mb4'1.断电后清洗滤网，确认模式、温度与风速设置正确。；2.检查外机散热与排水，重启后运行十分钟观察效果。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：出风温度与排水恢复正常即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'出风口结冰',_utf8mb4'宿舍空调出现出风口结冰，应该怎么处理？',_utf8mb4'["出风口结冰", "空调故障", "空调异常", "宿舍空调出现出风口结冰，应该怎么处理？"]',_utf8mb4'["滤网积灰", "外机散热不良", "缺氟", "遥控或主板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(115,_utf8mb4'空调开机跳闸',_utf8mb4'空调,开机跳闸,排查,报修',_utf8mb4'宿舍空调出现开机跳闸，应该怎么处理？',_utf8mb4'1.断电后清洗滤网，确认模式、温度与风速设置正确。；2.检查外机散热与排水，重启后运行十分钟观察效果。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：出风温度与排水恢复正常即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'开机跳闸',_utf8mb4'宿舍空调出现开机跳闸，应该怎么处理？',_utf8mb4'["开机跳闸", "空调故障", "空调异常", "宿舍空调出现开机跳闸，应该怎么处理？"]',_utf8mb4'["滤网积灰", "外机散热不良", "缺氟", "遥控或主板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(116,_utf8mb4'空调制热效果差',_utf8mb4'空调,制热效果差,排查,报修',_utf8mb4'宿舍空调出现制热效果差，应该怎么处理？',_utf8mb4'1.断电后清洗滤网，确认模式、温度与风速设置正确。；2.检查外机散热与排水，重启后运行十分钟观察效果。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：出风温度与排水恢复正常即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'制热效果差',_utf8mb4'宿舍空调出现制热效果差，应该怎么处理？',_utf8mb4'["制热效果差", "空调故障", "空调异常", "宿舍空调出现制热效果差，应该怎么处理？"]',_utf8mb4'["滤网积灰", "外机散热不良", "缺氟", "遥控或主板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(117,_utf8mb4'空调内机异响',_utf8mb4'空调,内机异响,排查,报修',_utf8mb4'宿舍空调出现内机异响，应该怎么处理？',_utf8mb4'1.断电后清洗滤网，确认模式、温度与风速设置正确。；2.检查外机散热与排水，重启后运行十分钟观察效果。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：出风温度与排水恢复正常即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'内机异响',_utf8mb4'宿舍空调出现内机异响，应该怎么处理？',_utf8mb4'["内机异响", "空调故障", "空调异常", "宿舍空调出现内机异响，应该怎么处理？"]',_utf8mb4'["滤网积灰", "外机散热不良", "缺氟", "遥控或主板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(118,_utf8mb4'空调运行后停机',_utf8mb4'空调,运行后停机,排查,报修',_utf8mb4'宿舍空调出现运行后停机，应该怎么处理？',_utf8mb4'1.断电后清洗滤网，确认模式、温度与风速设置正确。；2.检查外机散热与排水，重启后运行十分钟观察效果。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：出风温度与排水恢复正常即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'运行后停机',_utf8mb4'宿舍空调出现运行后停机，应该怎么处理？',_utf8mb4'["运行后停机", "空调故障", "空调异常", "宿舍空调出现运行后停机，应该怎么处理？"]',_utf8mb4'["滤网积灰", "外机散热不良", "缺氟", "遥控或主板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(119,_utf8mb4'空调制冷慢',_utf8mb4'空调,制冷慢,排查,报修',_utf8mb4'宿舍空调出现制冷慢，应该怎么处理？',_utf8mb4'1.断电后清洗滤网，确认模式、温度与风速设置正确。；2.检查外机散热与排水，重启后运行十分钟观察效果。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：出风温度与排水恢复正常即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'制冷慢',_utf8mb4'宿舍空调出现制冷慢，应该怎么处理？',_utf8mb4'["制冷慢", "空调故障", "空调异常", "宿舍空调出现制冷慢，应该怎么处理？"]',_utf8mb4'["滤网积灰", "外机散热不良", "缺氟", "遥控或主板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(120,_utf8mb4'空调显示故障码',_utf8mb4'空调,显示故障码,排查,报修',_utf8mb4'宿舍空调出现显示故障码，应该怎么处理？',_utf8mb4'1.断电后清洗滤网，确认模式、温度与风速设置正确。；2.检查外机散热与排水，重启后运行十分钟观察效果。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：出风温度与排水恢复正常即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'显示故障码',_utf8mb4'宿舍空调出现显示故障码，应该怎么处理？',_utf8mb4'["显示故障码", "空调故障", "空调异常", "宿舍空调出现显示故障码，应该怎么处理？"]',_utf8mb4'["滤网积灰", "外机散热不良", "缺氟", "遥控或主板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(121,_utf8mb4'空调关机后风扇转',_utf8mb4'空调,关机后风扇转,排查,报修',_utf8mb4'宿舍空调出现关机后风扇转，应该怎么处理？',_utf8mb4'1.断电后清洗滤网，确认模式、温度与风速设置正确。；2.检查外机散热与排水，重启后运行十分钟观察效果。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：出风温度与排水恢复正常即为成功；外机不启动报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'空调',_utf8mb4'关机后风扇转',_utf8mb4'宿舍空调出现关机后风扇转，应该怎么处理？',_utf8mb4'["关机后风扇转", "空调故障", "空调异常", "宿舍空调出现关机后风扇转，应该怎么处理？"]',_utf8mb4'["滤网积灰", "外机散热不良", "缺氟", "遥控或主板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(122,_utf8mb4'洗衣机脱水震动大',_utf8mb4'洗衣机,脱水震动大,排查,报修',_utf8mb4'宿舍洗衣机出现脱水震动大，应该怎么处理？',_utf8mb4'1.暂停程序，检查排水管、滤网和门盖是否到位。；2.选择单脱水或快洗模式试运行，观察进水与排水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：进排水与甩干恢复正常即为成功；异响或反复报错报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣机',_utf8mb4'脱水震动大',_utf8mb4'宿舍洗衣机出现脱水震动大，应该怎么处理？',_utf8mb4'["脱水震动大", "洗衣机故障", "洗衣机异常", "宿舍洗衣机出现脱水震动大，应该怎么处理？"]',_utf8mb4'["排水管弯折", "滤网堵塞", "门盖未锁", "电机或排水泵故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(123,_utf8mb4'洗衣机门盖关上不启动',_utf8mb4'洗衣机,门盖关上不启动,排查,报修',_utf8mb4'宿舍洗衣机出现门盖关上不启动，应该怎么处理？',_utf8mb4'1.暂停程序，检查排水管、滤网和门盖是否到位。；2.选择单脱水或快洗模式试运行，观察进水与排水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：进排水与甩干恢复正常即为成功；异响或反复报错报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣机',_utf8mb4'门盖关上不启动',_utf8mb4'宿舍洗衣机出现门盖关上不启动，应该怎么处理？',_utf8mb4'["门盖关上不启动", "洗衣机故障", "洗衣机异常", "宿舍洗衣机出现门盖关上不启动，应该怎么处理？"]',_utf8mb4'["排水管弯折", "滤网堵塞", "门盖未锁", "电机或排水泵故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(124,_utf8mb4'洗衣机泡沫残留',_utf8mb4'洗衣机,泡沫残留,排查,报修',_utf8mb4'宿舍洗衣机出现泡沫残留，应该怎么处理？',_utf8mb4'1.暂停程序，检查排水管、滤网和门盖是否到位。；2.选择单脱水或快洗模式试运行，观察进水与排水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：进排水与甩干恢复正常即为成功；异响或反复报错报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣机',_utf8mb4'泡沫残留',_utf8mb4'宿舍洗衣机出现泡沫残留，应该怎么处理？',_utf8mb4'["泡沫残留", "洗衣机故障", "洗衣机异常", "宿舍洗衣机出现泡沫残留，应该怎么处理？"]',_utf8mb4'["排水管弯折", "滤网堵塞", "门盖未锁", "电机或排水泵故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(125,_utf8mb4'洗衣机预约失灵',_utf8mb4'洗衣机,预约失灵,排查,报修',_utf8mb4'宿舍洗衣机出现预约失灵，应该怎么处理？',_utf8mb4'1.暂停程序，检查排水管、滤网和门盖是否到位。；2.选择单脱水或快洗模式试运行，观察进水与排水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：进排水与甩干恢复正常即为成功；异响或反复报错报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣机',_utf8mb4'预约失灵',_utf8mb4'宿舍洗衣机出现预约失灵，应该怎么处理？',_utf8mb4'["预约失灵", "洗衣机故障", "洗衣机异常", "宿舍洗衣机出现预约失灵，应该怎么处理？"]',_utf8mb4'["排水管弯折", "滤网堵塞", "门盖未锁", "电机或排水泵故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(126,_utf8mb4'洗衣机洗后有异味',_utf8mb4'洗衣机,洗后有异味,排查,报修',_utf8mb4'宿舍洗衣机出现洗后有异味，应该怎么处理？',_utf8mb4'1.暂停程序，检查排水管、滤网和门盖是否到位。；2.选择单脱水或快洗模式试运行，观察进水与排水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：进排水与甩干恢复正常即为成功；异响或反复报错报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣机',_utf8mb4'洗后有异味',_utf8mb4'宿舍洗衣机出现洗后有异味，应该怎么处理？',_utf8mb4'["洗后有异味", "洗衣机故障", "洗衣机异常", "宿舍洗衣机出现洗后有异味，应该怎么处理？"]',_utf8mb4'["排水管弯折", "滤网堵塞", "门盖未锁", "电机或排水泵故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(127,_utf8mb4'洗衣机排水管脱落',_utf8mb4'洗衣机,排水管脱落,排查,报修',_utf8mb4'宿舍洗衣机出现排水管脱落，应该怎么处理？',_utf8mb4'1.暂停程序，检查排水管、滤网和门盖是否到位。；2.选择单脱水或快洗模式试运行，观察进水与排水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：进排水与甩干恢复正常即为成功；异响或反复报错报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣机',_utf8mb4'排水管脱落',_utf8mb4'宿舍洗衣机出现排水管脱落，应该怎么处理？',_utf8mb4'["排水管脱落", "洗衣机故障", "洗衣机异常", "宿舍洗衣机出现排水管脱落，应该怎么处理？"]',_utf8mb4'["排水管弯折", "滤网堵塞", "门盖未锁", "电机或排水泵故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(128,_utf8mb4'洗衣机程序乱跳',_utf8mb4'洗衣机,程序乱跳,排查,报修',_utf8mb4'宿舍洗衣机出现程序乱跳，应该怎么处理？',_utf8mb4'1.暂停程序，检查排水管、滤网和门盖是否到位。；2.选择单脱水或快洗模式试运行，观察进水与排水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：进排水与甩干恢复正常即为成功；异响或反复报错报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣机',_utf8mb4'程序乱跳',_utf8mb4'宿舍洗衣机出现程序乱跳，应该怎么处理？',_utf8mb4'["程序乱跳", "洗衣机故障", "洗衣机异常", "宿舍洗衣机出现程序乱跳，应该怎么处理？"]',_utf8mb4'["排水管弯折", "滤网堵塞", "门盖未锁", "电机或排水泵故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(129,_utf8mb4'洗衣机电机嗡嗡响',_utf8mb4'洗衣机,电机嗡嗡响,排查,报修',_utf8mb4'宿舍洗衣机出现电机嗡嗡响，应该怎么处理？',_utf8mb4'1.暂停程序，检查排水管、滤网和门盖是否到位。；2.选择单脱水或快洗模式试运行，观察进水与排水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：进排水与甩干恢复正常即为成功；异响或反复报错报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣机',_utf8mb4'电机嗡嗡响',_utf8mb4'宿舍洗衣机出现电机嗡嗡响，应该怎么处理？',_utf8mb4'["电机嗡嗡响", "洗衣机故障", "洗衣机异常", "宿舍洗衣机出现电机嗡嗡响，应该怎么处理？"]',_utf8mb4'["排水管弯折", "滤网堵塞", "门盖未锁", "电机或排水泵故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(130,_utf8mb4'洗衣机进水阀漏水',_utf8mb4'洗衣机,进水阀漏水,排查,报修',_utf8mb4'宿舍洗衣机出现进水阀漏水，应该怎么处理？',_utf8mb4'1.暂停程序，检查排水管、滤网和门盖是否到位。；2.选择单脱水或快洗模式试运行，观察进水与排水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：进排水与甩干恢复正常即为成功；异响或反复报错报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣机',_utf8mb4'进水阀漏水',_utf8mb4'宿舍洗衣机出现进水阀漏水，应该怎么处理？',_utf8mb4'["进水阀漏水", "洗衣机故障", "洗衣机异常", "宿舍洗衣机出现进水阀漏水，应该怎么处理？"]',_utf8mb4'["排水管弯折", "滤网堵塞", "门盖未锁", "电机或排水泵故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(131,_utf8mb4'洗衣机甩干时间过长',_utf8mb4'洗衣机,甩干时间过长,排查,报修',_utf8mb4'宿舍洗衣机出现甩干时间过长，应该怎么处理？',_utf8mb4'1.暂停程序，检查排水管、滤网和门盖是否到位。；2.选择单脱水或快洗模式试运行，观察进水与排水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：进排水与甩干恢复正常即为成功；异响或反复报错报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'洗衣机',_utf8mb4'甩干时间过长',_utf8mb4'宿舍洗衣机出现甩干时间过长，应该怎么处理？',_utf8mb4'["甩干时间过长", "洗衣机故障", "洗衣机异常", "宿舍洗衣机出现甩干时间过长，应该怎么处理？"]',_utf8mb4'["排水管弯折", "滤网堵塞", "门盖未锁", "电机或排水泵故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(132,_utf8mb4'路由器与网络网速突然变慢',_utf8mb4'路由器与网络,网速突然变慢,排查,报修',_utf8mb4'宿舍路由器与网络出现网速突然变慢，应该怎么处理？',_utf8mb4'1.重启光猫和路由器，检查网线、水晶头与指示灯。；2.清缓存、重新认证、修改信道或更新固件后测试。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：网页能正常打开且不掉线即为成功；光猫红灯报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由器与网络',_utf8mb4'网速突然变慢',_utf8mb4'宿舍路由器与网络出现网速突然变慢，应该怎么处理？',_utf8mb4'["网速突然变慢", "路由器与网络故障", "路由器与网络异常", "宿舍路由器与网络出现网速突然变慢，应该怎么处理？"]',_utf8mb4'["信号干扰", "固件过旧", "账号异常", "线路或光猫故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(133,_utf8mb4'路由器与网络手机能连电脑不能',_utf8mb4'路由器与网络,手机能连电脑不能,排查,报修',_utf8mb4'宿舍路由器与网络出现手机能连电脑不能，应该怎么处理？',_utf8mb4'1.重启光猫和路由器，检查网线、水晶头与指示灯。；2.清缓存、重新认证、修改信道或更新固件后测试。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：网页能正常打开且不掉线即为成功；光猫红灯报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由器与网络',_utf8mb4'手机能连电脑不能',_utf8mb4'宿舍路由器与网络出现手机能连电脑不能，应该怎么处理？',_utf8mb4'["手机能连电脑不能", "路由器与网络故障", "路由器与网络异常", "宿舍路由器与网络出现手机能连电脑不能，应该怎么处理？"]',_utf8mb4'["信号干扰", "固件过旧", "账号异常", "线路或光猫故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(134,_utf8mb4'路由器与网络管理页打不开',_utf8mb4'路由器与网络,管理页打不开,排查,报修',_utf8mb4'宿舍路由器与网络出现管理页打不开，应该怎么处理？',_utf8mb4'1.重启光猫和路由器，检查网线、水晶头与指示灯。；2.清缓存、重新认证、修改信道或更新固件后测试。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：网页能正常打开且不掉线即为成功；光猫红灯报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由器与网络',_utf8mb4'管理页打不开',_utf8mb4'宿舍路由器与网络出现管理页打不开，应该怎么处理？',_utf8mb4'["管理页打不开", "路由器与网络故障", "路由器与网络异常", "宿舍路由器与网络出现管理页打不开，应该怎么处理？"]',_utf8mb4'["信号干扰", "固件过旧", "账号异常", "线路或光猫故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(135,_utf8mb4'路由器与网络账号被挤下线',_utf8mb4'路由器与网络,账号被挤下线,排查,报修',_utf8mb4'宿舍路由器与网络出现账号被挤下线，应该怎么处理？',_utf8mb4'1.重启光猫和路由器，检查网线、水晶头与指示灯。；2.清缓存、重新认证、修改信道或更新固件后测试。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：网页能正常打开且不掉线即为成功；光猫红灯报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由器与网络',_utf8mb4'账号被挤下线',_utf8mb4'宿舍路由器与网络出现账号被挤下线，应该怎么处理？',_utf8mb4'["账号被挤下线", "路由器与网络故障", "路由器与网络异常", "宿舍路由器与网络出现账号被挤下线，应该怎么处理？"]',_utf8mb4'["信号干扰", "固件过旧", "账号异常", "线路或光猫故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(136,_utf8mb4'路由器与网络WiFi名称不见',_utf8mb4'路由器与网络,WiFi名称不见,排查,报修',_utf8mb4'宿舍路由器与网络出现WiFi名称不见，应该怎么处理？',_utf8mb4'1.重启光猫和路由器，检查网线、水晶头与指示灯。；2.清缓存、重新认证、修改信道或更新固件后测试。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：网页能正常打开且不掉线即为成功；光猫红灯报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由器与网络',_utf8mb4'WiFi名称不见',_utf8mb4'宿舍路由器与网络出现WiFi名称不见，应该怎么处理？',_utf8mb4'["WiFi名称不见", "路由器与网络故障", "路由器与网络异常", "宿舍路由器与网络出现WiFi名称不见，应该怎么处理？"]',_utf8mb4'["信号干扰", "固件过旧", "账号异常", "线路或光猫故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(137,_utf8mb4'路由器与网络5G频段搜不到',_utf8mb4'路由器与网络,5G频段搜不到,排查,报修',_utf8mb4'宿舍路由器与网络出现5G频段搜不到，应该怎么处理？',_utf8mb4'1.重启光猫和路由器，检查网线、水晶头与指示灯。；2.清缓存、重新认证、修改信道或更新固件后测试。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：网页能正常打开且不掉线即为成功；光猫红灯报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由器与网络',_utf8mb4'5G频段搜不到',_utf8mb4'宿舍路由器与网络出现5G频段搜不到，应该怎么处理？',_utf8mb4'["5G频段搜不到", "路由器与网络故障", "路由器与网络异常", "宿舍路由器与网络出现5G频段搜不到，应该怎么处理？"]',_utf8mb4'["信号干扰", "固件过旧", "账号异常", "线路或光猫故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(138,_utf8mb4'路由器与网络光猫红灯',_utf8mb4'路由器与网络,光猫红灯,排查,报修',_utf8mb4'宿舍路由器与网络出现光猫红灯，应该怎么处理？',_utf8mb4'1.重启光猫和路由器，检查网线、水晶头与指示灯。；2.清缓存、重新认证、修改信道或更新固件后测试。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：网页能正常打开且不掉线即为成功；光猫红灯报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由器与网络',_utf8mb4'光猫红灯',_utf8mb4'宿舍路由器与网络出现光猫红灯，应该怎么处理？',_utf8mb4'["光猫红灯", "路由器与网络故障", "路由器与网络异常", "宿舍路由器与网络出现光猫红灯，应该怎么处理？"]',_utf8mb4'["信号干扰", "固件过旧", "账号异常", "线路或光猫故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(139,_utf8mb4'路由器与网络WAN口灯不亮',_utf8mb4'路由器与网络,WAN口灯不亮,排查,报修',_utf8mb4'宿舍路由器与网络出现WAN口灯不亮，应该怎么处理？',_utf8mb4'1.重启光猫和路由器，检查网线、水晶头与指示灯。；2.清缓存、重新认证、修改信道或更新固件后测试。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：网页能正常打开且不掉线即为成功；光猫红灯报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由器与网络',_utf8mb4'WAN口灯不亮',_utf8mb4'宿舍路由器与网络出现WAN口灯不亮，应该怎么处理？',_utf8mb4'["WAN口灯不亮", "路由器与网络故障", "路由器与网络异常", "宿舍路由器与网络出现WAN口灯不亮，应该怎么处理？"]',_utf8mb4'["信号干扰", "固件过旧", "账号异常", "线路或光猫故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(140,_utf8mb4'路由器与网络DNS异常',_utf8mb4'路由器与网络,DNS异常,排查,报修',_utf8mb4'宿舍路由器与网络出现DNS异常，应该怎么处理？',_utf8mb4'1.重启光猫和路由器，检查网线、水晶头与指示灯。；2.清缓存、重新认证、修改信道或更新固件后测试。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：网页能正常打开且不掉线即为成功；光猫红灯报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由器与网络',_utf8mb4'DNS异常',_utf8mb4'宿舍路由器与网络出现DNS异常，应该怎么处理？',_utf8mb4'["DNS异常", "路由器与网络故障", "路由器与网络异常", "宿舍路由器与网络出现DNS异常，应该怎么处理？"]',_utf8mb4'["信号干扰", "固件过旧", "账号异常", "线路或光猫故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(141,_utf8mb4'路由器与网络水晶头松动',_utf8mb4'路由器与网络,水晶头松动,排查,报修',_utf8mb4'宿舍路由器与网络出现水晶头松动，应该怎么处理？',_utf8mb4'1.重启光猫和路由器，检查网线、水晶头与指示灯。；2.清缓存、重新认证、修改信道或更新固件后测试。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：网页能正常打开且不掉线即为成功；光猫红灯报修。',2,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'路由器与网络',_utf8mb4'水晶头松动',_utf8mb4'宿舍路由器与网络出现水晶头松动，应该怎么处理？',_utf8mb4'["水晶头松动", "路由器与网络故障", "路由器与网络异常", "宿舍路由器与网络出现水晶头松动，应该怎么处理？"]',_utf8mb4'["信号干扰", "固件过旧", "账号异常", "线路或光猫故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(142,_utf8mb4'插座与电路插座松动打火',_utf8mb4'插座与电路,插座松动打火,排查,报修',_utf8mb4'宿舍插座与电路出现插座松动打火，应该怎么处理？',_utf8mb4'1.先断开电器，查看空开、漏保是否跳闸并有焦味。；2.复位空开后单独试机，检查插座插拔是否松动打火花。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：供电恢复且无发热打火即为成功；反复跳闸停用报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座与电路',_utf8mb4'插座松动打火',_utf8mb4'宿舍插座与电路出现插座松动打火，应该怎么处理？',_utf8mb4'["插座松动打火", "插座与电路故障", "插座与电路异常", "宿舍插座与电路出现插座松动打火，应该怎么处理？"]',_utf8mb4'["空开跳闸", "插座松动", "线路老化", "漏电或短路"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效，或出现HIGH风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(143,_utf8mb4'插座与电路电闸合不上',_utf8mb4'插座与电路,电闸合不上,排查,报修',_utf8mb4'宿舍插座与电路出现电闸合不上，应该怎么处理？',_utf8mb4'1.先断开电器，查看空开、漏保是否跳闸并有焦味。；2.复位空开后单独试机，检查插座插拔是否松动打火花。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：供电恢复且无发热打火即为成功；反复跳闸停用报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座与电路',_utf8mb4'电闸合不上',_utf8mb4'宿舍插座与电路出现电闸合不上，应该怎么处理？',_utf8mb4'["电闸合不上", "插座与电路故障", "插座与电路异常", "宿舍插座与电路出现电闸合不上，应该怎么处理？"]',_utf8mb4'["空开跳闸", "插座松动", "线路老化", "漏电或短路"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效，或出现HIGH风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(144,_utf8mb4'插座与电路排插开关无反应',_utf8mb4'插座与电路,排插开关无反应,排查,报修',_utf8mb4'宿舍插座与电路出现排插开关无反应，应该怎么处理？',_utf8mb4'1.先断开电器，查看空开、漏保是否跳闸并有焦味。；2.复位空开后单独试机，检查插座插拔是否松动打火花。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：供电恢复且无发热打火即为成功；反复跳闸停用报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座与电路',_utf8mb4'排插开关无反应',_utf8mb4'宿舍插座与电路出现排插开关无反应，应该怎么处理？',_utf8mb4'["排插开关无反应", "插座与电路故障", "插座与电路异常", "宿舍插座与电路出现排插开关无反应，应该怎么处理？"]',_utf8mb4'["空开跳闸", "插座松动", "线路老化", "漏电或短路"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效，或出现HIGH风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(145,_utf8mb4'插座与电路卫生间灯不亮',_utf8mb4'插座与电路,卫生间灯不亮,排查,报修',_utf8mb4'宿舍插座与电路出现卫生间灯不亮，应该怎么处理？',_utf8mb4'1.先断开电器，查看空开、漏保是否跳闸并有焦味。；2.复位空开后单独试机，检查插座插拔是否松动打火花。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：供电恢复且无发热打火即为成功；反复跳闸停用报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座与电路',_utf8mb4'卫生间灯不亮',_utf8mb4'宿舍插座与电路出现卫生间灯不亮，应该怎么处理？',_utf8mb4'["卫生间灯不亮", "插座与电路故障", "插座与电路异常", "宿舍插座与电路出现卫生间灯不亮，应该怎么处理？"]',_utf8mb4'["空开跳闸", "插座松动", "线路老化", "漏电或短路"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效，或出现HIGH风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(146,_utf8mb4'插座与电路漏保复位不了',_utf8mb4'插座与电路,漏保复位不了,排查,报修',_utf8mb4'宿舍插座与电路出现漏保复位不了，应该怎么处理？',_utf8mb4'1.先断开电器，查看空开、漏保是否跳闸并有焦味。；2.复位空开后单独试机，检查插座插拔是否松动打火花。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：供电恢复且无发热打火即为成功；反复跳闸停用报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座与电路',_utf8mb4'漏保复位不了',_utf8mb4'宿舍插座与电路出现漏保复位不了，应该怎么处理？',_utf8mb4'["漏保复位不了", "插座与电路故障", "插座与电路异常", "宿舍插座与电路出现漏保复位不了，应该怎么处理？"]',_utf8mb4'["空开跳闸", "插座松动", "线路老化", "漏电或短路"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效，或出现HIGH风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(147,_utf8mb4'插座与电路插排发热冒烟',_utf8mb4'插座与电路,插排发热冒烟,排查,报修',_utf8mb4'宿舍插座与电路出现插排发热冒烟，应该怎么处理？',_utf8mb4'1.先断开电器，查看空开、漏保是否跳闸并有焦味。；2.复位空开后单独试机，检查插座插拔是否松动打火花。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：供电恢复且无发热打火即为成功；反复跳闸停用报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座与电路',_utf8mb4'插排发热冒烟',_utf8mb4'宿舍插座与电路出现插排发热冒烟，应该怎么处理？',_utf8mb4'["插排发热冒烟", "插座与电路故障", "插座与电路异常", "宿舍插座与电路出现插排发热冒烟，应该怎么处理？"]',_utf8mb4'["空开跳闸", "插座松动", "线路老化", "漏电或短路"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效，或出现HIGH风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(148,_utf8mb4'插座与电路声控灯不亮',_utf8mb4'插座与电路,声控灯不亮,排查,报修',_utf8mb4'宿舍插座与电路出现声控灯不亮，应该怎么处理？',_utf8mb4'1.先断开电器，查看空开、漏保是否跳闸并有焦味。；2.复位空开后单独试机，检查插座插拔是否松动打火花。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：供电恢复且无发热打火即为成功；反复跳闸停用报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座与电路',_utf8mb4'声控灯不亮',_utf8mb4'宿舍插座与电路出现声控灯不亮，应该怎么处理？',_utf8mb4'["声控灯不亮", "插座与电路故障", "插座与电路异常", "宿舍插座与电路出现声控灯不亮，应该怎么处理？"]',_utf8mb4'["空开跳闸", "插座松动", "线路老化", "漏电或短路"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效，或出现HIGH风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(149,_utf8mb4'插座与电路开关面板松脱',_utf8mb4'插座与电路,开关面板松脱,排查,报修',_utf8mb4'宿舍插座与电路出现开关面板松脱，应该怎么处理？',_utf8mb4'1.先断开电器，查看空开、漏保是否跳闸并有焦味。；2.复位空开后单独试机，检查插座插拔是否松动打火花。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：供电恢复且无发热打火即为成功；反复跳闸停用报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座与电路',_utf8mb4'开关面板松脱',_utf8mb4'宿舍插座与电路出现开关面板松脱，应该怎么处理？',_utf8mb4'["开关面板松脱", "插座与电路故障", "插座与电路异常", "宿舍插座与电路出现开关面板松脱，应该怎么处理？"]',_utf8mb4'["空开跳闸", "插座松动", "线路老化", "漏电或短路"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效，或出现HIGH风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(150,_utf8mb4'插座与电路电线裸露',_utf8mb4'插座与电路,电线裸露,排查,报修',_utf8mb4'宿舍插座与电路出现电线裸露，应该怎么处理？',_utf8mb4'1.先断开电器，查看空开、漏保是否跳闸并有焦味。；2.复位空开后单独试机，检查插座插拔是否松动打火花。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：供电恢复且无发热打火即为成功；反复跳闸停用报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座与电路',_utf8mb4'电线裸露',_utf8mb4'宿舍插座与电路出现电线裸露，应该怎么处理？',_utf8mb4'["电线裸露", "插座与电路故障", "插座与电路异常", "宿舍插座与电路出现电线裸露，应该怎么处理？"]',_utf8mb4'["空开跳闸", "插座松动", "线路老化", "漏电或短路"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效，或出现HIGH风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(151,_utf8mb4'插座与电路跳闸后部分没电',_utf8mb4'插座与电路,跳闸后部分没电,排查,报修',_utf8mb4'宿舍插座与电路出现跳闸后部分没电，应该怎么处理？',_utf8mb4'1.先断开电器，查看空开、漏保是否跳闸并有焦味。；2.复位空开后单独试机，检查插座插拔是否松动打火花。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：供电恢复且无发热打火即为成功；反复跳闸停用报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'插座与电路',_utf8mb4'跳闸后部分没电',_utf8mb4'宿舍插座与电路出现跳闸后部分没电，应该怎么处理？',_utf8mb4'["跳闸后部分没电", "插座与电路故障", "插座与电路异常", "宿舍插座与电路出现跳闸后部分没电，应该怎么处理？"]',_utf8mb4'["空开跳闸", "插座松动", "线路老化", "漏电或短路"]',_utf8mb4'HIGH',0,_utf8mb4'自行基础排查无效，或出现HIGH风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(152,_utf8mb4'水龙头与排水龙头口渗水',_utf8mb4'水龙头与排水,龙头口渗水,排查,报修',_utf8mb4'宿舍水龙头与排水出现龙头口渗水，应该怎么处理？',_utf8mb4'1.关闭角阀，清理起泡器/滤网并检查软管是否弯折。；2.全开角阀后放水观察，必要时用皮揣子疏通。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：水流恢复且无渗漏即为成功；持续堵塞或返水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙头与排水',_utf8mb4'龙头口渗水',_utf8mb4'宿舍水龙头与排水出现龙头口渗水，应该怎么处理？',_utf8mb4'["龙头口渗水", "水龙头与排水故障", "水龙头与排水异常", "宿舍水龙头与排水出现龙头口渗水，应该怎么处理？"]',_utf8mb4'["水垢堵塞", "角阀未全开", "管件松动", "管道堵塞"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(153,_utf8mb4'水龙头与排水洗手池返水',_utf8mb4'水龙头与排水,洗手池返水,排查,报修',_utf8mb4'宿舍水龙头与排水出现洗手池返水，应该怎么处理？',_utf8mb4'1.关闭角阀，清理起泡器/滤网并检查软管是否弯折。；2.全开角阀后放水观察，必要时用皮揣子疏通。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：水流恢复且无渗漏即为成功；持续堵塞或返水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙头与排水',_utf8mb4'洗手池返水',_utf8mb4'宿舍水龙头与排水出现洗手池返水，应该怎么处理？',_utf8mb4'["洗手池返水", "水龙头与排水故障", "水龙头与排水异常", "宿舍水龙头与排水出现洗手池返水，应该怎么处理？"]',_utf8mb4'["水垢堵塞", "角阀未全开", "管件松动", "管道堵塞"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(154,_utf8mb4'水龙头与排水花洒孔堵塞',_utf8mb4'水龙头与排水,花洒孔堵塞,排查,报修',_utf8mb4'宿舍水龙头与排水出现花洒孔堵塞，应该怎么处理？',_utf8mb4'1.关闭角阀，清理起泡器/滤网并检查软管是否弯折。；2.全开角阀后放水观察，必要时用皮揣子疏通。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：水流恢复且无渗漏即为成功；持续堵塞或返水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙头与排水',_utf8mb4'花洒孔堵塞',_utf8mb4'宿舍水龙头与排水出现花洒孔堵塞，应该怎么处理？',_utf8mb4'["花洒孔堵塞", "水龙头与排水故障", "水龙头与排水异常", "宿舍水龙头与排水出现花洒孔堵塞，应该怎么处理？"]',_utf8mb4'["水垢堵塞", "角阀未全开", "管件松动", "管道堵塞"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(155,_utf8mb4'水龙头与排水接头渗水',_utf8mb4'水龙头与排水,接头渗水,排查,报修',_utf8mb4'宿舍水龙头与排水出现接头渗水，应该怎么处理？',_utf8mb4'1.关闭角阀，清理起泡器/滤网并检查软管是否弯折。；2.全开角阀后放水观察，必要时用皮揣子疏通。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：水流恢复且无渗漏即为成功；持续堵塞或返水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙头与排水',_utf8mb4'接头渗水',_utf8mb4'宿舍水龙头与排水出现接头渗水，应该怎么处理？',_utf8mb4'["接头渗水", "水龙头与排水故障", "水龙头与排水异常", "宿舍水龙头与排水出现接头渗水，应该怎么处理？"]',_utf8mb4'["水垢堵塞", "角阀未全开", "管件松动", "管道堵塞"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(156,_utf8mb4'水龙头与排水角阀漏水',_utf8mb4'水龙头与排水,角阀漏水,排查,报修',_utf8mb4'宿舍水龙头与排水出现角阀漏水，应该怎么处理？',_utf8mb4'1.关闭角阀，清理起泡器/滤网并检查软管是否弯折。；2.全开角阀后放水观察，必要时用皮揣子疏通。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：水流恢复且无渗漏即为成功；持续堵塞或返水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙头与排水',_utf8mb4'角阀漏水',_utf8mb4'宿舍水龙头与排水出现角阀漏水，应该怎么处理？',_utf8mb4'["角阀漏水", "水龙头与排水故障", "水龙头与排水异常", "宿舍水龙头与排水出现角阀漏水，应该怎么处理？"]',_utf8mb4'["水垢堵塞", "角阀未全开", "管件松动", "管道堵塞"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(157,_utf8mb4'水龙头与排水软管鼓包',_utf8mb4'水龙头与排水,软管鼓包,排查,报修',_utf8mb4'宿舍水龙头与排水出现软管鼓包，应该怎么处理？',_utf8mb4'1.关闭角阀，清理起泡器/滤网并检查软管是否弯折。；2.全开角阀后放水观察，必要时用皮揣子疏通。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：水流恢复且无渗漏即为成功；持续堵塞或返水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙头与排水',_utf8mb4'软管鼓包',_utf8mb4'宿舍水龙头与排水出现软管鼓包，应该怎么处理？',_utf8mb4'["软管鼓包", "水龙头与排水故障", "水龙头与排水异常", "宿舍水龙头与排水出现软管鼓包，应该怎么处理？"]',_utf8mb4'["水垢堵塞", "角阀未全开", "管件松动", "管道堵塞"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(158,_utf8mb4'水龙头与排水地漏排水慢',_utf8mb4'水龙头与排水,地漏排水慢,排查,报修',_utf8mb4'宿舍水龙头与排水出现地漏排水慢，应该怎么处理？',_utf8mb4'1.关闭角阀，清理起泡器/滤网并检查软管是否弯折。；2.全开角阀后放水观察，必要时用皮揣子疏通。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：水流恢复且无渗漏即为成功；持续堵塞或返水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙头与排水',_utf8mb4'地漏排水慢',_utf8mb4'宿舍水龙头与排水出现地漏排水慢，应该怎么处理？',_utf8mb4'["地漏排水慢", "水龙头与排水故障", "水龙头与排水异常", "宿舍水龙头与排水出现地漏排水慢，应该怎么处理？"]',_utf8mb4'["水垢堵塞", "角阀未全开", "管件松动", "管道堵塞"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(159,_utf8mb4'水龙头与排水下水堵塞',_utf8mb4'水龙头与排水,下水堵塞,排查,报修',_utf8mb4'宿舍水龙头与排水出现下水堵塞，应该怎么处理？',_utf8mb4'1.关闭角阀，清理起泡器/滤网并检查软管是否弯折。；2.全开角阀后放水观察，必要时用皮揣子疏通。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：水流恢复且无渗漏即为成功；持续堵塞或返水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙头与排水',_utf8mb4'下水堵塞',_utf8mb4'宿舍水龙头与排水出现下水堵塞，应该怎么处理？',_utf8mb4'["下水堵塞", "水龙头与排水故障", "水龙头与排水异常", "宿舍水龙头与排水出现下水堵塞，应该怎么处理？"]',_utf8mb4'["水垢堵塞", "角阀未全开", "管件松动", "管道堵塞"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(160,_utf8mb4'水龙头与排水水锤异响',_utf8mb4'水龙头与排水,水锤异响,排查,报修',_utf8mb4'宿舍水龙头与排水出现水锤异响，应该怎么处理？',_utf8mb4'1.关闭角阀，清理起泡器/滤网并检查软管是否弯折。；2.全开角阀后放水观察，必要时用皮揣子疏通。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：水流恢复且无渗漏即为成功；持续堵塞或返水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙头与排水',_utf8mb4'水锤异响',_utf8mb4'宿舍水龙头与排水出现水锤异响，应该怎么处理？',_utf8mb4'["水锤异响", "水龙头与排水故障", "水龙头与排水异常", "宿舍水龙头与排水出现水锤异响，应该怎么处理？"]',_utf8mb4'["水垢堵塞", "角阀未全开", "管件松动", "管道堵塞"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(161,_utf8mb4'水龙头与排水水压忽高忽低',_utf8mb4'水龙头与排水,水压忽高忽低,排查,报修',_utf8mb4'宿舍水龙头与排水出现水压忽高忽低，应该怎么处理？',_utf8mb4'1.关闭角阀，清理起泡器/滤网并检查软管是否弯折。；2.全开角阀后放水观察，必要时用皮揣子疏通。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：水流恢复且无渗漏即为成功；持续堵塞或返水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'水龙头与排水',_utf8mb4'水压忽高忽低',_utf8mb4'宿舍水龙头与排水出现水压忽高忽低，应该怎么处理？',_utf8mb4'["水压忽高忽低", "水龙头与排水故障", "水龙头与排水异常", "宿舍水龙头与排水出现水压忽高忽低，应该怎么处理？"]',_utf8mb4'["水垢堵塞", "角阀未全开", "管件松动", "管道堵塞"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(162,_utf8mb4'门窗家具门把手断裂',_utf8mb4'门窗家具,门把手断裂,排查,报修',_utf8mb4'宿舍门窗家具出现门把手断裂，应该怎么处理？',_utf8mb4'1.检查合页、滑轨与螺丝，清理异物并拧紧松动处。；2.滴少量润滑油后反复开合测试是否顺畅。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：开合顺畅、锁舌到位即为成功；结构开裂停用报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门窗家具',_utf8mb4'门把手断裂',_utf8mb4'宿舍门窗家具出现门把手断裂，应该怎么处理？',_utf8mb4'["门把手断裂", "门窗家具故障", "门窗家具异常", "宿舍门窗家具出现门把手断裂，应该怎么处理？"]',_utf8mb4'["螺丝松动", "合页生锈", "锁舌错位", "板材变形"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(163,_utf8mb4'门窗家具窗合页生锈',_utf8mb4'门窗家具,窗合页生锈,排查,报修',_utf8mb4'宿舍门窗家具出现窗合页生锈，应该怎么处理？',_utf8mb4'1.检查合页、滑轨与螺丝，清理异物并拧紧松动处。；2.滴少量润滑油后反复开合测试是否顺畅。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：开合顺畅、锁舌到位即为成功；结构开裂停用报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门窗家具',_utf8mb4'窗合页生锈',_utf8mb4'宿舍门窗家具出现窗合页生锈，应该怎么处理？',_utf8mb4'["窗合页生锈", "门窗家具故障", "门窗家具异常", "宿舍门窗家具出现窗合页生锈，应该怎么处理？"]',_utf8mb4'["螺丝松动", "合页生锈", "锁舌错位", "板材变形"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(164,_utf8mb4'门窗家具衣柜隔板松脱',_utf8mb4'门窗家具,衣柜隔板松脱,排查,报修',_utf8mb4'宿舍门窗家具出现衣柜隔板松脱，应该怎么处理？',_utf8mb4'1.检查合页、滑轨与螺丝，清理异物并拧紧松动处。；2.滴少量润滑油后反复开合测试是否顺畅。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：开合顺畅、锁舌到位即为成功；结构开裂停用报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门窗家具',_utf8mb4'衣柜隔板松脱',_utf8mb4'宿舍门窗家具出现衣柜隔板松脱，应该怎么处理？',_utf8mb4'["衣柜隔板松脱", "门窗家具故障", "门窗家具异常", "宿舍门窗家具出现衣柜隔板松脱，应该怎么处理？"]',_utf8mb4'["螺丝松动", "合页生锈", "锁舌错位", "板材变形"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(165,_utf8mb4'门窗家具抽屉卡住',_utf8mb4'门窗家具,抽屉卡住,排查,报修',_utf8mb4'宿舍门窗家具出现抽屉卡住，应该怎么处理？',_utf8mb4'1.检查合页、滑轨与螺丝，清理异物并拧紧松动处。；2.滴少量润滑油后反复开合测试是否顺畅。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：开合顺畅、锁舌到位即为成功；结构开裂停用报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门窗家具',_utf8mb4'抽屉卡住',_utf8mb4'宿舍门窗家具出现抽屉卡住，应该怎么处理？',_utf8mb4'["抽屉卡住", "门窗家具故障", "门窗家具异常", "宿舍门窗家具出现抽屉卡住，应该怎么处理？"]',_utf8mb4'["螺丝松动", "合页生锈", "锁舌错位", "板材变形"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(166,_utf8mb4'门窗家具床护栏松动',_utf8mb4'门窗家具,床护栏松动,排查,报修',_utf8mb4'宿舍门窗家具出现床护栏松动，应该怎么处理？',_utf8mb4'1.检查合页、滑轨与螺丝，清理异物并拧紧松动处。；2.滴少量润滑油后反复开合测试是否顺畅。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：开合顺畅、锁舌到位即为成功；结构开裂停用报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门窗家具',_utf8mb4'床护栏松动',_utf8mb4'宿舍门窗家具出现床护栏松动，应该怎么处理？',_utf8mb4'["床护栏松动", "门窗家具故障", "门窗家具异常", "宿舍门窗家具出现床护栏松动，应该怎么处理？"]',_utf8mb4'["螺丝松动", "合页生锈", "锁舌错位", "板材变形"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(167,_utf8mb4'门窗家具窗帘杆掉落',_utf8mb4'门窗家具,窗帘杆掉落,排查,报修',_utf8mb4'宿舍门窗家具出现窗帘杆掉落，应该怎么处理？',_utf8mb4'1.检查合页、滑轨与螺丝，清理异物并拧紧松动处。；2.滴少量润滑油后反复开合测试是否顺畅。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：开合顺畅、锁舌到位即为成功；结构开裂停用报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门窗家具',_utf8mb4'窗帘杆掉落',_utf8mb4'宿舍门窗家具出现窗帘杆掉落，应该怎么处理？',_utf8mb4'["窗帘杆掉落", "门窗家具故障", "门窗家具异常", "宿舍门窗家具出现窗帘杆掉落，应该怎么处理？"]',_utf8mb4'["螺丝松动", "合页生锈", "锁舌错位", "板材变形"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(168,_utf8mb4'门窗家具门框变形',_utf8mb4'门窗家具,门框变形,排查,报修',_utf8mb4'宿舍门窗家具出现门框变形，应该怎么处理？',_utf8mb4'1.检查合页、滑轨与螺丝，清理异物并拧紧松动处。；2.滴少量润滑油后反复开合测试是否顺畅。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：开合顺畅、锁舌到位即为成功；结构开裂停用报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门窗家具',_utf8mb4'门框变形',_utf8mb4'宿舍门窗家具出现门框变形，应该怎么处理？',_utf8mb4'["门框变形", "门窗家具故障", "门窗家具异常", "宿舍门窗家具出现门框变形，应该怎么处理？"]',_utf8mb4'["螺丝松动", "合页生锈", "锁舌错位", "板材变形"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(169,_utf8mb4'门窗家具锁舌对不齐',_utf8mb4'门窗家具,锁舌对不齐,排查,报修',_utf8mb4'宿舍门窗家具出现锁舌对不齐，应该怎么处理？',_utf8mb4'1.检查合页、滑轨与螺丝，清理异物并拧紧松动处。；2.滴少量润滑油后反复开合测试是否顺畅。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：开合顺畅、锁舌到位即为成功；结构开裂停用报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门窗家具',_utf8mb4'锁舌对不齐',_utf8mb4'宿舍门窗家具出现锁舌对不齐，应该怎么处理？',_utf8mb4'["锁舌对不齐", "门窗家具故障", "门窗家具异常", "宿舍门窗家具出现锁舌对不齐，应该怎么处理？"]',_utf8mb4'["螺丝松动", "合页生锈", "锁舌错位", "板材变形"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(170,_utf8mb4'门窗家具玻璃破损',_utf8mb4'门窗家具,玻璃破损,排查,报修',_utf8mb4'宿舍门窗家具出现玻璃破损，应该怎么处理？',_utf8mb4'1.检查合页、滑轨与螺丝，清理异物并拧紧松动处。；2.滴少量润滑油后反复开合测试是否顺畅。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：开合顺畅、锁舌到位即为成功；结构开裂停用报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门窗家具',_utf8mb4'玻璃破损',_utf8mb4'宿舍门窗家具出现玻璃破损，应该怎么处理？',_utf8mb4'["玻璃破损", "门窗家具故障", "门窗家具异常", "宿舍门窗家具出现玻璃破损，应该怎么处理？"]',_utf8mb4'["螺丝松动", "合页生锈", "锁舌错位", "板材变形"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(171,_utf8mb4'门窗家具桌面板开裂',_utf8mb4'门窗家具,桌面板开裂,排查,报修',_utf8mb4'宿舍门窗家具出现桌面板开裂，应该怎么处理？',_utf8mb4'1.检查合页、滑轨与螺丝，清理异物并拧紧松动处。；2.滴少量润滑油后反复开合测试是否顺畅。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：开合顺畅、锁舌到位即为成功；结构开裂停用报修。',3,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'门窗家具',_utf8mb4'桌面板开裂',_utf8mb4'宿舍门窗家具出现桌面板开裂，应该怎么处理？',_utf8mb4'["桌面板开裂", "门窗家具故障", "门窗家具异常", "宿舍门窗家具出现桌面板开裂，应该怎么处理？"]',_utf8mb4'["螺丝松动", "合页生锈", "锁舌错位", "板材变形"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(172,_utf8mb4'马桶卫浴马桶盖松动',_utf8mb4'马桶卫浴,马桶盖松动,排查,报修',_utf8mb4'宿舍马桶卫浴出现马桶盖松动，应该怎么处理？',_utf8mb4'1.打开水箱检查水位与按钮，清理排污口异物。；2.用皮揣子疏通后试冲，检查地面有无渗水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：一次冲净且无渗水即为成功；持续堵塞或漏水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶卫浴',_utf8mb4'马桶盖松动',_utf8mb4'宿舍马桶卫浴出现马桶盖松动，应该怎么处理？',_utf8mb4'["马桶盖松动", "马桶卫浴故障", "马桶卫浴异常", "宿舍马桶卫浴出现马桶盖松动，应该怎么处理？"]',_utf8mb4'["水位过低", "冲水阀老化", "排污口堵塞", "管道返水"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(173,_utf8mb4'马桶卫浴冲水按钮按不动',_utf8mb4'马桶卫浴,冲水按钮按不动,排查,报修',_utf8mb4'宿舍马桶卫浴出现冲水按钮按不动，应该怎么处理？',_utf8mb4'1.打开水箱检查水位与按钮，清理排污口异物。；2.用皮揣子疏通后试冲，检查地面有无渗水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：一次冲净且无渗水即为成功；持续堵塞或漏水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶卫浴',_utf8mb4'冲水按钮按不动',_utf8mb4'宿舍马桶卫浴出现冲水按钮按不动，应该怎么处理？',_utf8mb4'["冲水按钮按不动", "马桶卫浴故障", "马桶卫浴异常", "宿舍马桶卫浴出现冲水按钮按不动，应该怎么处理？"]',_utf8mb4'["水位过低", "冲水阀老化", "排污口堵塞", "管道返水"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(174,_utf8mb4'马桶卫浴水箱漏水',_utf8mb4'马桶卫浴,水箱漏水,排查,报修',_utf8mb4'宿舍马桶卫浴出现水箱漏水，应该怎么处理？',_utf8mb4'1.打开水箱检查水位与按钮，清理排污口异物。；2.用皮揣子疏通后试冲，检查地面有无渗水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：一次冲净且无渗水即为成功；持续堵塞或漏水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶卫浴',_utf8mb4'水箱漏水',_utf8mb4'宿舍马桶卫浴出现水箱漏水，应该怎么处理？',_utf8mb4'["水箱漏水", "马桶卫浴故障", "马桶卫浴异常", "宿舍马桶卫浴出现水箱漏水，应该怎么处理？"]',_utf8mb4'["水位过低", "冲水阀老化", "排污口堵塞", "管道返水"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(175,_utf8mb4'马桶卫浴地漏反味',_utf8mb4'马桶卫浴,地漏反味,排查,报修',_utf8mb4'宿舍马桶卫浴出现地漏反味，应该怎么处理？',_utf8mb4'1.打开水箱检查水位与按钮，清理排污口异物。；2.用皮揣子疏通后试冲，检查地面有无渗水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：一次冲净且无渗水即为成功；持续堵塞或漏水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶卫浴',_utf8mb4'地漏反味',_utf8mb4'宿舍马桶卫浴出现地漏反味，应该怎么处理？',_utf8mb4'["地漏反味", "马桶卫浴故障", "马桶卫浴异常", "宿舍马桶卫浴出现地漏反味，应该怎么处理？"]',_utf8mb4'["水位过低", "冲水阀老化", "排污口堵塞", "管道返水"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(176,_utf8mb4'马桶卫浴马桶堵塞',_utf8mb4'马桶卫浴,马桶堵塞,排查,报修',_utf8mb4'宿舍马桶卫浴出现马桶堵塞，应该怎么处理？',_utf8mb4'1.打开水箱检查水位与按钮，清理排污口异物。；2.用皮揣子疏通后试冲，检查地面有无渗水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：一次冲净且无渗水即为成功；持续堵塞或漏水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶卫浴',_utf8mb4'马桶堵塞',_utf8mb4'宿舍马桶卫浴出现马桶堵塞，应该怎么处理？',_utf8mb4'["马桶堵塞", "马桶卫浴故障", "马桶卫浴异常", "宿舍马桶卫浴出现马桶堵塞，应该怎么处理？"]',_utf8mb4'["水位过低", "冲水阀老化", "排污口堵塞", "管道返水"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(177,_utf8mb4'马桶卫浴管道返水',_utf8mb4'马桶卫浴,管道返水,排查,报修',_utf8mb4'宿舍马桶卫浴出现管道返水，应该怎么处理？',_utf8mb4'1.打开水箱检查水位与按钮，清理排污口异物。；2.用皮揣子疏通后试冲，检查地面有无渗水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：一次冲净且无渗水即为成功；持续堵塞或漏水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶卫浴',_utf8mb4'管道返水',_utf8mb4'宿舍马桶卫浴出现管道返水，应该怎么处理？',_utf8mb4'["管道返水", "马桶卫浴故障", "马桶卫浴异常", "宿舍马桶卫浴出现管道返水，应该怎么处理？"]',_utf8mb4'["水位过低", "冲水阀老化", "排污口堵塞", "管道返水"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(178,_utf8mb4'马桶卫浴水箱不上水',_utf8mb4'马桶卫浴,水箱不上水,排查,报修',_utf8mb4'宿舍马桶卫浴出现水箱不上水，应该怎么处理？',_utf8mb4'1.打开水箱检查水位与按钮，清理排污口异物。；2.用皮揣子疏通后试冲，检查地面有无渗水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：一次冲净且无渗水即为成功；持续堵塞或漏水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶卫浴',_utf8mb4'水箱不上水',_utf8mb4'宿舍马桶卫浴出现水箱不上水，应该怎么处理？',_utf8mb4'["水箱不上水", "马桶卫浴故障", "马桶卫浴异常", "宿舍马桶卫浴出现水箱不上水，应该怎么处理？"]',_utf8mb4'["水位过低", "冲水阀老化", "排污口堵塞", "管道返水"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(179,_utf8mb4'马桶卫浴周边渗水',_utf8mb4'马桶卫浴,周边渗水,排查,报修',_utf8mb4'宿舍马桶卫浴出现周边渗水，应该怎么处理？',_utf8mb4'1.打开水箱检查水位与按钮，清理排污口异物。；2.用皮揣子疏通后试冲，检查地面有无渗水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：一次冲净且无渗水即为成功；持续堵塞或漏水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶卫浴',_utf8mb4'周边渗水',_utf8mb4'宿舍马桶卫浴出现周边渗水，应该怎么处理？',_utf8mb4'["周边渗水", "马桶卫浴故障", "马桶卫浴异常", "宿舍马桶卫浴出现周边渗水，应该怎么处理？"]',_utf8mb4'["水位过低", "冲水阀老化", "排污口堵塞", "管道返水"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(180,_utf8mb4'马桶卫浴冲水异响',_utf8mb4'马桶卫浴,冲水异响,排查,报修',_utf8mb4'宿舍马桶卫浴出现冲水异响，应该怎么处理？',_utf8mb4'1.打开水箱检查水位与按钮，清理排污口异物。；2.用皮揣子疏通后试冲，检查地面有无渗水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：一次冲净且无渗水即为成功；持续堵塞或漏水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶卫浴',_utf8mb4'冲水异响',_utf8mb4'宿舍马桶卫浴出现冲水异响，应该怎么处理？',_utf8mb4'["冲水异响", "马桶卫浴故障", "马桶卫浴异常", "宿舍马桶卫浴出现冲水异响，应该怎么处理？"]',_utf8mb4'["水位过低", "冲水阀老化", "排污口堵塞", "管道返水"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(181,_utf8mb4'马桶卫浴卫生纸堵塞',_utf8mb4'马桶卫浴,卫生纸堵塞,排查,报修',_utf8mb4'宿舍马桶卫浴出现卫生纸堵塞，应该怎么处理？',_utf8mb4'1.打开水箱检查水位与按钮，清理排污口异物。；2.用皮揣子疏通后试冲，检查地面有无渗水。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：一次冲净且无渗水即为成功；持续堵塞或漏水报修。',1,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'马桶卫浴',_utf8mb4'卫生纸堵塞',_utf8mb4'宿舍马桶卫浴出现卫生纸堵塞，应该怎么处理？',_utf8mb4'["卫生纸堵塞", "马桶卫浴故障", "马桶卫浴异常", "宿舍马桶卫浴出现卫生纸堵塞，应该怎么处理？"]',_utf8mb4'["水位过低", "冲水阀老化", "排污口堵塞", "管道返水"]',_utf8mb4'MEDIUM',1,_utf8mb4'自行基础排查无效，或出现MEDIUM风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(182,_utf8mb4'小家电饮水机不加热',_utf8mb4'小家电,饮水机不加热,排查,报修',_utf8mb4'宿舍小家电出现饮水机不加热，应该怎么处理？',_utf8mb4'1.断电清理灰尘与异物，检查插头、滤网和转轴。；2.通电试机并观察是否异味、异响或过热。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：功能恢复正常即为成功；有焦味或反复停转报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'小家电',_utf8mb4'饮水机不加热',_utf8mb4'宿舍小家电出现饮水机不加热，应该怎么处理？',_utf8mb4'["饮水机不加热", "小家电故障", "小家电异常", "宿舍小家电出现饮水机不加热，应该怎么处理？"]',_utf8mb4'["积灰或缺油", "电容或加热元件老化", "接触不良", "电路板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(183,_utf8mb4'小家电风扇摇头失效',_utf8mb4'小家电,风扇摇头失效,排查,报修',_utf8mb4'宿舍小家电出现风扇摇头失效，应该怎么处理？',_utf8mb4'1.断电清理灰尘与异物，检查插头、滤网和转轴。；2.通电试机并观察是否异味、异响或过热。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：功能恢复正常即为成功；有焦味或反复停转报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'小家电',_utf8mb4'风扇摇头失效',_utf8mb4'宿舍小家电出现风扇摇头失效，应该怎么处理？',_utf8mb4'["风扇摇头失效", "小家电故障", "小家电异常", "宿舍小家电出现风扇摇头失效，应该怎么处理？"]',_utf8mb4'["积灰或缺油", "电容或加热元件老化", "接触不良", "电路板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(184,_utf8mb4'小家电吹风机过热停',_utf8mb4'小家电,吹风机过热停,排查,报修',_utf8mb4'宿舍小家电出现吹风机过热停，应该怎么处理？',_utf8mb4'1.断电清理灰尘与异物，检查插头、滤网和转轴。；2.通电试机并观察是否异味、异响或过热。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：功能恢复正常即为成功；有焦味或反复停转报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'小家电',_utf8mb4'吹风机过热停',_utf8mb4'宿舍小家电出现吹风机过热停，应该怎么处理？',_utf8mb4'["吹风机过热停", "小家电故障", "小家电异常", "宿舍小家电出现吹风机过热停，应该怎么处理？"]',_utf8mb4'["积灰或缺油", "电容或加热元件老化", "接触不良", "电路板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(185,_utf8mb4'小家电热水壶不烧水',_utf8mb4'小家电,热水壶不烧水,排查,报修',_utf8mb4'宿舍小家电出现热水壶不烧水，应该怎么处理？',_utf8mb4'1.断电清理灰尘与异物，检查插头、滤网和转轴。；2.通电试机并观察是否异味、异响或过热。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：功能恢复正常即为成功；有焦味或反复停转报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'小家电',_utf8mb4'热水壶不烧水',_utf8mb4'宿舍小家电出现热水壶不烧水，应该怎么处理？',_utf8mb4'["热水壶不烧水", "小家电故障", "小家电异常", "宿舍小家电出现热水壶不烧水，应该怎么处理？"]',_utf8mb4'["积灰或缺油", "电容或加热元件老化", "接触不良", "电路板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(186,_utf8mb4'小家电电饭煲不通电',_utf8mb4'小家电,电饭煲不通电,排查,报修',_utf8mb4'宿舍小家电出现电饭煲不通电，应该怎么处理？',_utf8mb4'1.断电清理灰尘与异物，检查插头、滤网和转轴。；2.通电试机并观察是否异味、异响或过热。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：功能恢复正常即为成功；有焦味或反复停转报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'小家电',_utf8mb4'电饭煲不通电',_utf8mb4'宿舍小家电出现电饭煲不通电，应该怎么处理？',_utf8mb4'["电饭煲不通电", "小家电故障", "小家电异常", "宿舍小家电出现电饭煲不通电，应该怎么处理？"]',_utf8mb4'["积灰或缺油", "电容或加热元件老化", "接触不良", "电路板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(187,_utf8mb4'小家电加湿器不出雾',_utf8mb4'小家电,加湿器不出雾,排查,报修',_utf8mb4'宿舍小家电出现加湿器不出雾，应该怎么处理？',_utf8mb4'1.断电清理灰尘与异物，检查插头、滤网和转轴。；2.通电试机并观察是否异味、异响或过热。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：功能恢复正常即为成功；有焦味或反复停转报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'小家电',_utf8mb4'加湿器不出雾',_utf8mb4'宿舍小家电出现加湿器不出雾，应该怎么处理？',_utf8mb4'["加湿器不出雾", "小家电故障", "小家电异常", "宿舍小家电出现加湿器不出雾，应该怎么处理？"]',_utf8mb4'["积灰或缺油", "电容或加热元件老化", "接触不良", "电路板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(188,_utf8mb4'小家电微波炉不加热',_utf8mb4'小家电,微波炉不加热,排查,报修',_utf8mb4'宿舍小家电出现微波炉不加热，应该怎么处理？',_utf8mb4'1.断电清理灰尘与异物，检查插头、滤网和转轴。；2.通电试机并观察是否异味、异响或过热。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：功能恢复正常即为成功；有焦味或反复停转报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'小家电',_utf8mb4'微波炉不加热',_utf8mb4'宿舍小家电出现微波炉不加热，应该怎么处理？',_utf8mb4'["微波炉不加热", "小家电故障", "小家电异常", "宿舍小家电出现微波炉不加热，应该怎么处理？"]',_utf8mb4'["积灰或缺油", "电容或加热元件老化", "接触不良", "电路板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(189,_utf8mb4'小家电台灯闪烁',_utf8mb4'小家电,台灯闪烁,排查,报修',_utf8mb4'宿舍小家电出现台灯闪烁，应该怎么处理？',_utf8mb4'1.断电清理灰尘与异物，检查插头、滤网和转轴。；2.通电试机并观察是否异味、异响或过热。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：功能恢复正常即为成功；有焦味或反复停转报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'小家电',_utf8mb4'台灯闪烁',_utf8mb4'宿舍小家电出现台灯闪烁，应该怎么处理？',_utf8mb4'["台灯闪烁", "小家电故障", "小家电异常", "宿舍小家电出现台灯闪烁，应该怎么处理？"]',_utf8mb4'["积灰或缺油", "电容或加热元件老化", "接触不良", "电路板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(190,_utf8mb4'小家电排插没电',_utf8mb4'小家电,排插没电,排查,报修',_utf8mb4'宿舍小家电出现排插没电，应该怎么处理？',_utf8mb4'1.断电清理灰尘与异物，检查插头、滤网和转轴。；2.通电试机并观察是否异味、异响或过热。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：功能恢复正常即为成功；有焦味或反复停转报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'小家电',_utf8mb4'排插没电',_utf8mb4'宿舍小家电出现排插没电，应该怎么处理？',_utf8mb4'["排插没电", "小家电故障", "小家电异常", "宿舍小家电出现排插没电，应该怎么处理？"]',_utf8mb4'["积灰或缺油", "电容或加热元件老化", "接触不良", "电路板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(191,_utf8mb4'小家电投影仪无画面',_utf8mb4'小家电,投影仪无画面,排查,报修',_utf8mb4'宿舍小家电出现投影仪无画面，应该怎么处理？',_utf8mb4'1.断电清理灰尘与异物，检查插头、滤网和转轴。；2.通电试机并观察是否异味、异响或过热。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：功能恢复正常即为成功；有焦味或反复停转报修。',4,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'小家电',_utf8mb4'投影仪无画面',_utf8mb4'宿舍小家电出现投影仪无画面，应该怎么处理？',_utf8mb4'["投影仪无画面", "小家电故障", "小家电异常", "宿舍小家电出现投影仪无画面，应该怎么处理？"]',_utf8mb4'["积灰或缺油", "电容或加热元件老化", "接触不良", "电路板故障"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(192,_utf8mb4'报修咨询发现烟味',_utf8mb4'报修咨询,发现烟味,排查,报修',_utf8mb4'宿舍报修咨询出现发现烟味，应该怎么处理？',_utf8mb4'1.先确认是否属于漏水、漏电、冒烟等紧急情况。；2.整理楼栋、房间、照片和故障现象后提交或查询工单。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修咨询',_utf8mb4'发现烟味',_utf8mb4'宿舍报修咨询出现发现烟味，应该怎么处理？',_utf8mb4'["发现烟味", "报修咨询故障", "报修咨询异常", "宿舍报修咨询出现发现烟味，应该怎么处理？"]',_utf8mb4'["流程不熟", "信息不全", "紧急程度误判", "进度未同步"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(193,_utf8mb4'报修咨询大面积积水',_utf8mb4'报修咨询,大面积积水,排查,报修',_utf8mb4'宿舍报修咨询出现大面积积水，应该怎么处理？',_utf8mb4'1.先确认是否属于漏水、漏电、冒烟等紧急情况。；2.整理楼栋、房间、照片和故障现象后提交或查询工单。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修咨询',_utf8mb4'大面积积水',_utf8mb4'宿舍报修咨询出现大面积积水，应该怎么处理？',_utf8mb4'["大面积积水", "报修咨询故障", "报修咨询异常", "宿舍报修咨询出现大面积积水，应该怎么处理？"]',_utf8mb4'["流程不熟", "信息不全", "紧急程度误判", "进度未同步"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(194,_utf8mb4'报修咨询丢失钥匙',_utf8mb4'报修咨询,丢失钥匙,排查,报修',_utf8mb4'宿舍报修咨询出现丢失钥匙，应该怎么处理？',_utf8mb4'1.先确认是否属于漏水、漏电、冒烟等紧急情况。；2.整理楼栋、房间、照片和故障现象后提交或查询工单。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修咨询',_utf8mb4'丢失钥匙',_utf8mb4'宿舍报修咨询出现丢失钥匙，应该怎么处理？',_utf8mb4'["丢失钥匙", "报修咨询故障", "报修咨询异常", "宿舍报修咨询出现丢失钥匙，应该怎么处理？"]',_utf8mb4'["流程不熟", "信息不全", "紧急程度误判", "进度未同步"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(195,_utf8mb4'报修咨询如何催单',_utf8mb4'报修咨询,如何催单,排查,报修',_utf8mb4'宿舍报修咨询出现如何催单，应该怎么处理？',_utf8mb4'1.先确认是否属于漏水、漏电、冒烟等紧急情况。；2.整理楼栋、房间、照片和故障现象后提交或查询工单。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修咨询',_utf8mb4'如何催单',_utf8mb4'宿舍报修咨询出现如何催单，应该怎么处理？',_utf8mb4'["如何催单", "报修咨询故障", "报修咨询异常", "宿舍报修咨询出现如何催单，应该怎么处理？"]',_utf8mb4'["流程不熟", "信息不全", "紧急程度误判", "进度未同步"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(196,_utf8mb4'报修咨询如何改约',_utf8mb4'报修咨询,如何改约,排查,报修',_utf8mb4'宿舍报修咨询出现如何改约，应该怎么处理？',_utf8mb4'1.先确认是否属于漏水、漏电、冒烟等紧急情况。；2.整理楼栋、房间、照片和故障现象后提交或查询工单。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修咨询',_utf8mb4'如何改约',_utf8mb4'宿舍报修咨询出现如何改约，应该怎么处理？',_utf8mb4'["如何改约", "报修咨询故障", "报修咨询异常", "宿舍报修咨询出现如何改约，应该怎么处理？"]',_utf8mb4'["流程不熟", "信息不全", "紧急程度误判", "进度未同步"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(197,_utf8mb4'报修咨询取消工单',_utf8mb4'报修咨询,取消工单,排查,报修',_utf8mb4'宿舍报修咨询出现取消工单，应该怎么处理？',_utf8mb4'1.先确认是否属于漏水、漏电、冒烟等紧急情况。；2.整理楼栋、房间、照片和故障现象后提交或查询工单。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修咨询',_utf8mb4'取消工单',_utf8mb4'宿舍报修咨询出现取消工单，应该怎么处理？',_utf8mb4'["取消工单", "报修咨询故障", "报修咨询异常", "宿舍报修咨询出现取消工单，应该怎么处理？"]',_utf8mb4'["流程不熟", "信息不全", "紧急程度误判", "进度未同步"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(198,_utf8mb4'报修咨询照片怎么拍',_utf8mb4'报修咨询,照片怎么拍,排查,报修',_utf8mb4'宿舍报修咨询出现照片怎么拍，应该怎么处理？',_utf8mb4'1.先确认是否属于漏水、漏电、冒烟等紧急情况。；2.整理楼栋、房间、照片和故障现象后提交或查询工单。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修咨询',_utf8mb4'照片怎么拍',_utf8mb4'宿舍报修咨询出现照片怎么拍，应该怎么处理？',_utf8mb4'["照片怎么拍", "报修咨询故障", "报修咨询异常", "宿舍报修咨询出现照片怎么拍，应该怎么处理？"]',_utf8mb4'["流程不熟", "信息不全", "紧急程度误判", "进度未同步"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(199,_utf8mb4'报修咨询紧急联系人',_utf8mb4'报修咨询,紧急联系人,排查,报修',_utf8mb4'宿舍报修咨询出现紧急联系人，应该怎么处理？',_utf8mb4'1.先确认是否属于漏水、漏电、冒烟等紧急情况。；2.整理楼栋、房间、照片和故障现象后提交或查询工单。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修咨询',_utf8mb4'紧急联系人',_utf8mb4'宿舍报修咨询出现紧急联系人，应该怎么处理？',_utf8mb4'["紧急联系人", "报修咨询故障", "报修咨询异常", "宿舍报修咨询出现紧急联系人，应该怎么处理？"]',_utf8mb4'["流程不熟", "信息不全", "紧急程度误判", "进度未同步"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(200,_utf8mb4'报修咨询是否收费',_utf8mb4'报修咨询,是否收费,排查,报修',_utf8mb4'宿舍报修咨询出现是否收费，应该怎么处理？',_utf8mb4'1.先确认是否属于漏水、漏电、冒烟等紧急情况。；2.整理楼栋、房间、照片和故障现象后提交或查询工单。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修咨询',_utf8mb4'是否收费',_utf8mb4'宿舍报修咨询出现是否收费，应该怎么处理？',_utf8mb4'["是否收费", "报修咨询故障", "报修咨询异常", "宿舍报修咨询出现是否收费，应该怎么处理？"]',_utf8mb4'["流程不熟", "信息不全", "紧急程度误判", "进度未同步"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL),
(201,_utf8mb4'报修咨询如何评价',_utf8mb4'报修咨询,如何评价,排查,报修',_utf8mb4'宿舍报修咨询出现如何评价，应该怎么处理？',_utf8mb4'1.先确认是否属于漏水、漏电、冒烟等紧急情况。；2.整理楼栋、房间、照片和故障现象后提交或查询工单。；3.仍无法解决或出现安全异常时停止操作并报修。
成功判据：信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',5,_utf8mb4'MANUAL',NULL,0,_utf8mb4'APPROVED',NULL,0,_utf8mb4'报修咨询',_utf8mb4'如何评价',_utf8mb4'宿舍报修咨询出现如何评价，应该怎么处理？',_utf8mb4'["如何评价", "报修咨询故障", "报修咨询异常", "宿舍报修咨询出现如何评价，应该怎么处理？"]',_utf8mb4'["流程不熟", "信息不全", "紧急程度误判", "进度未同步"]',_utf8mb4'LOW',1,_utf8mb4'自行基础排查无效，或出现LOW风险、异响、漏水、焦味时必须报修',1,_utf8mb4'PENDING',NULL)
;

INSERT INTO `knowledge_step` (`id`,`knowledge_id`,`step_order`,`instruction`,`success_criteria`,`risk_level`,`requires_professional`) VALUES
(1,2,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(2,2,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(3,2,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(4,3,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(5,3,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(6,3,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(7,4,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(8,4,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(9,4,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(10,5,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(11,5,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(12,5,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(13,6,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(14,6,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(15,6,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(16,7,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(17,7,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(18,7,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(19,8,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(20,8,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(21,8,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(22,9,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(23,9,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(24,9,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(25,10,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(26,10,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(27,10,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(28,11,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(29,11,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(30,11,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(31,12,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(32,12,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(33,12,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(34,13,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(35,13,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(36,13,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(37,14,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(38,14,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(39,14,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(40,15,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(41,15,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(42,15,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(43,16,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(44,16,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(45,16,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(46,17,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(47,17,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(48,17,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(49,18,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(50,18,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(51,18,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(52,19,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(53,19,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(54,19,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(55,20,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(56,20,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(57,20,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(58,21,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(59,21,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(60,21,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(61,22,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(62,22,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(63,22,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(64,23,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(65,23,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(66,23,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(67,24,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(68,24,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(69,24,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(70,25,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(71,25,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(72,25,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(73,26,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(74,26,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(75,26,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(76,27,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(77,27,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(78,27,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(79,28,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(80,28,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(81,28,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(82,29,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(83,29,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(84,29,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(85,30,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(86,30,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(87,30,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(88,31,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(89,31,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(90,31,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(91,32,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(92,32,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(93,32,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(94,33,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(95,33,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(96,33,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(97,34,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(98,34,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(99,34,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(100,35,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(101,35,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(102,35,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(103,36,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(104,36,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(105,36,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(106,37,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(107,37,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(108,37,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(109,38,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(110,38,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(111,38,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(112,39,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(113,39,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(114,39,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(115,40,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(116,40,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(117,40,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(118,41,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(119,41,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(120,41,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(121,42,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(122,42,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(123,42,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(124,43,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(125,43,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(126,43,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(127,44,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(128,44,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(129,44,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(130,45,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(131,45,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(132,45,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(133,46,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(134,46,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(135,46,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(136,47,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(137,47,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(138,47,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(139,48,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(140,48,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(141,48,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(142,49,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(143,49,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(144,49,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(145,50,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(146,50,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(147,50,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(148,51,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(149,51,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(150,51,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(151,52,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(152,52,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(153,52,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(154,53,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(155,53,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(156,53,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(157,54,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(158,54,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(159,54,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(160,55,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(161,55,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(162,55,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(163,56,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(164,56,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(165,56,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(166,57,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(167,57,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(168,57,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(169,58,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(170,58,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(171,58,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(172,59,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(173,59,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(174,59,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(175,60,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(176,60,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(177,60,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(178,61,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(179,61,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(180,61,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(181,62,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(182,62,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(183,62,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(184,63,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(185,63,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(186,63,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(187,64,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(188,64,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(189,64,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(190,65,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(191,65,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(192,65,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(193,66,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(194,66,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(195,66,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(196,67,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(197,67,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(198,67,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(199,68,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(200,68,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(201,68,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(202,69,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(203,69,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(204,69,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(205,70,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(206,70,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(207,70,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(208,71,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(209,71,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(210,71,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(211,72,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(212,72,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(213,72,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(214,73,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(215,73,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(216,73,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(217,74,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(218,74,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(219,74,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(220,75,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(221,75,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(222,75,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(223,76,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(224,76,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(225,76,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(226,77,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(227,77,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(228,77,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(229,78,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(230,78,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(231,78,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(232,79,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(233,79,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(234,79,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(235,80,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(236,80,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(237,80,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(238,81,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(239,81,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(240,81,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(241,82,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(242,82,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(243,82,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(244,83,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(245,83,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(246,83,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(247,84,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(248,84,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(249,84,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(250,85,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(251,85,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(252,85,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(253,86,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(254,86,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(255,86,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(256,87,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(257,87,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(258,87,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(259,88,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(260,88,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(261,88,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(262,89,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(263,89,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(264,89,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(265,90,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(266,90,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(267,90,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(268,91,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(269,91,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(270,91,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(271,92,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(272,92,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(273,92,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(274,93,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(275,93,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(276,93,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(277,94,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(278,94,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(279,94,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(280,95,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(281,95,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(282,95,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(283,96,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(284,96,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(285,96,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(286,97,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(287,97,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(288,97,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(289,98,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(290,98,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(291,98,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(292,99,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(293,99,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(294,99,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(295,100,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(296,100,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(297,100,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(298,101,1,_utf8mb4'先看有无漏水、焦味、松动等明显异常。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(299,101,2,_utf8mb4'按说明做基础排查：清理、紧固、复位或重启。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(300,101,3,_utf8mb4'仍无效或涉及线路/管道时停止操作并报修。',_utf8mb4'恢复正常即为成功；仍异常报修。',_utf8mb4'HIGH',1),
(1001,102,1,_utf8mb4'先断电并关闭进水阀，检查机身有无渗水、焦味或松动。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1002,102,2,_utf8mb4'清理接口与滤网，复位漏保和温控设置后重新试机。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1003,102,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'加热与出水恢复正常即为成功；反复异常立即停用报修。',_utf8mb4'HIGH',1),
(1004,103,1,_utf8mb4'先断电并关闭进水阀，检查机身有无渗水、焦味或松动。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1005,103,2,_utf8mb4'清理接口与滤网，复位漏保和温控设置后重新试机。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1006,103,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'加热与出水恢复正常即为成功；反复异常立即停用报修。',_utf8mb4'HIGH',1),
(1007,104,1,_utf8mb4'先断电并关闭进水阀，检查机身有无渗水、焦味或松动。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1008,104,2,_utf8mb4'清理接口与滤网，复位漏保和温控设置后重新试机。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1009,104,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'加热与出水恢复正常即为成功；反复异常立即停用报修。',_utf8mb4'HIGH',1),
(1010,105,1,_utf8mb4'先断电并关闭进水阀，检查机身有无渗水、焦味或松动。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1011,105,2,_utf8mb4'清理接口与滤网，复位漏保和温控设置后重新试机。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1012,105,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'加热与出水恢复正常即为成功；反复异常立即停用报修。',_utf8mb4'HIGH',1),
(1013,106,1,_utf8mb4'先断电并关闭进水阀，检查机身有无渗水、焦味或松动。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1014,106,2,_utf8mb4'清理接口与滤网，复位漏保和温控设置后重新试机。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1015,106,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'加热与出水恢复正常即为成功；反复异常立即停用报修。',_utf8mb4'HIGH',1),
(1016,107,1,_utf8mb4'先断电并关闭进水阀，检查机身有无渗水、焦味或松动。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1017,107,2,_utf8mb4'清理接口与滤网，复位漏保和温控设置后重新试机。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1018,107,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'加热与出水恢复正常即为成功；反复异常立即停用报修。',_utf8mb4'HIGH',1),
(1019,108,1,_utf8mb4'先断电并关闭进水阀，检查机身有无渗水、焦味或松动。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1020,108,2,_utf8mb4'清理接口与滤网，复位漏保和温控设置后重新试机。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1021,108,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'加热与出水恢复正常即为成功；反复异常立即停用报修。',_utf8mb4'HIGH',1),
(1022,109,1,_utf8mb4'先断电并关闭进水阀，检查机身有无渗水、焦味或松动。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1023,109,2,_utf8mb4'清理接口与滤网，复位漏保和温控设置后重新试机。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1024,109,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'加热与出水恢复正常即为成功；反复异常立即停用报修。',_utf8mb4'HIGH',1),
(1025,110,1,_utf8mb4'先断电并关闭进水阀，检查机身有无渗水、焦味或松动。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1026,110,2,_utf8mb4'清理接口与滤网，复位漏保和温控设置后重新试机。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1027,110,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'加热与出水恢复正常即为成功；反复异常立即停用报修。',_utf8mb4'HIGH',1),
(1028,111,1,_utf8mb4'先断电并关闭进水阀，检查机身有无渗水、焦味或松动。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1029,111,2,_utf8mb4'清理接口与滤网，复位漏保和温控设置后重新试机。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1030,111,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'加热与出水恢复正常即为成功；反复异常立即停用报修。',_utf8mb4'HIGH',1),
(1031,112,1,_utf8mb4'断电后清洗滤网，确认模式、温度与风速设置正确。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1032,112,2,_utf8mb4'检查外机散热与排水，重启后运行十分钟观察效果。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1033,112,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'出风温度与排水恢复正常即为成功；外机不启动报修。',_utf8mb4'HIGH',1),
(1034,113,1,_utf8mb4'断电后清洗滤网，确认模式、温度与风速设置正确。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1035,113,2,_utf8mb4'检查外机散热与排水，重启后运行十分钟观察效果。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1036,113,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'出风温度与排水恢复正常即为成功；外机不启动报修。',_utf8mb4'HIGH',1),
(1037,114,1,_utf8mb4'断电后清洗滤网，确认模式、温度与风速设置正确。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1038,114,2,_utf8mb4'检查外机散热与排水，重启后运行十分钟观察效果。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1039,114,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'出风温度与排水恢复正常即为成功；外机不启动报修。',_utf8mb4'HIGH',1),
(1040,115,1,_utf8mb4'断电后清洗滤网，确认模式、温度与风速设置正确。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1041,115,2,_utf8mb4'检查外机散热与排水，重启后运行十分钟观察效果。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1042,115,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'出风温度与排水恢复正常即为成功；外机不启动报修。',_utf8mb4'HIGH',1),
(1043,116,1,_utf8mb4'断电后清洗滤网，确认模式、温度与风速设置正确。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1044,116,2,_utf8mb4'检查外机散热与排水，重启后运行十分钟观察效果。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1045,116,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'出风温度与排水恢复正常即为成功；外机不启动报修。',_utf8mb4'HIGH',1),
(1046,117,1,_utf8mb4'断电后清洗滤网，确认模式、温度与风速设置正确。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1047,117,2,_utf8mb4'检查外机散热与排水，重启后运行十分钟观察效果。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1048,117,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'出风温度与排水恢复正常即为成功；外机不启动报修。',_utf8mb4'HIGH',1),
(1049,118,1,_utf8mb4'断电后清洗滤网，确认模式、温度与风速设置正确。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1050,118,2,_utf8mb4'检查外机散热与排水，重启后运行十分钟观察效果。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1051,118,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'出风温度与排水恢复正常即为成功；外机不启动报修。',_utf8mb4'HIGH',1),
(1052,119,1,_utf8mb4'断电后清洗滤网，确认模式、温度与风速设置正确。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1053,119,2,_utf8mb4'检查外机散热与排水，重启后运行十分钟观察效果。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1054,119,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'出风温度与排水恢复正常即为成功；外机不启动报修。',_utf8mb4'HIGH',1),
(1055,120,1,_utf8mb4'断电后清洗滤网，确认模式、温度与风速设置正确。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1056,120,2,_utf8mb4'检查外机散热与排水，重启后运行十分钟观察效果。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1057,120,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'出风温度与排水恢复正常即为成功；外机不启动报修。',_utf8mb4'HIGH',1),
(1058,121,1,_utf8mb4'断电后清洗滤网，确认模式、温度与风速设置正确。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1059,121,2,_utf8mb4'检查外机散热与排水，重启后运行十分钟观察效果。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1060,121,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'出风温度与排水恢复正常即为成功；外机不启动报修。',_utf8mb4'HIGH',1),
(1061,122,1,_utf8mb4'暂停程序，检查排水管、滤网和门盖是否到位。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1062,122,2,_utf8mb4'选择单脱水或快洗模式试运行，观察进水与排水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1063,122,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'进排水与甩干恢复正常即为成功；异响或反复报错报修。',_utf8mb4'HIGH',1),
(1064,123,1,_utf8mb4'暂停程序，检查排水管、滤网和门盖是否到位。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1065,123,2,_utf8mb4'选择单脱水或快洗模式试运行，观察进水与排水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1066,123,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'进排水与甩干恢复正常即为成功；异响或反复报错报修。',_utf8mb4'HIGH',1),
(1067,124,1,_utf8mb4'暂停程序，检查排水管、滤网和门盖是否到位。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1068,124,2,_utf8mb4'选择单脱水或快洗模式试运行，观察进水与排水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1069,124,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'进排水与甩干恢复正常即为成功；异响或反复报错报修。',_utf8mb4'HIGH',1),
(1070,125,1,_utf8mb4'暂停程序，检查排水管、滤网和门盖是否到位。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1071,125,2,_utf8mb4'选择单脱水或快洗模式试运行，观察进水与排水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1072,125,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'进排水与甩干恢复正常即为成功；异响或反复报错报修。',_utf8mb4'HIGH',1),
(1073,126,1,_utf8mb4'暂停程序，检查排水管、滤网和门盖是否到位。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1074,126,2,_utf8mb4'选择单脱水或快洗模式试运行，观察进水与排水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1075,126,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'进排水与甩干恢复正常即为成功；异响或反复报错报修。',_utf8mb4'HIGH',1),
(1076,127,1,_utf8mb4'暂停程序，检查排水管、滤网和门盖是否到位。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1077,127,2,_utf8mb4'选择单脱水或快洗模式试运行，观察进水与排水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1078,127,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'进排水与甩干恢复正常即为成功；异响或反复报错报修。',_utf8mb4'HIGH',1),
(1079,128,1,_utf8mb4'暂停程序，检查排水管、滤网和门盖是否到位。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1080,128,2,_utf8mb4'选择单脱水或快洗模式试运行，观察进水与排水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1081,128,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'进排水与甩干恢复正常即为成功；异响或反复报错报修。',_utf8mb4'HIGH',1),
(1082,129,1,_utf8mb4'暂停程序，检查排水管、滤网和门盖是否到位。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1083,129,2,_utf8mb4'选择单脱水或快洗模式试运行，观察进水与排水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1084,129,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'进排水与甩干恢复正常即为成功；异响或反复报错报修。',_utf8mb4'HIGH',1),
(1085,130,1,_utf8mb4'暂停程序，检查排水管、滤网和门盖是否到位。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1086,130,2,_utf8mb4'选择单脱水或快洗模式试运行，观察进水与排水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1087,130,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'进排水与甩干恢复正常即为成功；异响或反复报错报修。',_utf8mb4'HIGH',1),
(1088,131,1,_utf8mb4'暂停程序，检查排水管、滤网和门盖是否到位。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1089,131,2,_utf8mb4'选择单脱水或快洗模式试运行，观察进水与排水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1090,131,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'进排水与甩干恢复正常即为成功；异响或反复报错报修。',_utf8mb4'HIGH',1),
(1091,132,1,_utf8mb4'重启光猫和路由器，检查网线、水晶头与指示灯。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1092,132,2,_utf8mb4'清缓存、重新认证、修改信道或更新固件后测试。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1093,132,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'网页能正常打开且不掉线即为成功；光猫红灯报修。',_utf8mb4'HIGH',1),
(1094,133,1,_utf8mb4'重启光猫和路由器，检查网线、水晶头与指示灯。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1095,133,2,_utf8mb4'清缓存、重新认证、修改信道或更新固件后测试。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1096,133,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'网页能正常打开且不掉线即为成功；光猫红灯报修。',_utf8mb4'HIGH',1),
(1097,134,1,_utf8mb4'重启光猫和路由器，检查网线、水晶头与指示灯。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1098,134,2,_utf8mb4'清缓存、重新认证、修改信道或更新固件后测试。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1099,134,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'网页能正常打开且不掉线即为成功；光猫红灯报修。',_utf8mb4'HIGH',1),
(1100,135,1,_utf8mb4'重启光猫和路由器，检查网线、水晶头与指示灯。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1101,135,2,_utf8mb4'清缓存、重新认证、修改信道或更新固件后测试。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1102,135,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'网页能正常打开且不掉线即为成功；光猫红灯报修。',_utf8mb4'HIGH',1),
(1103,136,1,_utf8mb4'重启光猫和路由器，检查网线、水晶头与指示灯。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1104,136,2,_utf8mb4'清缓存、重新认证、修改信道或更新固件后测试。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1105,136,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'网页能正常打开且不掉线即为成功；光猫红灯报修。',_utf8mb4'HIGH',1),
(1106,137,1,_utf8mb4'重启光猫和路由器，检查网线、水晶头与指示灯。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1107,137,2,_utf8mb4'清缓存、重新认证、修改信道或更新固件后测试。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1108,137,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'网页能正常打开且不掉线即为成功；光猫红灯报修。',_utf8mb4'HIGH',1),
(1109,138,1,_utf8mb4'重启光猫和路由器，检查网线、水晶头与指示灯。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1110,138,2,_utf8mb4'清缓存、重新认证、修改信道或更新固件后测试。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1111,138,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'网页能正常打开且不掉线即为成功；光猫红灯报修。',_utf8mb4'HIGH',1),
(1112,139,1,_utf8mb4'重启光猫和路由器，检查网线、水晶头与指示灯。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1113,139,2,_utf8mb4'清缓存、重新认证、修改信道或更新固件后测试。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1114,139,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'网页能正常打开且不掉线即为成功；光猫红灯报修。',_utf8mb4'HIGH',1),
(1115,140,1,_utf8mb4'重启光猫和路由器，检查网线、水晶头与指示灯。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1116,140,2,_utf8mb4'清缓存、重新认证、修改信道或更新固件后测试。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1117,140,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'网页能正常打开且不掉线即为成功；光猫红灯报修。',_utf8mb4'HIGH',1),
(1118,141,1,_utf8mb4'重启光猫和路由器，检查网线、水晶头与指示灯。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1119,141,2,_utf8mb4'清缓存、重新认证、修改信道或更新固件后测试。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1120,141,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'网页能正常打开且不掉线即为成功；光猫红灯报修。',_utf8mb4'HIGH',1),
(1121,142,1,_utf8mb4'先断开电器，查看空开、漏保是否跳闸并有焦味。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1122,142,2,_utf8mb4'复位空开后单独试机，检查插座插拔是否松动打火花。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1123,142,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'供电恢复且无发热打火即为成功；反复跳闸停用报修。',_utf8mb4'HIGH',1),
(1124,143,1,_utf8mb4'先断开电器，查看空开、漏保是否跳闸并有焦味。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1125,143,2,_utf8mb4'复位空开后单独试机，检查插座插拔是否松动打火花。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1126,143,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'供电恢复且无发热打火即为成功；反复跳闸停用报修。',_utf8mb4'HIGH',1),
(1127,144,1,_utf8mb4'先断开电器，查看空开、漏保是否跳闸并有焦味。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1128,144,2,_utf8mb4'复位空开后单独试机，检查插座插拔是否松动打火花。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1129,144,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'供电恢复且无发热打火即为成功；反复跳闸停用报修。',_utf8mb4'HIGH',1),
(1130,145,1,_utf8mb4'先断开电器，查看空开、漏保是否跳闸并有焦味。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1131,145,2,_utf8mb4'复位空开后单独试机，检查插座插拔是否松动打火花。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1132,145,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'供电恢复且无发热打火即为成功；反复跳闸停用报修。',_utf8mb4'HIGH',1),
(1133,146,1,_utf8mb4'先断开电器，查看空开、漏保是否跳闸并有焦味。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1134,146,2,_utf8mb4'复位空开后单独试机，检查插座插拔是否松动打火花。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1135,146,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'供电恢复且无发热打火即为成功；反复跳闸停用报修。',_utf8mb4'HIGH',1),
(1136,147,1,_utf8mb4'先断开电器，查看空开、漏保是否跳闸并有焦味。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1137,147,2,_utf8mb4'复位空开后单独试机，检查插座插拔是否松动打火花。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1138,147,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'供电恢复且无发热打火即为成功；反复跳闸停用报修。',_utf8mb4'HIGH',1),
(1139,148,1,_utf8mb4'先断开电器，查看空开、漏保是否跳闸并有焦味。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1140,148,2,_utf8mb4'复位空开后单独试机，检查插座插拔是否松动打火花。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1141,148,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'供电恢复且无发热打火即为成功；反复跳闸停用报修。',_utf8mb4'HIGH',1),
(1142,149,1,_utf8mb4'先断开电器，查看空开、漏保是否跳闸并有焦味。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1143,149,2,_utf8mb4'复位空开后单独试机，检查插座插拔是否松动打火花。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1144,149,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'供电恢复且无发热打火即为成功；反复跳闸停用报修。',_utf8mb4'HIGH',1),
(1145,150,1,_utf8mb4'先断开电器，查看空开、漏保是否跳闸并有焦味。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1146,150,2,_utf8mb4'复位空开后单独试机，检查插座插拔是否松动打火花。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1147,150,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'供电恢复且无发热打火即为成功；反复跳闸停用报修。',_utf8mb4'HIGH',1),
(1148,151,1,_utf8mb4'先断开电器，查看空开、漏保是否跳闸并有焦味。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1149,151,2,_utf8mb4'复位空开后单独试机，检查插座插拔是否松动打火花。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1150,151,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'供电恢复且无发热打火即为成功；反复跳闸停用报修。',_utf8mb4'HIGH',1),
(1151,152,1,_utf8mb4'关闭角阀，清理起泡器/滤网并检查软管是否弯折。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1152,152,2,_utf8mb4'全开角阀后放水观察，必要时用皮揣子疏通。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1153,152,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'水流恢复且无渗漏即为成功；持续堵塞或返水报修。',_utf8mb4'HIGH',1),
(1154,153,1,_utf8mb4'关闭角阀，清理起泡器/滤网并检查软管是否弯折。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1155,153,2,_utf8mb4'全开角阀后放水观察，必要时用皮揣子疏通。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1156,153,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'水流恢复且无渗漏即为成功；持续堵塞或返水报修。',_utf8mb4'HIGH',1),
(1157,154,1,_utf8mb4'关闭角阀，清理起泡器/滤网并检查软管是否弯折。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1158,154,2,_utf8mb4'全开角阀后放水观察，必要时用皮揣子疏通。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1159,154,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'水流恢复且无渗漏即为成功；持续堵塞或返水报修。',_utf8mb4'HIGH',1),
(1160,155,1,_utf8mb4'关闭角阀，清理起泡器/滤网并检查软管是否弯折。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1161,155,2,_utf8mb4'全开角阀后放水观察，必要时用皮揣子疏通。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1162,155,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'水流恢复且无渗漏即为成功；持续堵塞或返水报修。',_utf8mb4'HIGH',1),
(1163,156,1,_utf8mb4'关闭角阀，清理起泡器/滤网并检查软管是否弯折。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1164,156,2,_utf8mb4'全开角阀后放水观察，必要时用皮揣子疏通。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1165,156,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'水流恢复且无渗漏即为成功；持续堵塞或返水报修。',_utf8mb4'HIGH',1),
(1166,157,1,_utf8mb4'关闭角阀，清理起泡器/滤网并检查软管是否弯折。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1167,157,2,_utf8mb4'全开角阀后放水观察，必要时用皮揣子疏通。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1168,157,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'水流恢复且无渗漏即为成功；持续堵塞或返水报修。',_utf8mb4'HIGH',1),
(1169,158,1,_utf8mb4'关闭角阀，清理起泡器/滤网并检查软管是否弯折。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1170,158,2,_utf8mb4'全开角阀后放水观察，必要时用皮揣子疏通。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1171,158,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'水流恢复且无渗漏即为成功；持续堵塞或返水报修。',_utf8mb4'HIGH',1),
(1172,159,1,_utf8mb4'关闭角阀，清理起泡器/滤网并检查软管是否弯折。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1173,159,2,_utf8mb4'全开角阀后放水观察，必要时用皮揣子疏通。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1174,159,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'水流恢复且无渗漏即为成功；持续堵塞或返水报修。',_utf8mb4'HIGH',1),
(1175,160,1,_utf8mb4'关闭角阀，清理起泡器/滤网并检查软管是否弯折。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1176,160,2,_utf8mb4'全开角阀后放水观察，必要时用皮揣子疏通。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1177,160,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'水流恢复且无渗漏即为成功；持续堵塞或返水报修。',_utf8mb4'HIGH',1),
(1178,161,1,_utf8mb4'关闭角阀，清理起泡器/滤网并检查软管是否弯折。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1179,161,2,_utf8mb4'全开角阀后放水观察，必要时用皮揣子疏通。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1180,161,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'水流恢复且无渗漏即为成功；持续堵塞或返水报修。',_utf8mb4'HIGH',1),
(1181,162,1,_utf8mb4'检查合页、滑轨与螺丝，清理异物并拧紧松动处。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1182,162,2,_utf8mb4'滴少量润滑油后反复开合测试是否顺畅。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1183,162,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'开合顺畅、锁舌到位即为成功；结构开裂停用报修。',_utf8mb4'HIGH',1),
(1184,163,1,_utf8mb4'检查合页、滑轨与螺丝，清理异物并拧紧松动处。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1185,163,2,_utf8mb4'滴少量润滑油后反复开合测试是否顺畅。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1186,163,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'开合顺畅、锁舌到位即为成功；结构开裂停用报修。',_utf8mb4'HIGH',1),
(1187,164,1,_utf8mb4'检查合页、滑轨与螺丝，清理异物并拧紧松动处。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1188,164,2,_utf8mb4'滴少量润滑油后反复开合测试是否顺畅。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1189,164,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'开合顺畅、锁舌到位即为成功；结构开裂停用报修。',_utf8mb4'HIGH',1),
(1190,165,1,_utf8mb4'检查合页、滑轨与螺丝，清理异物并拧紧松动处。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1191,165,2,_utf8mb4'滴少量润滑油后反复开合测试是否顺畅。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1192,165,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'开合顺畅、锁舌到位即为成功；结构开裂停用报修。',_utf8mb4'HIGH',1),
(1193,166,1,_utf8mb4'检查合页、滑轨与螺丝，清理异物并拧紧松动处。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1194,166,2,_utf8mb4'滴少量润滑油后反复开合测试是否顺畅。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1195,166,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'开合顺畅、锁舌到位即为成功；结构开裂停用报修。',_utf8mb4'HIGH',1),
(1196,167,1,_utf8mb4'检查合页、滑轨与螺丝，清理异物并拧紧松动处。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1197,167,2,_utf8mb4'滴少量润滑油后反复开合测试是否顺畅。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1198,167,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'开合顺畅、锁舌到位即为成功；结构开裂停用报修。',_utf8mb4'HIGH',1),
(1199,168,1,_utf8mb4'检查合页、滑轨与螺丝，清理异物并拧紧松动处。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1200,168,2,_utf8mb4'滴少量润滑油后反复开合测试是否顺畅。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1201,168,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'开合顺畅、锁舌到位即为成功；结构开裂停用报修。',_utf8mb4'HIGH',1),
(1202,169,1,_utf8mb4'检查合页、滑轨与螺丝，清理异物并拧紧松动处。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1203,169,2,_utf8mb4'滴少量润滑油后反复开合测试是否顺畅。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1204,169,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'开合顺畅、锁舌到位即为成功；结构开裂停用报修。',_utf8mb4'HIGH',1),
(1205,170,1,_utf8mb4'检查合页、滑轨与螺丝，清理异物并拧紧松动处。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1206,170,2,_utf8mb4'滴少量润滑油后反复开合测试是否顺畅。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1207,170,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'开合顺畅、锁舌到位即为成功；结构开裂停用报修。',_utf8mb4'HIGH',1),
(1208,171,1,_utf8mb4'检查合页、滑轨与螺丝，清理异物并拧紧松动处。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1209,171,2,_utf8mb4'滴少量润滑油后反复开合测试是否顺畅。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1210,171,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'开合顺畅、锁舌到位即为成功；结构开裂停用报修。',_utf8mb4'HIGH',1),
(1211,172,1,_utf8mb4'打开水箱检查水位与按钮，清理排污口异物。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1212,172,2,_utf8mb4'用皮揣子疏通后试冲，检查地面有无渗水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1213,172,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'一次冲净且无渗水即为成功；持续堵塞或漏水报修。',_utf8mb4'HIGH',1),
(1214,173,1,_utf8mb4'打开水箱检查水位与按钮，清理排污口异物。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1215,173,2,_utf8mb4'用皮揣子疏通后试冲，检查地面有无渗水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1216,173,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'一次冲净且无渗水即为成功；持续堵塞或漏水报修。',_utf8mb4'HIGH',1),
(1217,174,1,_utf8mb4'打开水箱检查水位与按钮，清理排污口异物。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1218,174,2,_utf8mb4'用皮揣子疏通后试冲，检查地面有无渗水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1219,174,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'一次冲净且无渗水即为成功；持续堵塞或漏水报修。',_utf8mb4'HIGH',1),
(1220,175,1,_utf8mb4'打开水箱检查水位与按钮，清理排污口异物。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1221,175,2,_utf8mb4'用皮揣子疏通后试冲，检查地面有无渗水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1222,175,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'一次冲净且无渗水即为成功；持续堵塞或漏水报修。',_utf8mb4'HIGH',1),
(1223,176,1,_utf8mb4'打开水箱检查水位与按钮，清理排污口异物。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1224,176,2,_utf8mb4'用皮揣子疏通后试冲，检查地面有无渗水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1225,176,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'一次冲净且无渗水即为成功；持续堵塞或漏水报修。',_utf8mb4'HIGH',1),
(1226,177,1,_utf8mb4'打开水箱检查水位与按钮，清理排污口异物。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1227,177,2,_utf8mb4'用皮揣子疏通后试冲，检查地面有无渗水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1228,177,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'一次冲净且无渗水即为成功；持续堵塞或漏水报修。',_utf8mb4'HIGH',1),
(1229,178,1,_utf8mb4'打开水箱检查水位与按钮，清理排污口异物。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1230,178,2,_utf8mb4'用皮揣子疏通后试冲，检查地面有无渗水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1231,178,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'一次冲净且无渗水即为成功；持续堵塞或漏水报修。',_utf8mb4'HIGH',1),
(1232,179,1,_utf8mb4'打开水箱检查水位与按钮，清理排污口异物。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1233,179,2,_utf8mb4'用皮揣子疏通后试冲，检查地面有无渗水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1234,179,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'一次冲净且无渗水即为成功；持续堵塞或漏水报修。',_utf8mb4'HIGH',1),
(1235,180,1,_utf8mb4'打开水箱检查水位与按钮，清理排污口异物。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1236,180,2,_utf8mb4'用皮揣子疏通后试冲，检查地面有无渗水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1237,180,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'一次冲净且无渗水即为成功；持续堵塞或漏水报修。',_utf8mb4'HIGH',1),
(1238,181,1,_utf8mb4'打开水箱检查水位与按钮，清理排污口异物。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1239,181,2,_utf8mb4'用皮揣子疏通后试冲，检查地面有无渗水。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1240,181,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'一次冲净且无渗水即为成功；持续堵塞或漏水报修。',_utf8mb4'HIGH',1),
(1241,182,1,_utf8mb4'断电清理灰尘与异物，检查插头、滤网和转轴。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1242,182,2,_utf8mb4'通电试机并观察是否异味、异响或过热。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1243,182,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'功能恢复正常即为成功；有焦味或反复停转报修。',_utf8mb4'HIGH',1),
(1244,183,1,_utf8mb4'断电清理灰尘与异物，检查插头、滤网和转轴。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1245,183,2,_utf8mb4'通电试机并观察是否异味、异响或过热。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1246,183,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'功能恢复正常即为成功；有焦味或反复停转报修。',_utf8mb4'HIGH',1),
(1247,184,1,_utf8mb4'断电清理灰尘与异物，检查插头、滤网和转轴。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1248,184,2,_utf8mb4'通电试机并观察是否异味、异响或过热。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1249,184,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'功能恢复正常即为成功；有焦味或反复停转报修。',_utf8mb4'HIGH',1),
(1250,185,1,_utf8mb4'断电清理灰尘与异物，检查插头、滤网和转轴。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1251,185,2,_utf8mb4'通电试机并观察是否异味、异响或过热。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1252,185,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'功能恢复正常即为成功；有焦味或反复停转报修。',_utf8mb4'HIGH',1),
(1253,186,1,_utf8mb4'断电清理灰尘与异物，检查插头、滤网和转轴。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1254,186,2,_utf8mb4'通电试机并观察是否异味、异响或过热。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1255,186,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'功能恢复正常即为成功；有焦味或反复停转报修。',_utf8mb4'HIGH',1),
(1256,187,1,_utf8mb4'断电清理灰尘与异物，检查插头、滤网和转轴。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1257,187,2,_utf8mb4'通电试机并观察是否异味、异响或过热。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1258,187,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'功能恢复正常即为成功；有焦味或反复停转报修。',_utf8mb4'HIGH',1),
(1259,188,1,_utf8mb4'断电清理灰尘与异物，检查插头、滤网和转轴。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1260,188,2,_utf8mb4'通电试机并观察是否异味、异响或过热。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1261,188,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'功能恢复正常即为成功；有焦味或反复停转报修。',_utf8mb4'HIGH',1),
(1262,189,1,_utf8mb4'断电清理灰尘与异物，检查插头、滤网和转轴。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1263,189,2,_utf8mb4'通电试机并观察是否异味、异响或过热。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1264,189,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'功能恢复正常即为成功；有焦味或反复停转报修。',_utf8mb4'HIGH',1),
(1265,190,1,_utf8mb4'断电清理灰尘与异物，检查插头、滤网和转轴。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1266,190,2,_utf8mb4'通电试机并观察是否异味、异响或过热。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1267,190,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'功能恢复正常即为成功；有焦味或反复停转报修。',_utf8mb4'HIGH',1),
(1268,191,1,_utf8mb4'断电清理灰尘与异物，检查插头、滤网和转轴。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',1),
(1269,191,2,_utf8mb4'通电试机并观察是否异味、异响或过热。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1270,191,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'功能恢复正常即为成功；有焦味或反复停转报修。',_utf8mb4'HIGH',1),
(1271,192,1,_utf8mb4'先确认是否属于漏水、漏电、冒烟等紧急情况。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1272,192,2,_utf8mb4'整理楼栋、房间、照片和故障现象后提交或查询工单。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1273,192,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',_utf8mb4'HIGH',1),
(1274,193,1,_utf8mb4'先确认是否属于漏水、漏电、冒烟等紧急情况。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1275,193,2,_utf8mb4'整理楼栋、房间、照片和故障现象后提交或查询工单。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1276,193,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',_utf8mb4'HIGH',1),
(1277,194,1,_utf8mb4'先确认是否属于漏水、漏电、冒烟等紧急情况。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1278,194,2,_utf8mb4'整理楼栋、房间、照片和故障现象后提交或查询工单。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1279,194,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',_utf8mb4'HIGH',1),
(1280,195,1,_utf8mb4'先确认是否属于漏水、漏电、冒烟等紧急情况。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1281,195,2,_utf8mb4'整理楼栋、房间、照片和故障现象后提交或查询工单。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1282,195,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',_utf8mb4'HIGH',1),
(1283,196,1,_utf8mb4'先确认是否属于漏水、漏电、冒烟等紧急情况。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1284,196,2,_utf8mb4'整理楼栋、房间、照片和故障现象后提交或查询工单。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1285,196,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',_utf8mb4'HIGH',1),
(1286,197,1,_utf8mb4'先确认是否属于漏水、漏电、冒烟等紧急情况。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1287,197,2,_utf8mb4'整理楼栋、房间、照片和故障现象后提交或查询工单。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1288,197,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',_utf8mb4'HIGH',1),
(1289,198,1,_utf8mb4'先确认是否属于漏水、漏电、冒烟等紧急情况。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1290,198,2,_utf8mb4'整理楼栋、房间、照片和故障现象后提交或查询工单。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1291,198,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',_utf8mb4'HIGH',1),
(1292,199,1,_utf8mb4'先确认是否属于漏水、漏电、冒烟等紧急情况。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1293,199,2,_utf8mb4'整理楼栋、房间、照片和故障现象后提交或查询工单。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1294,199,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',_utf8mb4'HIGH',1),
(1295,200,1,_utf8mb4'先确认是否属于漏水、漏电、冒烟等紧急情况。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1296,200,2,_utf8mb4'整理楼栋、房间、照片和故障现象后提交或查询工单。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1297,200,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',_utf8mb4'HIGH',1),
(1298,201,1,_utf8mb4'先确认是否属于漏水、漏电、冒烟等紧急情况。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'HIGH',0),
(1299,201,2,_utf8mb4'整理楼栋、房间、照片和故障现象后提交或查询工单。',_utf8mb4'完成本步且无异常扩大即可继续下一步',_utf8mb4'LOW',0),
(1300,201,3,_utf8mb4'仍无法解决或出现安全异常时停止操作并报修',_utf8mb4'信息提交完整、能查到进度即为成功；紧急情况直接联系宿管。',_utf8mb4'HIGH',1)
;

-- 同步提示：SELECT COUNT(*) FROM knowledge_base WHERE review_status='APPROVED';
-- Chroma collection campus_knowledge 的 count 应与 APPROVED 数一致。

-- ============================================================
-- 对齐完成：APPROVED=200、knowledge_step=600；请同步 Chroma。
-- ============================================================
