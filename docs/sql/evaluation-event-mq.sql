-- =====================================================================
-- 评价事件 Kafka 可靠链路：Outbox 本地消息表 + 消费幂等去重表
-- 负责人：杨思彤（评价 + 知识回流 + 通知）
-- 说明：后端启动时也会自动 CREATE TABLE IF NOT EXISTS；本脚本供手工初始化/对齐。
--       前置：docs/sql/init.sql、auth-rbac.sql、auth-seed.sql、evaluation-patch.sql
-- =====================================================================
USE campus_repair;
SET NAMES utf8mb4;

-- 1) 本地消息表：业务写库与事件记录同一事务，保证不丢消息
CREATE TABLE IF NOT EXISTS `mq_outbox` (
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `message_id`    VARCHAR(64)  NOT NULL COMMENT '稳定消息ID(消费幂等键)',
    `topic`         VARCHAR(100) NOT NULL COMMENT '目标Kafka topic',
    `message_key`   VARCHAR(100) NOT NULL COMMENT '分区键(评价事件=orderId)',
    `payload`       LONGTEXT     NOT NULL COMMENT '事件JSON',
    `status`        VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SENT/FAILED',
    `retry_count`   INT          NOT NULL DEFAULT 0 COMMENT '已重试次数',
    `next_retry_at` DATETIME     DEFAULT NULL COMMENT '下次重试时间',
    `last_error`    VARCHAR(500) DEFAULT NULL COMMENT '最近一次失败原因',
    `gmt_create`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `gmt_modified`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_mq_outbox_message` (`message_id`),
    KEY `idx_mq_outbox_status_retry` (`status`, `next_retry_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='本地消息表(Outbox)';

-- 2) 消费幂等日志：同一 message_id 只处理一次
CREATE TABLE IF NOT EXISTS `mq_consume_log` (
    `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `message_id` VARCHAR(64)  NOT NULL COMMENT '消息ID',
    `topic`      VARCHAR(100) DEFAULT NULL COMMENT '来源topic',
    `status`     VARCHAR(20)  NOT NULL DEFAULT 'DONE' COMMENT '处理状态',
    `gmt_create` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_mq_consume_message` (`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消费幂等去重日志';

SELECT p.`id`, p.`code` FROM `permission` p WHERE p.`code` = 'order:evaluate';
SELECT COUNT(*) AS outbox_count FROM `mq_outbox`;
SELECT COUNT(*) AS consume_log_count FROM `mq_consume_log`;
