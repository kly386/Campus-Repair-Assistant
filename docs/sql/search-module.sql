-- =====================================================================
-- 校园快修：Elasticsearch 全站搜索模块权限增量脚本
-- 前置：已执行 docs/sql/auth-rbac.sql、docs/sql/auth-seed.sql
-- 作用：
--   1. 新增“全站搜索”菜单（menu:search），三种角色默认可见；
--   2. 新增“搜索运维”接口权限（search:manage），仅管理员默认拥有；
--   3. 修复历史版本写死 id=41 导致的 dispatch:auto 被覆盖问题；
--   4. 已存在的权限按 code 更新，重复执行安全。
-- =====================================================================
USE campus_repair;
SET NAMES utf8mb4;

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
VALUES
('menu:search', '全站搜索', 'MENU', NULL, '/search', 'Search', '/api/search', 'GET', 'Search', 5)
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

-- 不写死 id：早期脚本用 id=41，和 dispatch-patch.sql 的 dispatch:auto 冲突，
-- 会把自动派单权限覆盖成搜索运维。这里改为按唯一 code 幂等 upsert。
INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
VALUES
('search:manage', '搜索运维', 'API', NULL, NULL, NULL, '/api/search/admin/**', NULL, NULL, 41)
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

-- 修复历史版本：旧 search-module.sql 曾用 id=41 写入 search:manage，
-- 为主键冲突覆盖了 dispatch-patch.sql 的 dispatch:auto 名称与接口路径。
-- 这里按 code 幂等恢复原定义；未损坏的库执行后不会发生变化。
UPDATE `permission`
SET `name` = '自动派单',
    `type` = 'API',
    `parent_id` = 9,
    `route_path` = NULL,
    `component` = NULL,
    `api_path` = '/api/dispatch/**',
    `http_method` = 'POST',
    `icon` = 'MagicStick',
    `sort_no` = 61
WHERE `code` = 'dispatch:auto'
  AND `api_path` = '/api/search/admin/**';

-- 三种角色都能进入搜索页面并使用查询接口
INSERT IGNORE INTO `role_permission` (`role_id`, `permission_id`)
SELECT r.id, p.id
FROM `role` r
JOIN `permission` p ON p.code = 'menu:search'
WHERE r.code IN ('ADMIN', 'STUDENT', 'WORKER');

-- 只有管理员能重建索引、生成千万级压测数据、查看 CDC 状态
INSERT IGNORE INTO `role_permission` (`role_id`, `permission_id`)
SELECT r.id, p.id
FROM `role` r
JOIN `permission` p ON p.code = 'search:manage'
WHERE r.code = 'ADMIN';
