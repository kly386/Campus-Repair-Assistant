-- =====================================================================
-- 校园快修：行为分析与推荐升级增量脚本
-- 前置：已执行 docs/sql/00-schema.sql、docs/sql/track-profile.sql、docs/sql/auth-rbac.sql
-- 作用：
--   1. 新增「行为分析」菜单与查询接口权限，数据全部来自旁路表 track_event / user_profile；
--   2. 不新增业务表、不修改历史数据；权限按 code 幂等 upsert，可重复执行；
--   3. 交互图与推荐打分在应用层聚合，无需额外建表。
-- =====================================================================
USE campus_repair;
SET NAMES utf8mb4;

SET @system_menu_id = (
    SELECT `id` FROM `permission` WHERE `code` = 'menu:system' LIMIT 1
);

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
VALUES
('menu:system:behavior', '行为分析', 'MENU', @system_menu_id, '/system/behavior', 'BehaviorAnalytics',
 '/api/admin/analytics/behavior', 'GET', 'DataAnalysis', 5)
ON DUPLICATE KEY UPDATE
`name` = VALUES(`name`), `type` = VALUES(`type`), `parent_id` = VALUES(`parent_id`),
`route_path` = VALUES(`route_path`), `component` = VALUES(`component`),
`api_path` = VALUES(`api_path`), `http_method` = VALUES(`http_method`),
`icon` = VALUES(`icon`), `sort_no` = VALUES(`sort_no`);

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
VALUES
('system:behavior:read', '行为分析查询', 'API', NULL, NULL, NULL,
 '/api/admin/analytics/behavior/**', NULL, NULL, 45)
ON DUPLICATE KEY UPDATE
`name` = VALUES(`name`), `type` = VALUES(`type`), `parent_id` = VALUES(`parent_id`),
`route_path` = VALUES(`route_path`), `component` = VALUES(`component`),
`api_path` = VALUES(`api_path`), `http_method` = VALUES(`http_method`),
`icon` = VALUES(`icon`), `sort_no` = VALUES(`sort_no`);

-- 授权：管理员可见行为分析与推荐统计
INSERT IGNORE INTO `role_permission` (`role_id`, `permission_id`)
SELECT r.id, p.id
FROM `role` r
JOIN `permission` p
  ON p.code IN ('menu:system:behavior', 'system:behavior:read')
WHERE r.code = 'ADMIN';

-- 校验输出
SELECT p.id, p.code, p.name, p.type, p.route_path, p.component, p.api_path
FROM `permission` p
WHERE p.code IN ('menu:system:behavior', 'system:behavior:read')
ORDER BY p.id;
