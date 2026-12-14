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

CREATE DATABASE IF NOT EXISTS `campus_repair`
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE `campus_repair`;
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
