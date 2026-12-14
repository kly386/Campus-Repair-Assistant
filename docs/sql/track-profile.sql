-- =====================================================================
-- 任务2：行为埋点采集 + 实时特征（用户画像）
-- 说明：本脚本为「旁路新增」，不影响任何现有业务表，可重复执行。
--       执行顺序：docs/sql/init.sql -> auth-rbac.sql -> 本脚本
-- 注意：这里不写死 USE 语句，执行时指定库名即可。
--       默认库为 campus_repair；若本地 application-local.properties 覆盖为
--       campus_repair_assistant，则用该库名执行（SQL 只依赖 role/permission 表）。
-- =====================================================================
SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. 埋点明细表：一条行为一行，只追加不修改
--    事件类型：pageview/impression/click/like/favorite/share/stay
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `track_event` (
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`     BIGINT          NOT NULL COMMENT '用户ID(服务端从登录态取，不接受前端传入)',
    `event_type`  VARCHAR(20)     NOT NULL COMMENT '事件类型: pageview/impression/click/like/favorite/share/stay',
    `target_type` VARCHAR(20)     DEFAULT NULL COMMENT '对象类型: page/order/knowledge/repair',
    `target_id`   BIGINT          DEFAULT NULL COMMENT '对象ID',
    `page`        VARCHAR(100)    DEFAULT NULL COMMENT '页面路由',
    `duration_ms` INT             NOT NULL DEFAULT 0 COMMENT '停留时长(毫秒)，非 stay 事件为 0',
    `session_id`  VARCHAR(64)     DEFAULT NULL COMMENT '前端会话ID，用于串联同一次访问',
    `event_time`  DATETIME        NOT NULL COMMENT '事件发生时间(服务端时间，防篡改)',
    `gmt_create`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间',
    PRIMARY KEY (`id`),
    KEY `idx_track_user_time` (`user_id`, `event_time`),
    KEY `idx_track_type_time` (`event_type`, `event_time`),
    KEY `idx_track_target` (`target_type`, `target_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户行为埋点明细（旁路）';

-- ---------------------------------------------------------------------
-- 2. 用户画像快照表：由 @Scheduled 定时任务从内存累加器刷入
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `user_profile` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `user_id`         BIGINT      NOT NULL COMMENT '用户ID',
    `event_total`     BIGINT      NOT NULL DEFAULT 0 COMMENT '总事件数',
    `click_cnt`       BIGINT      NOT NULL DEFAULT 0 COMMENT '点击次数',
    `like_cnt`        BIGINT      NOT NULL DEFAULT 0 COMMENT '点赞次数',
    `favorite_cnt`    BIGINT      NOT NULL DEFAULT 0 COMMENT '收藏次数',
    `share_cnt`       BIGINT      NOT NULL DEFAULT 0 COMMENT '分享次数',
    `stay_cnt`        BIGINT      NOT NULL DEFAULT 0 COMMENT '停留样本数',
    `stay_total_ms`   BIGINT      NOT NULL DEFAULT 0 COMMENT '停留总时长(毫秒)',
    `avg_stay_ms`     BIGINT      NOT NULL DEFAULT 0 COMMENT '平均停留时长(毫秒)',
    `hot_target_type` VARCHAR(20) DEFAULT NULL COMMENT '最常交互的对象类型',
    `hot_page`        VARCHAR(100) DEFAULT NULL COMMENT '最常访问的页面',
    `active_level`    VARCHAR(10) NOT NULL DEFAULT '低活跃' COMMENT '活跃度: 高活跃/中活跃/低活跃',
    `interest_tags`   VARCHAR(200) DEFAULT NULL COMMENT '兴趣标签，逗号分隔',
    `snapshot_time`   DATETIME    DEFAULT NULL COMMENT '本次快照时间',
    `gmt_create`      DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified`    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_profile_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户画像实时特征快照（定时落库）';

-- ---------------------------------------------------------------------
-- 3. 菜单权限：用户画像页（学生/师傅/管理员都应能看到自己的画像）
-- ---------------------------------------------------------------------
INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `icon`, `sort_no`, `is_deleted`, `gmt_create`, `gmt_modified`)
VALUES ('menu:profile', '我的画像', 'MENU', NULL, '/profile', 'UserProfile', 'User', 9, 0, NOW(), NOW())
ON DUPLICATE KEY UPDATE
    `name` = VALUES(`name`),
    `route_path` = VALUES(`route_path`),
    `component` = VALUES(`component`),
    `icon` = VALUES(`icon`),
    `sort_no` = VALUES(`sort_no`),
    `is_deleted` = 0;

SET @menu_id = (SELECT id FROM `permission` WHERE `code` = 'menu:profile' AND `type` = 'MENU' LIMIT 1);

-- 授予全部未删除角色（管理员另有 *:*，这里仍显式绑定便于权限页展示）
INSERT INTO `role_permission` (`role_id`, `permission_id`, `gmt_create`)
SELECT r.`id`, @menu_id, NOW()
FROM `role` r
WHERE r.`is_deleted` = 0
  AND NOT EXISTS (
      SELECT 1 FROM `role_permission` rp WHERE rp.`role_id` = r.`id` AND rp.`permission_id` = @menu_id
  );

-- 校验输出：应能看到一条 menu:profile
SELECT p.id, p.code, p.name, p.route_path, p.component, p.icon
FROM `permission` p
WHERE p.code = 'menu:profile';
