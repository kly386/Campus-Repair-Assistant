-- =====================================================================
-- 调度闭环补丁：人工干预派单 + 学生/师傅改约（开璐瑶 2026-12-13）
--
-- 背景：
--   1. 原 dispatch:* 权限只授予 ADMIN，学生端/师傅端调不到改约接口；
--   2. 缺少“人工指定师傅”权限，自动派单失败后没有管理员兜底入口。
--
-- 执行方式（主库执行一次，从库自动复制）：
--   docker cp docs/sql/manual-assign-reschedule-patch.sql mysql-master:/tmp/p.sql
--   docker exec -i mysql-master sh -c "mysql --default-character-set=utf8mb4 -uroot -p*** campus_repair < /tmp/p.sql"
--
-- 脚本可重复执行（INSERT ... SELECT + NOT EXISTS）。
-- =====================================================================
USE campus_repair;

-- ---------------------------------------------------------------------
-- 1. 新增“人工派单”接口权限（挂在 menu:repair 下，与 dispatch:auto 同级）
-- ---------------------------------------------------------------------
INSERT INTO `permission`
    (`code`, `name`, `type`, `parent_id`, `route_path`, `component`,
     `api_path`, `http_method`, `icon`, `sort_no`, `is_deleted`)
SELECT 'dispatch:assign', '人工派单', 'API', p.`id`, NULL, NULL,
       '/api/dispatch/**', 'POST', 'UserFilled', 64, 0
FROM `permission` p
WHERE p.`code` = 'menu:repair'
  AND NOT EXISTS (SELECT 1 FROM `permission` x WHERE x.`code` = 'dispatch:assign');

-- 兼容 menu:repair 不存在的老库：直接挂到根，至少接口权限能生效
INSERT INTO `permission`
    (`code`, `name`, `type`, `parent_id`, `route_path`, `component`,
     `api_path`, `http_method`, `icon`, `sort_no`, `is_deleted`)
SELECT 'dispatch:assign', '人工派单', 'API', NULL, NULL, NULL,
       '/api/dispatch/**', 'POST', 'UserFilled', 64, 0
WHERE NOT EXISTS (SELECT 1 FROM `permission` x WHERE x.`code` = 'dispatch:assign');

-- ---------------------------------------------------------------------
-- 2. ADMIN 授予人工派单权限
-- ---------------------------------------------------------------------
INSERT INTO `role_permission` (`role_id`, `permission_id`, `gmt_create`)
SELECT r.`id`, p.`id`, NOW()
FROM `role` r
JOIN `permission` p ON p.`code` = 'dispatch:assign'
WHERE r.`code` = 'ADMIN'
  AND NOT EXISTS (
      SELECT 1 FROM `role_permission` rp
      WHERE rp.`role_id` = r.`id` AND rp.`permission_id` = p.`id`
  );

-- ---------------------------------------------------------------------
-- 3. 学生 / 师傅授予改约权限
--    数据范围由 DispatchServiceImpl.requireRescheduleAccess 兜底：
--    学生只能改自己的工单，师傅只能改自己名下的工单，管理员不限。
-- ---------------------------------------------------------------------
INSERT INTO `role_permission` (`role_id`, `permission_id`, `gmt_create`)
SELECT r.`id`, p.`id`, NOW()
FROM `role` r
JOIN `permission` p ON p.`code` = 'dispatch:reschedule'
WHERE r.`code` IN ('STUDENT', 'WORKER')
  AND NOT EXISTS (
      SELECT 1 FROM `role_permission` rp
      WHERE rp.`role_id` = r.`id` AND rp.`permission_id` = p.`id`
  );

-- ---------------------------------------------------------------------
-- 4. 校验输出
-- ---------------------------------------------------------------------
SELECT p.`code`, GROUP_CONCAT(r.`code` ORDER BY r.`code`) AS roles
FROM `permission` p
LEFT JOIN `role_permission` rp ON rp.`permission_id` = p.`id`
LEFT JOIN `role` r ON r.`id` = rp.`role_id`
WHERE p.`code` IN ('dispatch:auto', 'dispatch:assign', 'dispatch:reschedule', 'dispatch:read')
GROUP BY p.`code`
ORDER BY p.`code`;
