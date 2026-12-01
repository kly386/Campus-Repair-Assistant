-- =====================================================================
-- 评价体系增量脚本（第一阶段）
-- 前置：docs/sql/init.sql、auth-rbac.sql、auth-seed.sql
-- 内容：服务评价表兜底创建、order:evaluate 权限、学生角色授权
-- 说明：order_evaluation 已包含在 init.sql，本脚本可安全重复执行。
-- =====================================================================
USE campus_repair;
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `order_evaluation` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '评价ID',
    `order_id`     BIGINT UNSIGNED NOT NULL COMMENT '工单ID(一单一评)',
    `student_id`   BIGINT UNSIGNED NOT NULL COMMENT '评价学生ID',
    `worker_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '被评价师傅ID',
    `score`        TINYINT UNSIGNED NOT NULL COMMENT '评分(1-5)',
    `comment`      VARCHAR(500) DEFAULT NULL COMMENT '评价内容',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '评价时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_id` (`order_id`),
    KEY `idx_worker` (`worker_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='服务评价表';

INSERT INTO `permission`
(`code`, `name`, `type`, `parent_id`, `route_path`, `component`, `api_path`, `http_method`, `icon`, `sort_no`)
SELECT 'order:evaluate', '提交服务评价', 'API', NULL, NULL, NULL,
       '/api/evaluations', 'POST', NULL, 15
WHERE NOT EXISTS (SELECT 1 FROM `permission` p WHERE p.`code` = 'order:evaluate');

INSERT INTO `role_permission` (`role_id`, `permission_id`)
SELECT r.`id`, p.`id`
FROM `role` r, `permission` p
WHERE r.`code` = 'STUDENT'
  AND p.`code` = 'order:evaluate'
  AND NOT EXISTS (
      SELECT 1 FROM `role_permission` rp
      WHERE rp.`role_id` = r.`id` AND rp.`permission_id` = p.`id`
  );
