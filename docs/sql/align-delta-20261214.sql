-- ============================================================
-- 校园快修助手：增量补齐补丁（给已执行过旧版 install.sql 的机器）
--
-- 适用对象：
--   已经执行过旧版 docs/sql/install.sql 的机器。
--   本补丁不会清空或重写 knowledge_base / knowledge_history / knowledge_step。
--
-- 内容：
--   1) repair_order.contact_phone / backup_phone 联系方式字段（幂等）
--   2) error_log 异常日志表（幂等）
--   3) operation_log 操作日志表（幂等）
--   4) 审计中心 / 异常日志 / 操作日志 / 登录日志菜单与查询权限（幂等 upsert）
--
-- 用法（任选一种）：
--   mysql -uroot -p --default-character-set=utf8mb4 < docs/sql/align-delta-20261214.sql
--   docker cp docs/sql/align-delta-20261214.sql mysql-master:/tmp/align-delta.sql
--   docker exec -i mysql-master sh -lc 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" < /tmp/align-delta.sql'
--
-- 新机器：
--   先执行 docs/sql/install.sql，再执行本补丁。
-- ============================================================

USE campus_repair;
SET NAMES utf8mb4;

-- ------------------------------------------------------------
-- [1] repair_order 联系方式字段（幂等）
-- ------------------------------------------------------------

-- 代码实体 RepairOrder 已使用 contact_phone / backup_phone；
-- 旧库若只有 room 字段，会在定时任务查询时报 Unknown column。
SET @col_exists = (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'repair_order'
      AND COLUMN_NAME = 'contact_phone'
);
SET @ddl = IF(@col_exists = 0,
    'ALTER TABLE `repair_order` ADD COLUMN `contact_phone` VARCHAR(20) DEFAULT NULL COMMENT ''联系电话'' AFTER `room`',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @col_exists = (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'repair_order'
      AND COLUMN_NAME = 'backup_phone'
);
SET @ddl = IF(@col_exists = 0,
    'ALTER TABLE `repair_order` ADD COLUMN `backup_phone` VARCHAR(20) DEFAULT NULL COMMENT ''备用电话'' AFTER `contact_phone`',
    'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ------------------------------------------------------------
-- [2] error-log.sql（异常/错误日志表 + 菜单/权限）
-- ------------------------------------------------------------

-- ---------------------------------------------------------------------
-- 1. 错误日志表：只追加，不提供业务更新入口
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `error_log` (
    `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '日志ID',
    `trace_id`       VARCHAR(64)  NOT NULL COMMENT '链路追踪ID（响应头 X-Trace-Id）',
    `error_code`     VARCHAR(64)  DEFAULT NULL COMMENT '稳定业务错误码，如 INTERNAL_ERROR',
    `error_type`     VARCHAR(200) DEFAULT NULL COMMENT '异常类名',
    `message`        VARCHAR(1000) DEFAULT NULL COMMENT '异常/错误提示（已转中文）',
    `stack_trace`    TEXT         DEFAULT NULL COMMENT '异常堆栈（仅服务端 5xx 记录）',
    `request_method` VARCHAR(10)  DEFAULT NULL COMMENT '请求方法',
    `request_uri`    VARCHAR(500) DEFAULT NULL COMMENT '请求接口路径',
    `query_string`   VARCHAR(1000) DEFAULT NULL COMMENT '查询串（敏感字段已脱敏）',
    `request_params` TEXT         DEFAULT NULL COMMENT '请求参数（敏感字段已脱敏）',
    `user_id`        BIGINT UNSIGNED DEFAULT NULL COMMENT '当前登录用户ID（未登录为空）',
    `username`       VARCHAR(100) DEFAULT NULL COMMENT '当前登录账号',
    `ip`             VARCHAR(50)  DEFAULT NULL COMMENT '客户端IP',
    `user_agent`     VARCHAR(500) DEFAULT NULL COMMENT '客户端UA',
    `http_status`    INT          DEFAULT NULL COMMENT 'HTTP状态码',
    `source`         VARCHAR(50)  DEFAULT NULL COMMENT '来源：GLOBAL_EXCEPTION_HANDLER/AUTH_INTERCEPTOR',
    `duration_ms`    BIGINT       DEFAULT NULL COMMENT '请求耗时毫秒',
    `gmt_create`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
    PRIMARY KEY (`id`),
    KEY `idx_error_time` (`gmt_create`),
    KEY `idx_error_code_time` (`error_code`, `gmt_create`),
    KEY `idx_error_trace` (`trace_id`),
    KEY `idx_error_user_time` (`user_id`, `gmt_create`),
    KEY `idx_error_ip_time` (`ip`, `gmt_create`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统错误日志表';

-- ---------------------------------------------------------------------
-- 2. 权限：异常日志菜单 + 查询接口
--    不写死权限 id，避免和后续增量脚本的主键冲突。
-- ---------------------------------------------------------------------
SET @system_menu_id := (
    SELECT `id` FROM `permission` WHERE `code` = 'menu:system' LIMIT 1
);

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
VALUES
('menu:system:error', '异常日志', 'MENU', @system_menu_id, '/system/error-logs', 'ErrorLogs',
 '/api/admin/logs/errors', 'GET', 'Warning', 5)
ON DUPLICATE KEY UPDATE
`name` = VALUES(`name`),
`type` = VALUES(`type`),
`parent_id` = VALUES(`parent_id`),
`route_path` = VALUES(`route_path`),
`component` = VALUES(`component`),
`api_path` = VALUES(`api_path`),
`http_method` = VALUES(`http_method`),
`icon` = VALUES(`icon`),
`sort_no` = VALUES(`sort_no`);

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
VALUES
('system:error:read', '错误日志查询', 'API', NULL, NULL, NULL, '/api/admin/logs/errors/**', NULL, NULL, 42)
ON DUPLICATE KEY UPDATE
`name` = VALUES(`name`),
`type` = VALUES(`type`),
`parent_id` = VALUES(`parent_id`),
`route_path` = VALUES(`route_path`),
`component` = VALUES(`component`),
`api_path` = VALUES(`api_path`),
`http_method` = VALUES(`http_method`),
`icon` = VALUES(`icon`),
`sort_no` = VALUES(`sort_no`);

-- ---------------------------------------------------------------------
-- 3. 授权：管理员可见菜单并可查询日志
-- ---------------------------------------------------------------------
INSERT IGNORE INTO `role_permission` (`role_id`, `permission_id`)
SELECT r.id, p.id
FROM `role` r
JOIN `permission` p ON p.code IN ('menu:system:error', 'system:error:read')
WHERE r.code = 'ADMIN';

-- ------------------------------------------------------------
-- [3] log-audit.sql（操作日志表 + 审计中心权限）
-- ------------------------------------------------------------

-- ---------------------------------------------------------------------
-- 1. 操作日志表：一行一次接口调用，只追加不修改
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `operation_log` (
    `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '日志ID',
    `trace_id`       VARCHAR(64)  NOT NULL COMMENT '链路追踪ID',
    `user_id`        BIGINT UNSIGNED DEFAULT NULL COMMENT '操作人ID',
    `username`       VARCHAR(100) DEFAULT NULL COMMENT '操作人账号',
    `api_code`       VARCHAR(200) DEFAULT NULL COMMENT '接口码：权限标识或 Controller#method',
    `api_path`       VARCHAR(500) DEFAULT NULL COMMENT '接口路径（优先使用路由模板）',
    `http_method`    VARCHAR(10)  DEFAULT NULL COMMENT 'HTTP方法',
    `action`         VARCHAR(200) DEFAULT NULL COMMENT '行为描述，如“查询工单”“自动派单”',
    `resource_type`  VARCHAR(50)  DEFAULT NULL COMMENT '资源类别：ORDER/KNOWLEDGE/USER/...',
    `resource_id`    VARCHAR(100) DEFAULT NULL COMMENT '资源ID（路径变量）',
    `page_path`      VARCHAR(200) DEFAULT NULL COMMENT '前端页面路径（点击行为上下文）',
    `request_params` TEXT         DEFAULT NULL COMMENT '请求参数（敏感字段已脱敏）',
    `ip`             VARCHAR(50)  DEFAULT NULL COMMENT '客户端IP',
    `user_agent`     VARCHAR(500) DEFAULT NULL COMMENT '客户端UA',
    `duration_ms`    BIGINT       DEFAULT NULL COMMENT '接口耗时毫秒',
    `success`        TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否成功',
    `http_status`    INT          DEFAULT NULL COMMENT 'HTTP状态码',
    `error_code`     VARCHAR(64)  DEFAULT NULL COMMENT '失败时的业务错误码',
    `error_message`  VARCHAR(500) DEFAULT NULL COMMENT '失败原因（中文）',
    `gmt_create`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '调用时间',
    PRIMARY KEY (`id`),
    KEY `idx_op_time` (`gmt_create`),
    KEY `idx_op_user_time` (`user_id`, `gmt_create`),
    KEY `idx_op_ip_time` (`ip`, `gmt_create`),
    KEY `idx_op_api_time` (`api_code`, `gmt_create`),
    KEY `idx_op_success_time` (`success`, `gmt_create`),
    KEY `idx_op_resource` (`resource_type`, `resource_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接口操作日志表';

-- ---------------------------------------------------------------------
-- 2. 菜单与接口权限（父菜单统一挂到“系统管理”）
-- ---------------------------------------------------------------------
SET @system_menu_id := (
    SELECT `id` FROM `permission` WHERE `code` = 'menu:system' LIMIT 1
);

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
VALUES
('menu:system:audit', '审计中心', 'MENU', @system_menu_id, '/system/audit', 'AuditCenter',
 '/api/admin/logs', 'GET', 'DataAnalysis', 4)
ON DUPLICATE KEY UPDATE
`name` = VALUES(`name`), `type` = VALUES(`type`), `parent_id` = VALUES(`parent_id`),
`route_path` = VALUES(`route_path`), `component` = VALUES(`component`),
`api_path` = VALUES(`api_path`), `http_method` = VALUES(`http_method`),
`icon` = VALUES(`icon`), `sort_no` = VALUES(`sort_no`);

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
VALUES
('menu:system:operation', '操作日志', 'MENU', @system_menu_id, '/system/operation-logs', 'OperationLogs',
 '/api/admin/logs/operations', 'GET', 'Document', 6)
ON DUPLICATE KEY UPDATE
`name` = VALUES(`name`), `type` = VALUES(`type`), `parent_id` = VALUES(`parent_id`),
`route_path` = VALUES(`route_path`), `component` = VALUES(`component`),
`api_path` = VALUES(`api_path`), `http_method` = VALUES(`http_method`),
`icon` = VALUES(`icon`), `sort_no` = VALUES(`sort_no`);

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
VALUES
('menu:system:login', '登录日志', 'MENU', @system_menu_id, '/system/login-logs', 'LoginLogs',
 '/api/admin/logs/logins', 'GET', 'Key', 7)
ON DUPLICATE KEY UPDATE
`name` = VALUES(`name`), `type` = VALUES(`type`), `parent_id` = VALUES(`parent_id`),
`route_path` = VALUES(`route_path`), `component` = VALUES(`component`),
`api_path` = VALUES(`api_path`), `http_method` = VALUES(`http_method`),
`icon` = VALUES(`icon`), `sort_no` = VALUES(`sort_no`);

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
VALUES
('system:operation:read', '操作日志查询', 'API', NULL, NULL, NULL, '/api/admin/logs/operations/**', NULL, NULL, 43),
('system:login:read', '登录日志查询', 'API', NULL, NULL, NULL, '/api/admin/logs/logins/**', NULL, NULL, 44)
ON DUPLICATE KEY UPDATE
`name` = VALUES(`name`), `type` = VALUES(`type`), `parent_id` = VALUES(`parent_id`),
`route_path` = VALUES(`route_path`), `component` = VALUES(`component`),
`api_path` = VALUES(`api_path`), `http_method` = VALUES(`http_method`),
`icon` = VALUES(`icon`), `sort_no` = VALUES(`sort_no`);

-- ---------------------------------------------------------------------
-- 3. 授权：管理员可见审计中心与三类日志
-- ---------------------------------------------------------------------
INSERT IGNORE INTO `role_permission` (`role_id`, `permission_id`)
SELECT r.id, p.id
FROM `role` r
JOIN `permission` p
  ON p.code IN ('menu:system:audit', 'menu:system:operation', 'menu:system:login',
                'system:operation:read', 'system:login:read')
WHERE r.code = 'ADMIN';
