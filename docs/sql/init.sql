-- 校园快修服务助手 数据库初始化脚本
-- 数据库：MySQL 8.x
-- 版本：对齐 docs/数据项设计.md v1.4（17 张业务表，遵循《阿里巴巴 Java 开发手册》MySQL 建表规约）
-- 说明：执行本脚本前请先创建数据库：CREATE DATABASE campus_repair DEFAULT CHARACTER SET utf8mb4;

USE campus_repair;
SET NAMES utf8mb4;

-- -----------------------------------------------------
-- 1. 用户表 user（学生 / 维修师傅 / 管理员）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `user` (
    `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '用户ID',
    `username`       VARCHAR(50)  NOT NULL COMMENT '登录名',
    `student_no`     VARCHAR(30)  DEFAULT NULL COMMENT '学号(学生唯一)',
    `password`       VARCHAR(100) NOT NULL COMMENT '密码(BCrypt加密)',
    `real_name`      VARCHAR(50)  NOT NULL COMMENT '真实姓名',
    `role`           VARCHAR(20)  NOT NULL COMMENT '角色: STUDENT/WORKER/ADMIN',
    `phone`          VARCHAR(20)  DEFAULT NULL COMMENT '手机号',
    `email`          VARCHAR(100) DEFAULT NULL COMMENT '邮箱(邮箱验证码登录)',
    `wx_openid`      VARCHAR(64)  DEFAULT NULL COMMENT '微信openid(扫码登录)',
    `status`         VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' COMMENT '账号状态: ACTIVE/LOCKED/DISABLED',
    `token_version`  BIGINT       NOT NULL DEFAULT 0 COMMENT '全局Token版本(预留一次性吊销)',
    `building`       VARCHAR(50)  DEFAULT NULL COMMENT '所在楼栋(学生专用)',
    `room`           VARCHAR(50)  DEFAULT NULL COMMENT '房间号(学生专用)',
    `last_login_at`  DATETIME     DEFAULT NULL COMMENT '最后登录时间',
    `is_deleted`     TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否删除: 0正常/1删除',
    `gmt_create`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`),
    UNIQUE KEY `uk_user_student_no` (`student_no`),
    UNIQUE KEY `uk_user_email` (`email`),
    UNIQUE KEY `uk_user_wx_openid` (`wx_openid`),
    KEY `idx_user_phone` (`phone`),
    KEY `idx_user_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

-- -----------------------------------------------------
-- 2. 故障类别表 repair_category
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `repair_category` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '类别ID',
    `name`         VARCHAR(50)  NOT NULL COMMENT '类别名称',
    `code`         VARCHAR(30)  DEFAULT NULL COMMENT '分类码: WATER/NETWORK/FURNITURE/APPLIANCE/OTHER/ELECTRIC/CIVIL',
    `description`  VARCHAR(200) DEFAULT NULL COMMENT '描述',
    `parent_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '父类别ID(逻辑关联本表,支持多级)',
    `is_self_fix`  TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否可自助解决: 1是/0否',
    `is_deleted`   TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否删除: 0正常/1删除',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='故障类别表';

-- -----------------------------------------------------
-- 3. 报修工单表 repair_order（核心业务表）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `repair_order` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '工单ID',
    `order_no`        VARCHAR(32)  NOT NULL COMMENT '工单编号',
    `idempotency_key` VARCHAR(64)  NOT NULL COMMENT '幂等键(前端生成,防重复提交)',
    `title`           VARCHAR(100) NOT NULL COMMENT '故障标题',
    `description`     TEXT         NOT NULL COMMENT '故障描述(业务必填)',
    `ai_parsed_info`  TEXT         DEFAULT NULL COMMENT 'AI解析的结构化信息(JSON)',
    `ai_confidence`   DECIMAL(4,3) DEFAULT NULL COMMENT 'AI置信度(0~1)',
    `category_id`     BIGINT UNSIGNED DEFAULT NULL COMMENT '故障类别ID',
    `emergency_level` VARCHAR(20)  NOT NULL DEFAULT 'LOW' COMMENT '紧急度: LOW/MEDIUM/HIGH',
    `student_id`      BIGINT UNSIGNED NOT NULL COMMENT '报修学生ID',
    `building`        VARCHAR(50)  NOT NULL COMMENT '楼栋',
    `room`            VARCHAR(50)  NOT NULL COMMENT '房间号',
    `contact_phone`   VARCHAR(20)  DEFAULT NULL COMMENT '联系电话',
    `backup_phone`    VARCHAR(20)  DEFAULT NULL COMMENT '备用电话',
    `appointment_time` DATETIME    DEFAULT NULL COMMENT '预约上门时间(业务必填)',
    `worker_id`       BIGINT UNSIGNED DEFAULT NULL COMMENT '指派师傅ID(role=WORKER)',
    `status`          VARCHAR(20)  NOT NULL DEFAULT 'SUBMITTED' COMMENT '状态: SUBMITTED/ASSIGNED/ON_THE_WAY/PROCESSING/PENDING_ACCEPT/COMPLETED/CANCELLED/RESCHEDULED',
    `result`          TEXT         DEFAULT NULL COMMENT '维修结论(知识沉淀来源)',
    `assign_score`    DECIMAL(5,2) DEFAULT NULL COMMENT '派单匹配得分(0~100)',
    `assign_reason`   VARCHAR(255) DEFAULT NULL COMMENT '派单决策理由',
    `version`         INT          NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    `is_deleted`      TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否删除: 0正常/1删除',
    `gmt_create`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '提交时间',
    `gmt_modified`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `finish_time`     DATETIME     DEFAULT NULL COMMENT '完成时间(看板统计用)',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_no` (`order_no`),
    UNIQUE KEY `uk_idempotency_key` (`idempotency_key`),
    KEY `idx_student` (`student_id`),
    KEY `idx_worker` (`worker_id`),
    KEY `idx_status` (`status`),
    KEY `idx_category` (`category_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报修工单表';

-- -----------------------------------------------------
-- 4. 工单附件表 repair_order_attachment
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `repair_order_attachment` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '附件ID',
    `order_id`     BIGINT UNSIGNED NOT NULL COMMENT '工单ID',
    `file_url`     VARCHAR(500) NOT NULL COMMENT '文件地址',
    `file_type`    VARCHAR(20)  NOT NULL COMMENT '文件类型: IMAGE/VIDEO/OTHER',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_order` (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='工单附件表';

-- -----------------------------------------------------
-- 5. 师傅专长关联表 worker_specialty
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `worker_specialty` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `worker_id`    BIGINT UNSIGNED NOT NULL COMMENT '师傅ID(逻辑关联user.id)',
    `category_id`  BIGINT UNSIGNED NOT NULL COMMENT '故障类别ID(逻辑关联repair_category.id)',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    UNIQUE KEY `uk_worker_category` (`worker_id`, `category_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='师傅专长关联表';

-- -----------------------------------------------------
-- 6. 师傅排班表 worker_schedule
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `worker_schedule` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '排班ID',
    `worker_id`    BIGINT UNSIGNED NOT NULL COMMENT '师傅ID(逻辑关联user.id)',
    `work_date`    DATE         NOT NULL COMMENT '排班日期',
    `time_slot`    VARCHAR(20)  NOT NULL COMMENT '时间段: MORNING/AFTERNOON/EVENING',
    `area`         VARCHAR(100) DEFAULT NULL COMMENT '负责区域(楼栋范围)',
    `status`       VARCHAR(20)  NOT NULL COMMENT '状态: FREE/BUSY/REST',
    `max_orders`   INT UNSIGNED NOT NULL COMMENT '最大接单数',
    `cur_orders`   INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '当前已接单数',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_worker_date` (`worker_id`, `work_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='维修师傅排班表';

-- -----------------------------------------------------
-- 7. 维修知识库表 knowledge_base（RAG 自助诊断）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `knowledge_base` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '知识ID',
    `title`           VARCHAR(100) DEFAULT NULL COMMENT '标题',
    `keyword`         VARCHAR(100) NOT NULL COMMENT '关键词(用于检索与去重)',
    `question`        VARCHAR(255) NOT NULL COMMENT '问题(故障现象)',
    `answer`          TEXT         NOT NULL COMMENT '答案(自助解决方案)',
    `category_id`     BIGINT UNSIGNED DEFAULT NULL COMMENT '故障类别ID(逻辑关联repair_category.id)',
    `source`          VARCHAR(20)  NOT NULL COMMENT '来源: MANUAL(手册)/ORDER(工单沉淀)',
    `source_order_id` BIGINT UNSIGNED DEFAULT NULL COMMENT '来源工单ID(逻辑关联repair_order.id)',
    `helpful`         INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '被评价有帮助次数',
    `review_status`   VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT '审核状态: PENDING/APPROVED/REJECTED/OFFLINE',
    `embedding`       BLOB         DEFAULT NULL COMMENT '向量化结果',
    `is_deleted`      TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否删除: 0正常/1删除',
    `gmt_create`      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_keyword` (`keyword`),
    KEY `idx_review_status` (`review_status`),
    KEY `idx_category` (`category_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='维修知识库表';

-- -----------------------------------------------------
-- 8. 知识库历史表 knowledge_history（支持回滚）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `knowledge_history` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '历史ID',
    `knowledge_id` BIGINT UNSIGNED NOT NULL COMMENT '知识ID(逻辑关联knowledge_base.id)',
    `title`        VARCHAR(100) DEFAULT NULL COMMENT '标题',
    `question`     VARCHAR(255) NOT NULL COMMENT '问题',
    `answer`       TEXT         NOT NULL COMMENT '答案',
    `review_status` VARCHAR(20) NOT NULL COMMENT '审核状态',
    `operator_id`  BIGINT UNSIGNED NOT NULL COMMENT '操作人ID(逻辑关联user.id)',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_knowledge` (`knowledge_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库历史表';

-- -----------------------------------------------------
-- 9. 自助诊断会话表 diagnosis_session（RAG 问答记录）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `diagnosis_session` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '会话ID',
    `user_id`         BIGINT UNSIGNED NOT NULL COMMENT '提问学生ID(逻辑关联user.id)',
    `conversation_id` VARCHAR(64)     DEFAULT NULL COMMENT '多轮对话ID(前端生成,同一对话共用)',
    `question`        VARCHAR(500)    NOT NULL COMMENT '问题',
    `answer`          TEXT            DEFAULT NULL COMMENT 'RAG返回的答案',
    `category_id`     BIGINT UNSIGNED DEFAULT NULL COMMENT '识别到的故障类别ID',
    `matched_kb_id`   BIGINT UNSIGNED DEFAULT NULL COMMENT '命中知识条ID(逻辑关联knowledge_base.id)',
    `emergency_level` VARCHAR(16)     DEFAULT 'NORMAL' COMMENT '诊断结论紧急等级: HIGH/NORMAL',
    `similarity`      DECIMAL(4,3)    DEFAULT NULL COMMENT '检索相似度(0~1)',
    `is_solved`       TINYINT(1) UNSIGNED DEFAULT NULL COMMENT '是否自助解决: NULL未反馈/0未解决/1已解决',
    `aborted`         TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '用户是否主动中止: 0正常/1点停止或断链',
    `gmt_create`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '提问时间',
    `gmt_modified`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`),
    KEY `idx_kb` (`matched_kb_id`),
    KEY `idx_conversation` (`conversation_id`, `user_id`, `gmt_create`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自助诊断会话表';

-- -----------------------------------------------------
-- 10. 状态流转日志表 order_status_log
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `order_status_log` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '日志ID',
    `order_id`     BIGINT UNSIGNED NOT NULL COMMENT '工单ID(逻辑关联repair_order.id)',
    `from_status`  VARCHAR(20)  DEFAULT NULL COMMENT '原状态',
    `to_status`    VARCHAR(20)  NOT NULL COMMENT '新状态',
    `operator_id`  BIGINT UNSIGNED DEFAULT NULL COMMENT '操作人ID(系统自动操作时为空)',
    `remark`       VARCHAR(200) DEFAULT NULL COMMENT '备注(如改约原因)',
    `request_key`  VARCHAR(64)  DEFAULT NULL COMMENT '状态流转幂等键',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '变更时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_order` (`order_id`),
    UNIQUE KEY `uk_order_request` (`order_id`, `request_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='工单状态流转日志表';

-- -----------------------------------------------------
-- 11. 派单记录表 assignment（记录每次派单尝试）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `assignment` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '派单ID',
    `order_id`     BIGINT UNSIGNED NOT NULL COMMENT '工单ID(逻辑关联repair_order.id)',
    `worker_id`    BIGINT UNSIGNED NOT NULL COMMENT '师傅ID(逻辑关联user.id)',
    `assign_score` DECIMAL(5,2) NOT NULL COMMENT '匹配得分(0~100)',
    `assign_reason` VARCHAR(255) DEFAULT NULL COMMENT '决策理由',
    `is_success`   TINYINT(1) UNSIGNED NOT NULL DEFAULT 1 COMMENT '是否派单成功: 1成功/0失败',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '派单时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_order` (`order_id`),
    KEY `idx_worker` (`worker_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='派单记录表';

-- -----------------------------------------------------
-- 12. 服务评价表 order_evaluation
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `order_evaluation` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '评价ID',
    `order_id`     BIGINT UNSIGNED NOT NULL COMMENT '工单ID(一单一评)',
    `student_id`   BIGINT UNSIGNED NOT NULL COMMENT '评价学生ID',
    `worker_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '被评师傅ID',
    `score`        TINYINT UNSIGNED NOT NULL COMMENT '评分(1-5)',
    `comment`      VARCHAR(500) DEFAULT NULL COMMENT '评价内容',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '评价时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_id` (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='服务评价表';

-- -----------------------------------------------------
-- 13. 通知消息表 notification
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `notification` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '通知ID',
    `user_id`      BIGINT UNSIGNED NOT NULL COMMENT '接收用户ID(逻辑关联user.id)',
    `order_id`     BIGINT UNSIGNED DEFAULT NULL COMMENT '关联工单ID(逻辑关联repair_order.id)',
    `type`         VARCHAR(20)  NOT NULL COMMENT '类型: ORDER_STATUS/EVALUATION/SYSTEM/REMIND',
    `title`        VARCHAR(100) NOT NULL COMMENT '标题',
    `content`      VARCHAR(500) DEFAULT NULL COMMENT '内容',
    `is_read`      TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否已读: 1是/0否',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='通知消息表';

-- -----------------------------------------------------
-- 14. 操作日志表 audit_log（管理员关键操作审计）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `audit_log` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '日志ID',
    `user_id`      BIGINT UNSIGNED NOT NULL COMMENT '操作人ID(逻辑关联user.id)',
    `operation`    VARCHAR(200) NOT NULL COMMENT '操作描述',
    `method`       VARCHAR(10)  DEFAULT NULL COMMENT '请求方法: GET/POST/PUT/DELETE',
    `params`       TEXT         DEFAULT NULL COMMENT '请求参数(JSON)',
    `ip`           VARCHAR(50)  DEFAULT NULL COMMENT '操作IP',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '操作时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='操作日志表';

-- -----------------------------------------------------
-- 15. 系统配置表 system_config
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `system_config` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '配置ID',
    `config_key`   VARCHAR(100) NOT NULL COMMENT '配置键',
    `config_value` VARCHAR(500) NOT NULL COMMENT '配置值',
    `description`  VARCHAR(200) DEFAULT NULL COMMENT '描述',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    UNIQUE KEY `uk_config_key` (`config_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统配置表';

-- -----------------------------------------------------
-- 16. 文件对象元数据表 file_object（MinIO 文件服务）
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `file_object` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '文件ID',
    `file_name`    VARCHAR(255) NOT NULL COMMENT '原始文件名(下载时还原用)',
    `object_key`   VARCHAR(500) NOT NULL COMMENT '对象键 uploads/{orderId}/{uuid}/{fileName}',
    `file_size`    BIGINT UNSIGNED DEFAULT NULL COMMENT '文件字节数(分片未合并前为空)',
    `content_type` VARCHAR(100) DEFAULT NULL COMMENT 'MIME 类型',
    `md5`          VARCHAR(64)  DEFAULT NULL COMMENT '文件MD5(完整性校验)',
    `file_type`    VARCHAR(20)  NOT NULL COMMENT '类型: small=小文件/multipart=分片大文件',
    `order_id`     BIGINT UNSIGNED DEFAULT NULL COMMENT '关联工单ID(半成品分片会话为空)',
    `upload_id`    VARCHAR(128) DEFAULT NULL COMMENT '分片上传ID(仅大文件)',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_order_id` (`order_id`),
    KEY `idx_upload_id` (`upload_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文件对象元数据表';

-- -----------------------------------------------------
-- 17. AI 调用用量统计表 ai_usage_log
-- -----------------------------------------------------
CREATE TABLE IF NOT EXISTS `ai_usage_log` (
    `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增ID',
    `caller`            VARCHAR(50)  NOT NULL COMMENT '调用方: repair_parse/rag_chat等',
    `model`             VARCHAR(64)  NOT NULL COMMENT '模型名',
    `is_mock`           TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否模拟调用: 0真实/1模拟',
    `success`           TINYINT(1) UNSIGNED NOT NULL DEFAULT 1 COMMENT '是否成功: 0失败/1成功',
    `prompt_tokens`     INT DEFAULT NULL COMMENT '提示词tokens',
    `completion_tokens` INT DEFAULT NULL COMMENT '补全tokens',
    `cost_ms`           INT DEFAULT NULL COMMENT '耗时毫秒',
    `error_message`     VARCHAR(500) DEFAULT NULL COMMENT '失败原因(成功为空)',
    `gmt_create`        DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '调用时间',
    CONSTRAINT `pk_id` PRIMARY KEY (`id`),
    KEY `idx_ai_caller_time` (`caller`, `gmt_create`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI调用用量统计表';

-- -----------------------------------------------------
-- 旧库兼容：补齐 repair_order 联系方式字段（新库已在上方建表时包含）
-- -----------------------------------------------------
SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'repair_order' AND COLUMN_NAME = 'contact_phone'),
    'SELECT 1',
    "ALTER TABLE `repair_order` ADD COLUMN `contact_phone` VARCHAR(20) DEFAULT NULL COMMENT '联系电话' AFTER `room`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'repair_order' AND COLUMN_NAME = 'backup_phone'),
    'SELECT 1',
    "ALTER TABLE `repair_order` ADD COLUMN `backup_phone` VARCHAR(20) DEFAULT NULL COMMENT '备用电话' AFTER `contact_phone`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- -----------------------------------------------------
-- 初始数据
-- -----------------------------------------------------

-- 默认管理员（密码为占位，正式接入时由 auth-seed.sql 覆盖为 BCrypt）
INSERT INTO `user` (`username`, `password`, `real_name`, `role`)
SELECT 'admin', 'admin123', '系统管理员', 'ADMIN'
WHERE NOT EXISTS (SELECT 1 FROM `user` WHERE `username` = 'admin');

-- 初始故障类别（标准7类；code 唯一；id 预留用于新库初始化）
-- 初始故障类别（标准7类；code 唯一；id 预留用于新库初始化）
-- 说明：id=1 保留给“水类故障”（兼容历史水电维修工单）；电类故障使用 id=6（新单优先选择）。
INSERT INTO `repair_category` (`id`, `name`, `code`, `description`, `is_self_fix`)
SELECT s.`id`, s.`name`, s.`code`, s.`description`, s.`is_self_fix`
FROM (
    SELECT 1 AS `id`, '水类故障' AS `name`, 'WATER' AS `code`, '水龙头/水压/冲水/堵塞/漏水爆管/水表等' AS `description`, 0 AS `is_self_fix` UNION ALL
    SELECT 2, '网络通讯', 'NETWORK', '校园网认证/WiFi/网线/路由交换机/座机等', 1 UNION ALL
    SELECT 3, '门窗家具', 'FURNITURE', '门锁钥匙/门窗玻璃/床桌柜抽屉等', 0 UNION ALL
    SELECT 4, '设备与电器', 'APPLIANCE', '空调/热水器/直饮水机/洗衣机等设备', 0 UNION ALL
    SELECT 5, '其他报修', 'OTHER', '无法归类或咨询类问题（兜底）', 1 UNION ALL
    SELECT 6, '电类故障', 'ELECTRIC', '灯具开关插座/电表/停电跳闸/风扇路灯等', 0 UNION ALL
    SELECT 7, '土建设施', 'CIVIL', '地砖墙面/台盆便器损坏/吊顶公共设施等', 0
) s
WHERE NOT EXISTS (SELECT 1 FROM `repair_category` c WHERE c.`id` = s.`id` OR c.`code` = s.`code` OR c.`name` = s.`name`);

-- 系统配置默认值（派单权重、RAG 相似度阈值等）
INSERT INTO `system_config` (`config_key`, `config_value`, `description`) VALUES
('dispatch.weight.specialty', '0.4', '派单匹配-专长匹配权重（40分）'),
('dispatch.weight.load', '0.3', '派单匹配-负载均衡权重（30分）'),
('dispatch.weight.distance', '0.2', '派单匹配-区域就近权重（20分）'),
('dispatch.weight.urgency', '0.1', '派单匹配-紧急加权权重（10分）'),
('rag.similarity.threshold', '0.8', 'RAG 检索相似度阈值')
ON DUPLICATE KEY UPDATE
`config_value` = VALUES(`config_value`),
`description` = VALUES(`description`);
