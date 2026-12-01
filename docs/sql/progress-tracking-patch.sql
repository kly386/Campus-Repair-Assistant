-- =====================================================================
-- 进度跟踪模块增量脚本（可重复执行）
-- 前置：docs/sql/init.sql、auth-rbac.sql、auth-seed.sql
-- 内容：状态日志幂等键、order:progress 权限、学生/师傅角色授权
-- 说明：init.sql 已内置 request_key 与唯一键，本脚本只对旧库补齐，重复执行安全。
-- =====================================================================
USE campus_repair;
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
