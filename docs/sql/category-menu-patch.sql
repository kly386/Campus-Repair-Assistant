-- =====================================================================
-- 故障类别管理：菜单与接口权限补丁（钟心茹 2026-12-01）
-- 可重复执行；本地用小皮 MySQL 直接 source 即可。
-- 前置：auth-rbac.sql / auth-seed.sql 已执行（permission 表存在，ADMIN 已有 *:*）。
-- 作用：给「系统管理」加一个「故障类别」菜单，并注册 4 个接口权限，
--       授权给 ADMIN（admin 的 *:* 也会自动补齐，这里显式写一遍保证角色权限表完整）。
-- =====================================================================
USE campus_repair;

-- 1. 菜单：系统管理 → 故障类别（挂在 menu:system 下，component=Category 对应前端 dynamicRoutes）
INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
SELECT s.code, s.name, 'MENU', 6, s.route, s.component, NULL, NULL, s.icon, s.sort
FROM (
    SELECT 'menu:system:category' AS code, '故障类别' AS name,
           '/system/categories' AS route, 'Category' AS component,
           'Collection' AS icon, 3 AS sort
) s
WHERE NOT EXISTS (SELECT 1 FROM `permission` p WHERE p.`code` = s.code);

-- 2. 接口权限（与后端 @RequirePermission 一一对应）
INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
SELECT s.code, s.name, 'API', NULL, NULL, NULL, s.api, s.method, NULL, s.sort
FROM (
    SELECT 'system:category:read'   AS code, '查看故障类别' AS name,
           '/api/categories' AS api, 'GET' AS method, 50 AS sort UNION ALL
    SELECT 'system:category:create', '新增故障类别', '/api/categories',   'POST',   51 UNION ALL
    SELECT 'system:category:update', '修改故障类别', '/api/categories/*', 'PUT',    52 UNION ALL
    SELECT 'system:category:delete', '删除故障类别', '/api/categories/*', 'DELETE', 53
) s
WHERE NOT EXISTS (SELECT 1 FROM `permission` p WHERE p.`code` = s.code);

-- 3. 授权给 ADMIN
INSERT INTO `role_permission` (`role_id`, `permission_id`)
SELECT r.`id`, p.`id`
FROM `role` r, `permission` p
WHERE r.`code` = 'ADMIN'
  AND p.`is_deleted` = 0
  AND (p.`code` = 'menu:system:category' OR p.`code` LIKE 'system:category:%')
  AND NOT EXISTS (
      SELECT 1 FROM `role_permission` rp
      WHERE rp.`role_id` = r.`id` AND rp.`permission_id` = p.`id`
  );
