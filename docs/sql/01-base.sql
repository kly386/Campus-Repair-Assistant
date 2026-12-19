-- =====================================================================
-- 校园快修服务助手 · 基础数据（整合版）
-- 数据库：MySQL 8.x
-- 前置：docs/sql/00-schema.sql（表结构已创建）
-- 内容：
--   1. RBAC 三个内置角色（ADMIN / STUDENT / WORKER）
--   2. 43 条菜单 / 接口 / 按钮权限，以及角色授权
--   3. 三个可登录的演示账号（BCrypt）
--   4. 5 条故障类别
--   5. 4 条系统配置默认值
-- 特点：全部按业务唯一键（code / username / config_key / name）幂等写入，
--       重复执行不会产生重复数据，也不会覆盖已有 id。
-- 用法（任选其一）：
--   1) 本地 3306：mysql --default-character-set=utf8mb4 -uroot -p < docs/sql/01-base.sql
--   2) 集群主库 13306：
--      docker cp docs/sql/01-base.sql mysql-master:/tmp/base.sql
--      docker exec mysql-master sh -c "mysql --default-character-set=utf8mb4 -uroot -p<密码> < /tmp/base.sql"
-- 注意：脚本内含 USE campus_repair，请确保目标库名一致。
-- =====================================================================

USE `campus_repair`;
SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. 内置角色
--    不写死 id，后续授权全部按 code 反查，兼容已有数据。
-- ---------------------------------------------------------------------
INSERT INTO `role` (`code`, `name`, `description`) VALUES
('ADMIN',   '系统管理员', '拥有全部菜单与接口权限'),
('STUDENT', '学生',       '报修、进度查看、评价'),
('WORKER',  '维修师傅',   '接单、处理、提交维修结果')
ON DUPLICATE KEY UPDATE
`name` = VALUES(`name`),
`description` = VALUES(`description`),
`is_deleted` = 0;

SET @role_admin   = (SELECT `id` FROM `role` WHERE `code` = 'ADMIN'   LIMIT 1);
SET @role_student = (SELECT `id` FROM `role` WHERE `code` = 'STUDENT' LIMIT 1);
SET @role_worker  = (SELECT `id` FROM `role` WHERE `code` = 'WORKER'  LIMIT 1);

-- ---------------------------------------------------------------------
-- 2. 权限清单（43 条，与当前运行库一致）
--    先统一写入，parent_id 留空，随后按 code 建立父子关系。
--    唯一键为 code，重复执行只会更新展示属性，不会改动 id。
-- ---------------------------------------------------------------------
INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`, `is_deleted`)
VALUES
-- 2.1 菜单（15 条）
('menu:dashboard',        '工作台',           'MENU', NULL, '/dashboard',     'Dashboard',       NULL,                   NULL,   'House',        1,  0),
('menu:orders',           '报修工单',         'MENU', NULL, '/orders',        'Orders',          '/api/orders',          'GET',  'Tickets',      2,  0),
('menu:schedule',         '调度排班',         'MENU', NULL, '/schedule',      'Schedule',        NULL,                   NULL,   'Calendar',     3,  0),
('menu:diagnosis',        '自助诊断',         'MENU', NULL, '/diagnosis',     'Diagnosis',       NULL,                   NULL,   'FirstAidKit',  4,  0),
('menu:files',            '文件中心',         'MENU', NULL, '/files',         'Files',           '/api/files',           'GET',  'Folder',       5,  0),
('menu:system',           '系统管理',         'MENU', NULL, '/system',        'Layout',          NULL,                   NULL,   'Setting',      6,  0),
('menu:system:user',      '用户权限',         'MENU', NULL, '/system/users',  'Users',           '/api/admin',           'GET',  'User',         1,  0),
('menu:system:role',      '角色权限',         'MENU', NULL, '/system/roles',  'Roles',           '/api/admin/roles',     'GET',  'Key',          2,  0),
('menu:repair',           '智能报修',         'MENU', NULL, '/repair',        'Repair',          '/api/orders',          'POST', 'Tools',        0,  0),
('menu:search',           '全站搜索',         'MENU', NULL, '/search',        'Search',          '/api/search',          'GET',  'Search',       5,  0),
('menu:stream',           '实时流计算',       'MENU', NULL, '/stream',        'StreamDashboard', NULL,                   NULL,   'DataAnalysis', 8,  0),
('menu:knowledge',        '知识管理',         'MENU', NULL, '/knowledge',     'Knowledge',       NULL,                   NULL,   'Collection',   7,  0),
('menu:profile',          '我的画像',         'MENU', NULL, '/profile',       'UserProfile',     NULL,                   NULL,   'User',         9,  0),
('menu:dispatch',         '调度工作台',       'MENU', NULL, '/dispatch',      'Dispatch',        NULL,                   NULL,   'Van',          7,  0),
('menu:workbench',        '接单工作台',       'MENU', NULL, '/workbench',     'Workbench',       NULL,                   NULL,   'Suitcase',     11, 0),

-- 2.2 工单 / 附件接口（8 条）
('order:create',          '创建工单',         'API',  NULL, NULL, NULL, '/api/orders',           'POST',   NULL, 10, 0),
('order:read',            '查看工单',         'API',  NULL, NULL, NULL, '/api/orders/**',        'GET',    NULL, 11, 0),
('order:update',          '修改工单',         'API',  NULL, NULL, NULL, '/api/orders',           'PUT',    NULL, 12, 0),
('order:delete',          '删除工单',         'API',  NULL, NULL, NULL, '/api/orders/**',        'DELETE', NULL, 13, 0),
('order:progress',        '推进工单进度',     'API',  NULL, NULL, NULL, '/api/orders/*/status',  'PUT',    NULL, 14, 0),
('order:evaluate',        '提交服务评价',     'API',  NULL, NULL, NULL, '/api/evaluations',      'POST',   NULL, 15, 0),
('file:upload',           '上传附件',         'API',  NULL, NULL, NULL, '/api/files/**',         'POST',   NULL, 20, 0),
('file:read',             '读取附件',         'API',  NULL, NULL, NULL, '/api/files/**',         'GET',    NULL, 21, 0),

-- 2.3 系统管理接口（9 条）
('system:role:read',      '查看角色',         'API',  NULL, NULL, NULL, '/api/admin/roles',              'GET',  NULL, 30, 0),
('system:permission:read','查看权限',         'API',  NULL, NULL, NULL, '/api/admin/permissions',        'GET',  NULL, 31, 0),
('system:user:role',      '分配用户角色',     'API',  NULL, NULL, NULL, '/api/admin/users/*/roles',      'PUT',  NULL, 32, 0),
('system:role:permission','配置角色权限',     'API',  NULL, NULL, NULL, '/api/admin/roles/*/permissions','PUT',  NULL, 33, 0),
('system:user:lock',      '锁定账号',         'API',  NULL, NULL, NULL, '/api/admin/users/*/lock',       'POST', NULL, 34, 0),
('system:user:unlock',    '解锁账号',         'API',  NULL, NULL, NULL, '/api/admin/users/*/unlock',     'POST', NULL, 35, 0),
('system:db:read',        '数据库运维信息',   'API',  NULL, NULL, NULL, '/api/system/db',                'GET',  NULL, 36, 0),
('system:user:read',      '查看用户',         'API',  NULL, NULL, NULL, '/api/admin/users',              'GET',  NULL, 38, 0),
('system:user:update',    '修改用户',         'API',  NULL, NULL, NULL, '/api/admin/users/*',            'PUT',  NULL, 39, 0),

-- 2.4 搜索 / 知识库（3 条）
('search:manage',         '搜索运维',         'API',    NULL, NULL, NULL, '/api/search/admin/**', NULL, NULL, 41,  0),
('knowledge:manage',      '知识库管理',       'API',    NULL, NULL, NULL, '/api/knowledge',       NULL, NULL, 100, 0),
('knowledge:review',      '知识库审核操作',   'BUTTON', NULL, NULL, NULL, NULL,                   NULL, NULL, 1,   0),

-- 2.5 排班（4 条）
('schedule:read',         '查看排班',         'API', NULL, NULL, NULL, '/api/schedule',   'GET',    NULL, 70, 0),
('schedule:create',       '新增排班',         'API', NULL, NULL, NULL, '/api/schedule',   'POST',   NULL, 71, 0),
('schedule:update',       '修改排班',         'API', NULL, NULL, NULL, '/api/schedule/*', 'PUT',    NULL, 72, 0),
('schedule:delete',       '删除排班',         'API', NULL, NULL, NULL, '/api/schedule/*', 'DELETE', NULL, 73, 0),

-- 2.6 调度（4 条）
('dispatch:auto',         '自动派单',         'API', NULL, NULL, NULL, '/api/dispatch/**', 'POST', 'MagicStick', 61, 0),
('dispatch:assign',       '人工派单',         'API', NULL, NULL, NULL, '/api/dispatch/**', 'POST', 'UserFilled', 64, 0),
('dispatch:reschedule',   '工单改约',         'API', NULL, NULL, NULL, '/api/dispatch/**', 'PUT',  'Clock',      62, 0),
('dispatch:read',         '派单审计',         'API', NULL, NULL, NULL, '/api/dispatch/**', 'GET',  'View',       63, 0),

-- 2.7 超级权限（1 条）
('*:*',                   '超级权限',         'API', NULL, NULL, NULL, NULL, NULL, NULL, 99, 0)
ON DUPLICATE KEY UPDATE
`name`        = VALUES(`name`),
`type`        = VALUES(`type`),
`route_path`  = VALUES(`route_path`),
`component`   = VALUES(`component`),
`api_path`    = VALUES(`api_path`),
`http_method` = VALUES(`http_method`),
`icon`        = VALUES(`icon`),
`sort_no`     = VALUES(`sort_no`),
`is_deleted`  = 0;

-- 2.8 菜单树：先清空到“顶级”，再挂子节点，保证旧库错误层级被纠正
UPDATE `permission`
SET `parent_id` = NULL
WHERE `code` IN (
    'menu:dashboard','menu:orders','menu:schedule','menu:diagnosis','menu:files',
    'menu:system','menu:repair','menu:search','menu:stream','menu:knowledge',
    'menu:profile','menu:dispatch','menu:workbench',
    'order:create','order:read','order:update','order:delete','order:progress','order:evaluate',
    'file:upload','file:read',
    'system:role:read','system:permission:read','system:user:role','system:role:permission',
    'system:user:lock','system:user:unlock','system:db:read','system:user:read','system:user:update',
    'search:manage','knowledge:manage',
    'schedule:read','schedule:create','schedule:update','schedule:delete',
    '*:*'
);

-- 用户权限 / 角色权限两个菜单挂在“系统管理”下
UPDATE `permission` c
JOIN `permission` p ON p.`code` = 'menu:system'
SET c.`parent_id` = p.`id`
WHERE c.`code` IN ('menu:system:user', 'menu:system:role');

-- 知识库审核按钮挂在“知识管理”菜单下
UPDATE `permission` c
JOIN `permission` p ON p.`code` = 'menu:knowledge'
SET c.`parent_id` = p.`id`
WHERE c.`code` = 'knowledge:review';

-- 调度接口挂在“智能报修”菜单下（与运行库一致）
UPDATE `permission` c
JOIN `permission` p ON p.`code` = 'menu:repair'
SET c.`parent_id` = p.`id`
WHERE c.`code` IN ('dispatch:auto', 'dispatch:assign', 'dispatch:reschedule', 'dispatch:read');

-- ---------------------------------------------------------------------
-- 3. 角色授权
--    统一用 INSERT IGNORE + code 关联，重复执行安全。
-- ---------------------------------------------------------------------

-- 3.1 ADMIN：全部菜单（接单工作台除外）+ 知识审核按钮 + 系统/排班/调度/搜索接口
--     工单、附件等通用接口由 *:* 通配覆盖，与当前运行库保持一致。
INSERT IGNORE INTO `role_permission` (`role_id`, `permission_id`)
SELECT @role_admin, p.`id`
FROM `permission` p
WHERE p.`is_deleted` = 0
  AND (
        (p.`type` = 'MENU' AND p.`code` <> 'menu:workbench')
     OR p.`code` = 'knowledge:review'
     OR p.`code` LIKE 'system:%'
     OR p.`code` LIKE 'schedule:%'
     OR p.`code` LIKE 'dispatch:%'
     OR p.`code` IN ('search:manage', '*:*')
  );

-- 3.2 STUDENT：报修、进度、评价、附件、自助诊断、搜索、画像
INSERT IGNORE INTO `role_permission` (`role_id`, `permission_id`)
SELECT @role_student, p.`id`
FROM `permission` p
WHERE p.`code` IN (
    'menu:dashboard', 'menu:orders', 'menu:diagnosis', 'menu:files', 'menu:repair', 'menu:search',
    'order:create', 'order:read', 'order:progress', 'order:evaluate',
    'file:upload', 'file:read',
    'dispatch:reschedule',
    'menu:profile'
);

-- 3.3 WORKER：接单工作台、处理工单、查看排班、附件、搜索、画像
INSERT IGNORE INTO `role_permission` (`role_id`, `permission_id`)
SELECT @role_worker, p.`id`
FROM `permission` p
WHERE p.`code` IN (
    'menu:dashboard', 'menu:orders', 'menu:schedule', 'menu:files', 'menu:search', 'menu:workbench',
    'order:read', 'order:update', 'order:progress',
    'file:read',
    'schedule:read',
    'dispatch:reschedule',
    'menu:profile'
);

-- ---------------------------------------------------------------------
-- 4. 演示账号（可直接登录，开发/演示环境使用）
--    admin / admin123，student / student123，worker / worker123
--    密码均为 BCrypt，禁止在生产环境保留。
-- ---------------------------------------------------------------------
INSERT INTO `user`
(`username`, `password`, `real_name`, `role`, `phone`, `email`, `status`, `is_deleted`) VALUES
('admin',   '$2a$10$bmdruIR2O6cS96sRDRL.jOaLuz2pOoGh2i3Oi5YjmJRig3CQOlOpC', '系统管理员', 'ADMIN',   '13800000001', 'admin@campus.local',   'ACTIVE', 0),
('student', '$2a$10$ZA/dF/1ImxbMwWzYDWgpPe1sPIAcrSGP5oyNJyqYzwpiOkHVgtiXe', '测试学生',   'STUDENT', '13800000002', 'student@campus.local', 'ACTIVE', 0),
('worker',  '$2a$10$veCFNGbcMkS.9d9.YKq1BOIpsljjTuHrYVfAyK0G1ux/bhRZ6GYta', '测试维修工', 'WORKER',  '13800000003', 'worker@campus.local',  'ACTIVE', 0)
ON DUPLICATE KEY UPDATE
`password`   = VALUES(`password`),
`real_name`  = VALUES(`real_name`),
`role`       = VALUES(`role`),
`phone`      = VALUES(`phone`),
`email`      = VALUES(`email`),
`status`     = 'ACTIVE',
`is_deleted` = 0;

INSERT IGNORE INTO `user_role` (`user_id`, `role_id`)
SELECT u.`id`, r.`id`
FROM `user` u
JOIN `role` r ON r.`code` = u.`role`
WHERE u.`username` IN ('admin', 'student', 'worker')
  AND u.`is_deleted` = 0;

-- ---------------------------------------------------------------------
-- 5. 故障类别（5 条，id 顺序稳定，供知识库种子 category_id 1~5 使用）
--    旧库已有同名类别时跳过，不覆盖管理员调整过的描述。
-- ---------------------------------------------------------------------
INSERT INTO `repair_category` (`name`, `code`, `description`, `is_self_fix`)
SELECT s.`name`, s.`code`, s.`description`, s.`is_self_fix`
FROM (
    SELECT '水电维修' AS `name`, 'WATER_ELECTRIC' AS `code`, '水龙头、电灯、插座等' AS `description`, 0 AS `is_self_fix` UNION ALL
    SELECT '网络故障', 'NETWORK',  '路由器、校园网连接问题', 1 UNION ALL
    SELECT '门窗家具', 'FURNITURE','门锁、抽屉、床架等',     0 UNION ALL
    SELECT '宿舍电器', 'OTHER',    '热水器、空调、洗衣机等', 0 UNION ALL
    SELECT '报修咨询', 'OTHER',    '其他咨询类问题',         1
) s
WHERE NOT EXISTS (SELECT 1 FROM `repair_category` c WHERE c.`name` = s.`name`);

-- ---------------------------------------------------------------------
-- 6. 系统配置默认值（派单权重、RAG 相似度阈值）
-- ---------------------------------------------------------------------
INSERT INTO `system_config` (`config_key`, `config_value`, `description`) VALUES
('dispatch.weight.specialty', '0.4', '派单匹配-专长匹配权重（40分）'),
('dispatch.weight.load',      '0.3', '派单匹配-负载均衡权重（30分）'),
('dispatch.weight.distance',  '0.2', '派单匹配-区域就近权重（20分）'),
('dispatch.weight.urgency',   '0.1', '派单匹配-紧急加权权重（10分）'),
('rag.similarity.threshold',  '0.8', 'RAG 检索相似度阈值')
ON DUPLICATE KEY UPDATE
`config_value` = VALUES(`config_value`),
`description`  = VALUES(`description`);

-- ---------------------------------------------------------------------
-- 7. 校验输出
-- ---------------------------------------------------------------------
SELECT 'roles'        AS item, COUNT(*) AS cnt FROM `role` WHERE `is_deleted` = 0
UNION ALL SELECT 'permissions', COUNT(*) FROM `permission` WHERE `is_deleted` = 0
UNION ALL SELECT 'admin_grants', COUNT(*) FROM `role_permission` WHERE `role_id` = @role_admin
UNION ALL SELECT 'student_grants', COUNT(*) FROM `role_permission` WHERE `role_id` = @role_student
UNION ALL SELECT 'worker_grants', COUNT(*) FROM `role_permission` WHERE `role_id` = @role_worker
UNION ALL SELECT 'categories', COUNT(*) FROM `repair_category` WHERE `is_deleted` = 0
UNION ALL SELECT 'configs', COUNT(*) FROM `system_config`
UNION ALL SELECT 'demo_accounts', COUNT(*) FROM `user`
    WHERE `username` IN ('admin', 'student', 'worker') AND `is_deleted` = 0;
