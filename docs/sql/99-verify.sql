-- =====================================================================
-- 校园快修服务助手 · 安装结果自检
-- 用途：执行完 00 / 01 / 03 / 02 后运行，快速确认关键数据是否齐全。
-- 用法：mysql --default-character-set=utf8mb4 -uroot -p < docs/sql/99-verify.sql
-- 说明：cnt 为当前值，expect 为全新库执行完整安装后的预期值；
--       旧库或只想跑部分模块时，个别 cnt 与 expect 不同是正常的。
-- =====================================================================

USE `campus_repair`;
SET NAMES utf8mb4;

SELECT 'tables' AS item, COUNT(*) AS cnt, '29' AS expect
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE'
UNION ALL
SELECT 'permissions', COUNT(*), '43' FROM `permission` WHERE `is_deleted` = 0
UNION ALL
SELECT 'role:ADMIN', COUNT(*), '33'
FROM `role_permission` rp JOIN `role` r ON r.`id` = rp.`role_id` WHERE r.`code` = 'ADMIN'
UNION ALL
SELECT 'role:STUDENT', COUNT(*), '13'
FROM `role_permission` rp JOIN `role` r ON r.`id` = rp.`role_id` WHERE r.`code` = 'STUDENT'
UNION ALL
SELECT 'role:WORKER', COUNT(*), '12'
FROM `role_permission` rp JOIN `role` r ON r.`id` = rp.`role_id` WHERE r.`code` = 'WORKER'
UNION ALL
SELECT 'categories', COUNT(*), '5' FROM `repair_category` WHERE `is_deleted` = 0
UNION ALL
SELECT 'system_config', COUNT(*), '4' FROM `system_config`
UNION ALL
SELECT 'login_accounts', COUNT(*), '3' FROM `user`
WHERE `username` IN ('admin', 'student', 'worker') AND `is_deleted` = 0
UNION ALL
SELECT 'knowledge:APPROVED', COUNT(*), '100' FROM `knowledge_base`
WHERE `review_status` = 'APPROVED' AND `is_deleted` = 0
UNION ALL
SELECT 'demo_orders', COUNT(*), '18' FROM `repair_order`
WHERE `idempotency_key` LIKE 'demo-idem-%' AND `is_deleted` = 0
UNION ALL
SELECT 'demo_evaluations', COUNT(*), '10' FROM `order_evaluation` oe
JOIN `repair_order` ro ON ro.`id` = oe.`order_id`
WHERE ro.`idempotency_key` LIKE 'demo-idem-%'
UNION ALL
SELECT 'demo_schedules', COUNT(*), '18' FROM `worker_schedule` WHERE `work_date` >= CURDATE()
UNION ALL
SELECT 'demo_specialties', COUNT(*), '6' FROM `worker_specialty`
UNION ALL
SELECT 'order_status_log.request_key', COUNT(*), '1'
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'order_status_log' AND COLUMN_NAME = 'request_key';
