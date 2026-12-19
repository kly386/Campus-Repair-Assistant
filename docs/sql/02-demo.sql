-- =====================================================================
-- 校园快修服务助手 · 演示数据（整合版）
-- 数据库：MySQL 8.x
-- 前置：docs/sql/00-schema.sql、docs/sql/01-base.sql
-- 内容：
--   1. 演示用户：2 个师傅 + 3 个学生（密码 student123 / worker123，BCrypt）
--   2. 18 条演示工单（覆盖 COMPLETED / ON_THE_WAY / PROCESSING / ASSIGNED /
--      SUBMITTED / PENDING_ACCEPT / CANCELLED 等状态，日期围绕当前日期）
--   3. 10 条演示评价（仅针对本脚本的演示工单）
--   4. 3 位师傅未来 3 天排班
--   5. 3 位师傅的专长
-- 特点：可重复执行；用户/工单/评价按唯一键去重，排班/专长按业务键判重。
--       所有关联均按 username / 类别名动态取 id，不依赖自增 id。
-- 用法：mysql --default-character-set=utf8mb4 -uroot -p < docs/sql/02-demo.sql
-- 注意：仅用于开发、演示和联调环境，请勿在生产库执行。
-- =====================================================================

USE `campus_repair`;
SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. 演示用户（重复执行时修正密码与资料，保证能登录）
--    demo_worker1 / demo_worker2：worker123
--    demo_stu1 / demo_stu2 / demo_stu3：student123
-- ---------------------------------------------------------------------
INSERT INTO `user`
(`username`, `password`, `real_name`, `role`, `phone`, `building`, `room`, `status`, `is_deleted`) VALUES
('demo_worker1', '$2a$10$veCFNGbcMkS.9d9.YKq1BOIpsljjTuHrYVfAyK0G1ux/bhRZ6GYta', '张师傅', 'WORKER',  '13900000001', NULL,           NULL,  'ACTIVE', 0),
('demo_worker2', '$2a$10$veCFNGbcMkS.9d9.YKq1BOIpsljjTuHrYVfAyK0G1ux/bhRZ6GYta', '李师傅', 'WORKER',  '13900000002', NULL,           NULL,  'ACTIVE', 0),
('demo_stu1',    '$2a$10$ZA/dF/1ImxbMwWzYDWgpPe1sPIAcrSGP5oyNJyqYzwpiOkHVgtiXe', '王小明', 'STUDENT', '13900000011', '紫荆1号楼',    '201', 'ACTIVE', 0),
('demo_stu2',    '$2a$10$ZA/dF/1ImxbMwWzYDWgpPe1sPIAcrSGP5oyNJyqYzwpiOkHVgtiXe', '赵小华', 'STUDENT', '13900000012', '紫荆2号楼',    '305', 'ACTIVE', 0),
('demo_stu3',    '$2a$10$ZA/dF/1ImxbMwWzYDWgpPe1sPIAcrSGP5oyNJyqYzwpiOkHVgtiXe', '陈小强', 'STUDENT', '13900000013', '桃李园A栋',    '502', 'ACTIVE', 0)
ON DUPLICATE KEY UPDATE
`password`   = VALUES(`password`),
`real_name`  = VALUES(`real_name`),
`role`       = VALUES(`role`),
`phone`      = VALUES(`phone`),
`building`   = VALUES(`building`),
`room`       = VALUES(`room`),
`status`     = 'ACTIVE',
`is_deleted` = 0;

-- 动态取得实际用户 ID，不依赖固定自增 ID
SET @demo_worker1 = (SELECT `id` FROM `user` WHERE `username` = 'demo_worker1' LIMIT 1);
SET @demo_worker2 = (SELECT `id` FROM `user` WHERE `username` = 'demo_worker2' LIMIT 1);
SET @demo_stu1    = (SELECT `id` FROM `user` WHERE `username` = 'demo_stu1'    LIMIT 1);
SET @demo_stu2    = (SELECT `id` FROM `user` WHERE `username` = 'demo_stu2'    LIMIT 1);
SET @demo_stu3    = (SELECT `id` FROM `user` WHERE `username` = 'demo_stu3'    LIMIT 1);

-- 补齐演示用户的 RBAC 角色关联（缺失会导致登录后 403）
INSERT IGNORE INTO `user_role` (`user_id`, `role_id`)
SELECT u.`id`, r.`id`
FROM `user` u
JOIN `role` r ON r.`code` = u.`role`
WHERE u.`username` IN ('demo_worker1', 'demo_worker2', 'demo_stu1', 'demo_stu2', 'demo_stu3')
  AND u.`is_deleted` = 0;

-- ---------------------------------------------------------------------
-- 2. 演示工单（18 条，日期围绕当前日期，保证近 14 天趋势图有数据）
--    按 order_no / idempotency_key 唯一键去重，重复执行不会新增。
-- ---------------------------------------------------------------------
INSERT IGNORE INTO `repair_order`
(`order_no`, `idempotency_key`, `title`, `description`, `category_id`, `emergency_level`, `student_id`, `building`, `room`, `appointment_time`, `worker_id`, `status`, `result`, `assign_score`, `assign_reason`, `version`, `is_deleted`, `gmt_create`, `finish_time`) VALUES
('RO20261101001', 'demo-idem-001', '水龙头漏水',       '洗手台水龙头关不严，持续滴水',   1, 'MEDIUM', @demo_stu1, '紫荆1号楼', '201', DATE_SUB(NOW(), INTERVAL 13 DAY) + INTERVAL 10 HOUR, @demo_worker1, 'COMPLETED',     '已更换阀芯，测试正常', 88.50, '专长匹配', 1, 0, DATE_SUB(NOW(), INTERVAL 13 DAY), DATE_SUB(NOW(), INTERVAL 13 DAY) + INTERVAL 8 HOUR),
('RO20261102001', 'demo-idem-002', '台灯不亮',         '台灯通电后不亮，怀疑灯管老化',   1, 'LOW',    @demo_stu2, '紫荆2号楼', '305', DATE_SUB(NOW(), INTERVAL 12 DAY) + INTERVAL 14 HOUR, @demo_worker1, 'COMPLETED',     '更换灯管后恢复',       76.00, '负载均衡', 1, 0, DATE_SUB(NOW(), INTERVAL 12 DAY), DATE_SUB(NOW(), INTERVAL 12 DAY) + INTERVAL 3 HOUR),
('RO20261103001', 'demo-idem-003', '网络时断时续',     '宿舍 WiFi 频繁掉线',             2, 'HIGH',   @demo_stu3, '桃李园A栋', '502', DATE_SUB(NOW(), INTERVAL 11 DAY) + INTERVAL 9 HOUR,  @demo_worker2, 'COMPLETED',     '端口重置后稳定',       92.25, '专长匹配', 1, 0, DATE_SUB(NOW(), INTERVAL 11 DAY), DATE_SUB(NOW(), INTERVAL 11 DAY) + INTERVAL 2 HOUR),
('RO20261104001', 'demo-idem-004', '衣柜门脱落',       '柜门铰链断裂',                   3, 'LOW',    @demo_stu1, '紫荆1号楼', '201', DATE_SUB(NOW(), INTERVAL 10 DAY) + INTERVAL 15 HOUR, @demo_worker2, 'COMPLETED',     '已更换铰链',           81.75, '负载均衡', 1, 0, DATE_SUB(NOW(), INTERVAL 10 DAY), DATE_SUB(NOW(), INTERVAL 10 DAY) + INTERVAL 5 HOUR),
('RO20261105001', 'demo-idem-005', '马桶堵塞',         '冲水不畅，疑似异物堵塞',         1, 'HIGH',   @demo_stu2, '紫荆2号楼', '305', DATE_SUB(NOW(), INTERVAL 9 DAY)  + INTERVAL 8 HOUR,  @demo_worker1, 'COMPLETED',     '疏通完毕',             90.00, '专长匹配', 1, 0, DATE_SUB(NOW(), INTERVAL 9 DAY),  DATE_SUB(NOW(), INTERVAL 9 DAY)  + INTERVAL 4 HOUR),
('RO20261106001', 'demo-idem-006', '插座无电',         '墙面插座无电，跳闸后未恢复',     1, 'MEDIUM', @demo_stu3, '桃李园A栋', '502', DATE_SUB(NOW(), INTERVAL 8 DAY)  + INTERVAL 11 HOUR, @demo_worker1, 'COMPLETED',     '复位空开并检查线路',   85.00, '专长匹配', 1, 0, DATE_SUB(NOW(), INTERVAL 8 DAY),  DATE_SUB(NOW(), INTERVAL 8 DAY)  + INTERVAL 6 HOUR),
('RO20261107001', 'demo-idem-007', '窗户合页松动',     '窗户开关困难',                   3, 'LOW',    @demo_stu1, '紫荆1号楼', '201', DATE_SUB(NOW(), INTERVAL 7 DAY)  + INTERVAL 16 HOUR, @demo_worker2, 'COMPLETED',     '紧固合页螺丝',         72.00, '负载均衡', 1, 0, DATE_SUB(NOW(), INTERVAL 7 DAY),  DATE_SUB(NOW(), INTERVAL 7 DAY)  + INTERVAL 2 HOUR),
('RO20261108001', 'demo-idem-008', '门禁卡失效',       '宿舍门禁刷卡无反应',             2, 'MEDIUM', @demo_stu2, '紫荆2号楼', '305', DATE_SUB(NOW(), INTERVAL 6 DAY)  + INTERVAL 10 HOUR, @demo_worker2, 'COMPLETED',     '重新授权成功',         78.50, '专长匹配', 1, 0, DATE_SUB(NOW(), INTERVAL 6 DAY),  DATE_SUB(NOW(), INTERVAL 6 DAY)  + INTERVAL 1 HOUR),
('RO20261109001', 'demo-idem-009', '热水器不加热',     '洗澡水温度上不来',               1, 'HIGH',   @demo_stu3, '桃李园A栋', '502', DATE_SUB(NOW(), INTERVAL 5 DAY)  + INTERVAL 19 HOUR, @demo_worker1, 'COMPLETED',     '更换加热棒',           95.00, '专长匹配', 1, 0, DATE_SUB(NOW(), INTERVAL 5 DAY),  DATE_SUB(NOW(), INTERVAL 5 DAY)  + INTERVAL 9 HOUR),
('RO20261110001', 'demo-idem-010', '书桌抽屉卡死',     '抽屉变形推不进去',               3, 'LOW',    @demo_stu1, '紫荆1号楼', '201', DATE_SUB(NOW(), INTERVAL 4 DAY)  + INTERVAL 13 HOUR, @demo_worker2, 'COMPLETED',     '校正滑轨',             69.75, '负载均衡', 1, 0, DATE_SUB(NOW(), INTERVAL 4 DAY),  DATE_SUB(NOW(), INTERVAL 4 DAY)  + INTERVAL 3 HOUR),
('RO20261111001', 'demo-idem-011', '走廊灯管闪烁',     '走廊顶灯频繁闪烁',               1, 'MEDIUM', @demo_stu2, '紫荆2号楼', '305', DATE_SUB(NOW(), INTERVAL 3 DAY)  + INTERVAL 9 HOUR,  @demo_worker1, 'ON_THE_WAY',    NULL,                   83.00, '专长匹配', 1, 0, DATE_SUB(NOW(), INTERVAL 3 DAY),  NULL),
('RO20261112001', 'demo-idem-012', '路由器频繁重启',   '设备每 10 分钟重启一次',         2, 'HIGH',   @demo_stu3, '桃李园A栋', '502', DATE_SUB(NOW(), INTERVAL 2 DAY)  + INTERVAL 14 HOUR, @demo_worker2, 'PROCESSING',    NULL,                   91.00, '专长匹配', 2, 0, DATE_SUB(NOW(), INTERVAL 2 DAY),  NULL),
('RO20261113001', 'demo-idem-013', '床架螺丝松动',     '上下铺床架晃动',                 3, 'MEDIUM', @demo_stu1, '紫荆1号楼', '201', DATE_SUB(NOW(), INTERVAL 1 DAY)  + INTERVAL 15 HOUR, @demo_worker2, 'ASSIGNED',      NULL,                   80.25, '负载均衡', 1, 0, DATE_SUB(NOW(), INTERVAL 1 DAY),  NULL),
('RO20261114001', 'demo-idem-014', '空调不制冷',       '制冷效果明显变差',               1, 'HIGH',   @demo_stu2, '紫荆2号楼', '305', NOW() + INTERVAL 1 DAY,                           @demo_worker1, 'SUBMITTED',     NULL,                   NULL,  NULL,       0, 0, DATE_SUB(NOW(), INTERVAL 12 HOUR), NULL),
('RO20261115001', 'demo-idem-015', '洗手池下水慢',     '排水缓慢易积水',                 1, 'LOW',    @demo_stu3, '桃李园A栋', '502', NOW() + INTERVAL 2 DAY,                           @demo_worker1, 'SUBMITTED',     NULL,                   NULL,  NULL,       0, 0, DATE_SUB(NOW(), INTERVAL 8 HOUR),  NULL),
('RO20261116001', 'demo-idem-016', '衣柜锁扣损坏',     '无法上锁',                       3, 'LOW',    @demo_stu1, '紫荆1号楼', '201', NOW() + INTERVAL 2 DAY,                           @demo_worker2, 'PENDING_ACCEPT', '已维修待验收',         74.50, '负载均衡', 1, 0, DATE_SUB(NOW(), INTERVAL 6 HOUR),  NULL),
('RO20261117001', 'demo-idem-017', '宿舍门异响',       '开关门有金属摩擦声',             3, 'MEDIUM', @demo_stu2, '紫荆2号楼', '305', NOW() + INTERVAL 1 DAY,                           @demo_worker1, 'CANCELLED',     NULL,                   NULL,  NULL,       0, 0, DATE_SUB(NOW(), INTERVAL 10 HOUR), NULL),
('RO20261118001', 'demo-idem-018', '网速极慢',         '下载速度只有 100KB/s',           2, 'MEDIUM', @demo_stu3, '桃李园A栋', '502', NOW() + INTERVAL 3 DAY,                           @demo_worker2, 'SUBMITTED',     NULL,                   NULL,  NULL,       0, 0, NOW() - INTERVAL 3 HOUR,           NULL);

-- ---------------------------------------------------------------------
-- 3. 演示评价（仅针对本脚本的演示工单，避免误伤真实数据）
-- ---------------------------------------------------------------------
INSERT IGNORE INTO `order_evaluation` (`order_id`, `student_id`, `worker_id`, `score`, `comment`)
SELECT `id`, `student_id`, `worker_id`, 3 + (`id` MOD 3), '演示评价数据'
FROM `repair_order`
WHERE `status` = 'COMPLETED'
  AND `is_deleted` = 0
  AND `idempotency_key` LIKE 'demo-idem-%';

-- ---------------------------------------------------------------------
-- 4. 演示排班：3 位师傅 × 未来 3 天 × 上午/下午 = 18 条
--    按 username 取 id，避免全新库中自增 id 错位。
-- ---------------------------------------------------------------------
INSERT INTO `worker_schedule`
(`worker_id`, `work_date`, `time_slot`, `area`, `status`, `max_orders`, `cur_orders`)
SELECT w.`id`, CURDATE() + INTERVAL s.`day` DAY, s.`slot`, s.`area`, 'FREE', 3, 0
FROM (
    SELECT `id` FROM `user`
    WHERE `username` IN ('worker', 'demo_worker1', 'demo_worker2')
      AND `role` = 'WORKER' AND `is_deleted` = 0
) w
JOIN (
    SELECT 1 AS `day`, 'MORNING'   AS `slot`, '紫荆1栋、紫荆2栋' AS `area` UNION ALL
    SELECT 1, 'AFTERNOON', '紫荆3栋、紫荆4栋' UNION ALL
    SELECT 2, 'MORNING',   '紫荆5栋、紫荆6栋' UNION ALL
    SELECT 2, 'AFTERNOON', '紫荆1栋、紫荆2栋' UNION ALL
    SELECT 3, 'MORNING',   '紫荆3栋、紫荆4栋' UNION ALL
    SELECT 3, 'AFTERNOON', '紫荆5栋、紫荆6栋'
) s
WHERE NOT EXISTS (
    SELECT 1 FROM `worker_schedule` ws
    WHERE ws.`worker_id` = w.`id`
      AND ws.`work_date` = CURDATE() + INTERVAL s.`day` DAY
      AND ws.`time_slot` = s.`slot`
);

-- ---------------------------------------------------------------------
-- 5. 演示专长（按 username + 类别名关联，避免依赖类别 id）
--    worker       王师傅：水电、网络
--    demo_worker1 张师傅：门窗家具、宿舍电器
--    demo_worker2 李师傅：报修咨询、水电
-- ---------------------------------------------------------------------
INSERT IGNORE INTO `worker_specialty` (`worker_id`, `category_id`)
SELECT u.`id`, c.`id`
FROM (
    SELECT 'worker'       AS `username`, '水电维修' AS `category` UNION ALL
    SELECT 'worker',       '网络故障' UNION ALL
    SELECT 'demo_worker1', '门窗家具' UNION ALL
    SELECT 'demo_worker1', '宿舍电器' UNION ALL
    SELECT 'demo_worker2', '报修咨询' UNION ALL
    SELECT 'demo_worker2', '水电维修'
) m
JOIN `user` u ON u.`username` = m.`username` AND u.`is_deleted` = 0
JOIN `repair_category` c ON c.`name` = m.`category` AND c.`is_deleted` = 0;

-- ---------------------------------------------------------------------
-- 6. 校验输出
-- ---------------------------------------------------------------------
SELECT 'demo_users'      AS item, COUNT(*) AS cnt FROM `user`
    WHERE `username` IN ('demo_worker1','demo_worker2','demo_stu1','demo_stu2','demo_stu3') AND `is_deleted` = 0
UNION ALL SELECT 'demo_orders', COUNT(*) FROM `repair_order`
    WHERE `idempotency_key` LIKE 'demo-idem-%' AND `is_deleted` = 0
UNION ALL SELECT 'demo_evaluations', COUNT(*) FROM `order_evaluation` oe
    JOIN `repair_order` ro ON ro.`id` = oe.`order_id`
    WHERE ro.`idempotency_key` LIKE 'demo-idem-%'
UNION ALL SELECT 'demo_schedules', COUNT(*) FROM `worker_schedule`
    WHERE `work_date` >= CURDATE()
UNION ALL SELECT 'demo_specialties', COUNT(*) FROM `worker_specialty`;
