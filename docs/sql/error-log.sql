-- =====================================================================
-- 校园快修：统一异常 / 错误日志模块增量脚本
-- 前置：已执行 docs/sql/00-schema.sql、docs/sql/auth-rbac.sql、docs/sql/auth-seed.sql
-- 作用：
--   1. 新增 error_log 表，保存系统内部异常、堆栈、接口、用户与 traceId；
--   2. 新增“异常日志”菜单（menu:system:error）与查询接口权限（system:error:read）；
--   3. 权限按 code 幂等 upsert，重复执行安全，不修改任何业务表数据。
-- =====================================================================
USE campus_repair;
SET NAMES utf8mb4;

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
