-- =====================================================================
-- 服务评价中心 / 消息中心：菜单 + 角色授权（可重复执行）
-- 负责人：杨思彤（进度跟踪 + 评价体系 + 通知消息）
-- 前置：docs/sql/init.sql、auth-rbac.sql、auth-seed.sql、evaluation-patch.sql
-- 说明：本脚本只新增左侧导航菜单，不修改任何业务表结构。
--       前端组件已在 dynamicRoutes.js 注册为 Evaluations / Notifications。
-- =====================================================================
USE campus_repair;
SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. 服务评价中心（学生查看待评价/我的评价/我的知识贡献）
-- ---------------------------------------------------------------------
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

-- 服务评价主要面向学生；管理员也显式绑定，便于在导航中进入。
INSERT INTO `role_permission` (`role_id`, `permission_id`, `gmt_create`)
SELECT r.`id`, @eval_menu_id, NOW()
FROM `role` r
WHERE r.`is_deleted` = 0
  AND r.`code` IN ('STUDENT', 'ADMIN')
  AND NOT EXISTS (
      SELECT 1 FROM `role_permission` rp
      WHERE rp.`role_id` = r.`id` AND rp.`permission_id` = @eval_menu_id
  );

-- ---------------------------------------------------------------------
-- 2. 消息中心（所有角色都能查看自己的站内通知）
-- ---------------------------------------------------------------------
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

-- ---------------------------------------------------------------------
-- 3. 校验输出
-- ---------------------------------------------------------------------
SELECT p.`id`, p.`code`, p.`name`, p.`route_path`, p.`component`, p.`icon`
FROM `permission` p
WHERE p.`code` IN ('menu:evaluation', 'menu:notifications');

SELECT r.`code` AS role_code, p.`code` AS perm_code
FROM `role_permission` rp
JOIN `role` r ON r.`id` = rp.`role_id`
JOIN `permission` p ON p.`id` = rp.`permission_id`
WHERE p.`code` IN ('menu:evaluation', 'menu:notifications')
ORDER BY p.`code`, r.`code`;
