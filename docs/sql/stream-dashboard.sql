-- =====================================================================
-- 实时流计算大屏：Flink 结果表 + 菜单权限
-- 说明：本脚本为「旁路新增」，不影响任何现有业务表。
--       执行后若 Flink 未启动，结果表为空，大屏显示「未启动」空态。
-- =====================================================================
USE campus_repair;
SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. 窗口聚合结果表：Flink 按滚动窗口产出 TOTAL/BUILDING/CATEGORY/STATUS
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `stream_window_stat` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `window_start` DATETIME        NOT NULL COMMENT '窗口开始时间',
    `window_end`   DATETIME        NOT NULL COMMENT '窗口结束时间',
    `stat_type`    VARCHAR(20)     NOT NULL COMMENT '统计维度: TOTAL/BUILDING/CATEGORY/STATUS',
    `dim_key`      VARCHAR(128)    NOT NULL DEFAULT '' COMMENT '维度值(TOTAL 为空串)',
    `cnt`          BIGINT          NOT NULL DEFAULT 0 COMMENT '窗口内事件数',
    `gmt_create`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '写入时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_stream_window_dim` (`window_start`, `stat_type`, `dim_key`),
    KEY `idx_stream_window_start` (`window_start`),
    KEY `idx_stream_stat_type` (`stat_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Flink 窗口聚合结果（旁路）';

-- ---------------------------------------------------------------------
-- 2. 超时预警表：Flink 状态定时器触发（工单在非终结状态停留超阈值）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `stream_timeout_alert` (
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `order_id`      BIGINT          NOT NULL COMMENT '工单ID',
    `building`      VARCHAR(50)     DEFAULT NULL COMMENT '楼栋',
    `status`        VARCHAR(20)     NOT NULL COMMENT '预警时的工单状态',
    `stuck_minutes` INT             NOT NULL COMMENT '停留分钟数',
    `alert_time`    DATETIME        NOT NULL COMMENT '预警时间',
    `gmt_create`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '写入时间',
    PRIMARY KEY (`id`),
    KEY `idx_stream_alert_order` (`order_id`),
    KEY `idx_stream_alert_time` (`alert_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Flink 工单超时预警（旁路）';

-- ---------------------------------------------------------------------
-- 3. 菜单权限：实时流计算（管理员 *:* 会自动补齐，这里仍显式绑定 role_id=1）
-- ---------------------------------------------------------------------
INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `icon`, `sort_no`, `is_deleted`, `gmt_create`, `gmt_modified`)
VALUES ('menu:stream', '实时流计算', 'MENU', NULL, '/stream', 'StreamDashboard', 'DataAnalysis', 8, 0, NOW(), NOW())
ON DUPLICATE KEY UPDATE
    `name` = VALUES(`name`),
    `route_path` = VALUES(`route_path`),
    `component` = VALUES(`component`),
    `icon` = VALUES(`icon`),
    `sort_no` = VALUES(`sort_no`),
    `is_deleted` = 0;

SET @menu_id = (SELECT id FROM `permission` WHERE `code` = 'menu:stream' AND `type` = 'MENU' LIMIT 1);

INSERT INTO `role_permission` (`role_id`, `permission_id`, `gmt_create`)
SELECT 1, @menu_id, NOW()
WHERE NOT EXISTS (
    SELECT 1 FROM `role_permission` WHERE `role_id` = 1 AND `permission_id` = @menu_id
);

-- 校验输出：应能看到一条 menu:stream。
SELECT p.id, p.code, p.name, p.route_path, p.component, p.icon
FROM `permission` p
WHERE p.code = 'menu:stream';
