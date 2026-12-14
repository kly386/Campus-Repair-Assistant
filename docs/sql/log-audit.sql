-- =====================================================================
-- 校园快修：操作日志 / 登录日志查询 / 审计中心增量脚本
-- 前置：已执行 docs/sql/00-schema.sql、docs/sql/auth-rbac.sql、docs/sql/auth-seed.sql
-- 作用：
--   1. 新增 operation_log 表，记录每次接口调用（接口码、traceId、资源、耗时、结果）；
--   2. 新增审计中心、操作日志、登录日志菜单及查询接口权限；
--   3. 登录日志复用已有 login_record 表，不重复建表、不修改历史数据；
--   4. 权限按 code 幂等 upsert，重复执行安全。
-- =====================================================================
USE campus_repair;
SET NAMES utf8mb4;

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
