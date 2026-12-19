-- =====================================================================
-- 校园快修服务助手 · 完整表结构（整合版）
-- 数据库：MySQL 8.x
-- 作用：一条脚本创建 / 升级到当前代码所需的 29 张表。
--   * 新库：直接执行，创建全部表；
--   * 旧库：CREATE TABLE IF NOT EXISTS 不动已有表，脚本末尾的「旧库补列」
--           会按 information_schema 判断后补齐缺失字段与索引，可重复执行。
-- 说明：项目不使用物理外键，表间关系均为逻辑关联（见字段注释）。
-- 用法（任选其一）：
--   1) 本地 3306：mysql --default-character-set=utf8mb4 -uroot -p < docs/sql/00-schema.sql
--   2) 集群主库 13306：
--      docker cp docs/sql/00-schema.sql mysql-master:/tmp/schema.sql
--      docker exec mysql-master sh -c "mysql --default-character-set=utf8mb4 -uroot -p<密码> < /tmp/schema.sql"
-- =====================================================================

CREATE DATABASE IF NOT EXISTS `campus_repair`
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_0900_ai_ci;

USE `campus_repair`;
SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1. user：用户表（学生 / 维修师傅 / 管理员）
-- ---------------------------------------------------------------------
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
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`),
    UNIQUE KEY `uk_user_student_no` (`student_no`),
    UNIQUE KEY `uk_user_email` (`email`),
    UNIQUE KEY `uk_user_wx_openid` (`wx_openid`),
    KEY `idx_user_phone` (`phone`),
    KEY `idx_user_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

-- ---------------------------------------------------------------------
-- 2. repair_category：故障类别表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `repair_category` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '类别ID',
    `name`         VARCHAR(50)  NOT NULL COMMENT '类别名称',
    `code`         VARCHAR(30)  DEFAULT NULL COMMENT '类别编码: WATER_ELECTRIC/NETWORK/FURNITURE/OTHER',
    `description`  VARCHAR(200) DEFAULT NULL COMMENT '描述',
    `parent_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '父类别ID(逻辑关联本表,支持多级)',
    `is_self_fix`  TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否可自助解决: 1是/0否',
    `is_deleted`   TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否删除: 0正常/1删除',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='故障类别表';

-- ---------------------------------------------------------------------
-- 3. repair_order：报修工单表（核心业务表）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `repair_order` (
    `id`               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '工单ID',
    `order_no`         VARCHAR(32)  NOT NULL COMMENT '工单编号',
    `idempotency_key`  VARCHAR(64)  NOT NULL COMMENT '幂等键(前端生成,防重复提交)',
    `title`            VARCHAR(100) NOT NULL COMMENT '故障标题',
    `description`      TEXT         NOT NULL COMMENT '故障描述(业务必填)',
    `ai_parsed_info`   TEXT         DEFAULT NULL COMMENT 'AI解析的结构化信息(JSON)',
    `ai_confidence`    DECIMAL(4,3) DEFAULT NULL COMMENT 'AI置信度(0~1)',
    `category_id`      BIGINT UNSIGNED DEFAULT NULL COMMENT '故障类别ID',
    `emergency_level`  VARCHAR(20)  NOT NULL DEFAULT 'LOW' COMMENT '紧急度: LOW/MEDIUM/HIGH',
    `student_id`       BIGINT UNSIGNED NOT NULL COMMENT '报修学生ID',
    `building`         VARCHAR(50)  NOT NULL COMMENT '楼栋',
    `room`             VARCHAR(50)  NOT NULL COMMENT '房间号',
    `contact_phone`    VARCHAR(20)  DEFAULT NULL COMMENT '联系电话',
    `backup_phone`     VARCHAR(20)  DEFAULT NULL COMMENT '备用电话',
    `appointment_time` DATETIME     DEFAULT NULL COMMENT '预约上门时间(业务必填)',
    `worker_id`        BIGINT UNSIGNED DEFAULT NULL COMMENT '指派师傅ID(role=WORKER)',
    `status`           VARCHAR(20)  NOT NULL DEFAULT 'SUBMITTED' COMMENT '状态: SUBMITTED/ASSIGNED/ON_THE_WAY/PROCESSING/PENDING_ACCEPT/COMPLETED/CANCELLED/RESCHEDULED',
    `result`           TEXT         DEFAULT NULL COMMENT '维修结论(知识沉淀来源)',
    `assign_score`     DECIMAL(5,2) DEFAULT NULL COMMENT '派单匹配得分(0~100)',
    `assign_reason`    VARCHAR(255) DEFAULT NULL COMMENT '派单决策理由',
    `version`          INT          NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    `is_deleted`       TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否删除: 0正常/1删除',
    `gmt_create`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '提交时间',
    `gmt_modified`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `finish_time`      DATETIME     DEFAULT NULL COMMENT '完成时间(看板统计用)',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_no` (`order_no`),
    UNIQUE KEY `uk_idempotency_key` (`idempotency_key`),
    KEY `idx_student` (`student_id`),
    KEY `idx_worker` (`worker_id`),
    KEY `idx_status` (`status`),
    KEY `idx_category` (`category_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='报修工单表';

-- ---------------------------------------------------------------------
-- 4. repair_order_attachment：工单附件表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `repair_order_attachment` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '附件ID',
    `order_id`     BIGINT UNSIGNED NOT NULL COMMENT '工单ID',
    `file_url`     VARCHAR(500) NOT NULL COMMENT '文件地址',
    `file_type`    VARCHAR(20)  NOT NULL COMMENT '文件类型: IMAGE/VIDEO/OTHER',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_order` (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='工单附件表';

-- ---------------------------------------------------------------------
-- 5. worker_specialty：师傅专长关联表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `worker_specialty` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    `worker_id`    BIGINT UNSIGNED NOT NULL COMMENT '师傅ID(逻辑关联user.id)',
    `category_id`  BIGINT UNSIGNED NOT NULL COMMENT '故障类别ID(逻辑关联repair_category.id)',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_worker_category` (`worker_id`, `category_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='师傅专长关联表';

-- ---------------------------------------------------------------------
-- 6. worker_schedule：维修师傅排班表
-- ---------------------------------------------------------------------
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
    PRIMARY KEY (`id`),
    KEY `idx_worker_date` (`worker_id`, `work_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='维修师傅排班表';

-- ---------------------------------------------------------------------
-- 7. knowledge_base：维修知识库表（RAG 自助诊断）
-- ---------------------------------------------------------------------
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
    PRIMARY KEY (`id`),
    KEY `idx_keyword` (`keyword`),
    KEY `idx_review_status` (`review_status`),
    KEY `idx_category` (`category_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='维修知识库表';

-- ---------------------------------------------------------------------
-- 8. knowledge_history：知识库历史表（支持回滚）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `knowledge_history` (
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '历史ID',
    `knowledge_id`  BIGINT UNSIGNED NOT NULL COMMENT '知识ID(逻辑关联knowledge_base.id)',
    `title`         VARCHAR(100) DEFAULT NULL COMMENT '标题',
    `question`      VARCHAR(255) NOT NULL COMMENT '问题',
    `answer`        TEXT         NOT NULL COMMENT '答案',
    `review_status` VARCHAR(20)  NOT NULL COMMENT '审核状态',
    `operator_id`   BIGINT UNSIGNED NOT NULL COMMENT '操作人ID(逻辑关联user.id)',
    `gmt_create`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_knowledge` (`knowledge_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='知识库历史表';

-- ---------------------------------------------------------------------
-- 9. diagnosis_session：自助诊断会话表（RAG 问答记录）
-- ---------------------------------------------------------------------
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
    PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`),
    KEY `idx_kb` (`matched_kb_id`),
    KEY `idx_conversation` (`conversation_id`, `user_id`, `gmt_create`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自助诊断会话表';

-- ---------------------------------------------------------------------
-- 10. order_status_log：工单状态流转日志表
-- ---------------------------------------------------------------------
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
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_request` (`order_id`, `request_key`),
    KEY `idx_order` (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='工单状态流转日志表';

-- ---------------------------------------------------------------------
-- 11. assignment：派单记录表（记录每次派单尝试）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `assignment` (
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '派单ID',
    `order_id`      BIGINT UNSIGNED NOT NULL COMMENT '工单ID(逻辑关联repair_order.id)',
    `worker_id`     BIGINT UNSIGNED NOT NULL COMMENT '师傅ID(逻辑关联user.id)',
    `assign_score`  DECIMAL(5,2) NOT NULL COMMENT '匹配得分(0~100)',
    `assign_reason` VARCHAR(255) DEFAULT NULL COMMENT '决策理由',
    `is_success`    TINYINT(1) UNSIGNED NOT NULL DEFAULT 1 COMMENT '是否派单成功: 1成功/0失败',
    `gmt_create`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '派单时间',
    `gmt_modified`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_order` (`order_id`),
    KEY `idx_worker` (`worker_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='派单记录表';

-- ---------------------------------------------------------------------
-- 12. order_evaluation：服务评价表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `order_evaluation` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '评价ID',
    `order_id`     BIGINT UNSIGNED NOT NULL COMMENT '工单ID(一单一评)',
    `student_id`   BIGINT UNSIGNED NOT NULL COMMENT '评价学生ID',
    `worker_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '被评师傅ID',
    `score`        TINYINT UNSIGNED NOT NULL COMMENT '评分(1-5)',
    `comment`      VARCHAR(500) DEFAULT NULL COMMENT '评价内容',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '评价时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_id` (`order_id`),
    KEY `idx_worker` (`worker_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='服务评价表';

-- ---------------------------------------------------------------------
-- 13. notification：通知消息表
-- ---------------------------------------------------------------------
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
    PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='通知消息表';

-- ---------------------------------------------------------------------
-- 14. audit_log：操作日志表（管理员关键操作审计）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `audit_log` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '日志ID',
    `user_id`      BIGINT UNSIGNED NOT NULL COMMENT '操作人ID(逻辑关联user.id)',
    `operation`    VARCHAR(200) NOT NULL COMMENT '操作描述',
    `method`       VARCHAR(10)  DEFAULT NULL COMMENT '请求方法: GET/POST/PUT/DELETE',
    `params`       TEXT         DEFAULT NULL COMMENT '请求参数(JSON)',
    `ip`           VARCHAR(50)  DEFAULT NULL COMMENT '操作IP',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '操作时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='操作日志表';

-- ---------------------------------------------------------------------
-- 15. system_config：系统配置表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `system_config` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '配置ID',
    `config_key`   VARCHAR(100) NOT NULL COMMENT '配置键',
    `config_value` VARCHAR(500) NOT NULL COMMENT '配置值',
    `description`  VARCHAR(200) DEFAULT NULL COMMENT '描述',
    `gmt_create`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `gmt_modified` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_config_key` (`config_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统配置表';

-- ---------------------------------------------------------------------
-- 16. file_object：文件对象元数据表（MinIO 文件服务）
-- ---------------------------------------------------------------------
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
    PRIMARY KEY (`id`),
    KEY `idx_order_id` (`order_id`),
    KEY `idx_upload_id` (`upload_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文件对象元数据表';

-- ---------------------------------------------------------------------
-- 17. ai_usage_log：AI 调用用量统计表
-- ---------------------------------------------------------------------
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
    PRIMARY KEY (`id`),
    KEY `idx_ai_caller_time` (`caller`, `gmt_create`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='AI调用用量统计表';

-- ---------------------------------------------------------------------
-- 18. role：RBAC 角色表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `role` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '角色ID',
    `code`         VARCHAR(50)  NOT NULL COMMENT '角色编码: ADMIN/STUDENT/WORKER',
    `name`         VARCHAR(50)  NOT NULL COMMENT '角色名称',
    `description`  VARCHAR(200) DEFAULT NULL COMMENT '角色描述',
    `is_deleted`   TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否删除',
    `gmt_create`   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `gmt_modified` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_role_code` (`code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='RBAC角色表';

-- ---------------------------------------------------------------------
-- 19. permission：RBAC 权限表（MENU/API/BUTTON 共享同一权限标识）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `permission` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '权限ID',
    `code`         VARCHAR(100) NOT NULL COMMENT '权限标识，如 order:create',
    `name`         VARCHAR(50)  NOT NULL COMMENT '权限名称',
    `type`         VARCHAR(20)  NOT NULL COMMENT '类型: MENU/API/BUTTON',
    `parent_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '父权限ID(菜单树)',
    `route_path`   VARCHAR(200) DEFAULT NULL COMMENT '前端路由路径',
    `component`    VARCHAR(200) DEFAULT NULL COMMENT '前端组件名',
    `api_path`     VARCHAR(200) DEFAULT NULL COMMENT '后端接口路径',
    `http_method`  VARCHAR(10)  DEFAULT NULL COMMENT 'HTTP方法',
    `icon`         VARCHAR(50)  DEFAULT NULL COMMENT '菜单图标',
    `sort_no`      INT NOT NULL DEFAULT 0 COMMENT '排序号',
    `is_deleted`   TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否删除',
    `gmt_create`   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `gmt_modified` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_permission_code` (`code`),
    KEY `idx_permission_parent` (`parent_id`),
    KEY `idx_permission_type` (`type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='RBAC权限表';

-- ---------------------------------------------------------------------
-- 20. user_role：用户-角色关联表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `user_role` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `user_id`      BIGINT UNSIGNED NOT NULL COMMENT '用户ID',
    `role_id`      BIGINT UNSIGNED NOT NULL COMMENT '角色ID',
    `gmt_create`   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_role` (`user_id`, `role_id`),
    KEY `idx_user_role_role` (`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户角色关联表';

-- ---------------------------------------------------------------------
-- 21. role_permission：角色-权限关联表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `role_permission` (
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `role_id`       BIGINT UNSIGNED NOT NULL COMMENT '角色ID',
    `permission_id` BIGINT UNSIGNED NOT NULL COMMENT '权限ID',
    `gmt_create`    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_role_permission` (`role_id`, `permission_id`),
    KEY `idx_role_permission_permission` (`permission_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色权限关联表';

-- ---------------------------------------------------------------------
-- 22. auth_session：登录会话表（刷新 Token 轮换与主动吊销）
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `auth_session` (
    `id`                 VARCHAR(36) NOT NULL COMMENT '会话ID(sid)',
    `user_id`            BIGINT UNSIGNED NOT NULL COMMENT '用户ID',
    `access_jti`         VARCHAR(64) NOT NULL COMMENT '当前access Token jti',
    `refresh_jti`        VARCHAR(64) NOT NULL COMMENT '当前refresh Token jti',
    `access_expires_at`  DATETIME NOT NULL COMMENT 'access Token过期时间',
    `refresh_expires_at` DATETIME NOT NULL COMMENT 'refresh Token过期时间',
    `client_fingerprint` VARCHAR(64) NOT NULL COMMENT '客户端指纹',
    `ip`                 VARCHAR(50) DEFAULT NULL COMMENT '登录IP',
    `user_agent`         VARCHAR(500) DEFAULT NULL COMMENT '终端UA',
    `revoked_at`         DATETIME DEFAULT NULL COMMENT '吊销时间',
    `revoked_reason`     VARCHAR(100) DEFAULT NULL COMMENT '吊销原因',
    `gmt_create`         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `gmt_modified`       DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_session_user` (`user_id`),
    KEY `idx_session_refresh_expire` (`refresh_expires_at`),
    KEY `idx_session_revoked` (`revoked_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='JWT登录会话与吊销表';

-- ---------------------------------------------------------------------
-- 23. login_record：登录审计记录表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `login_record` (
    `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `user_id`            BIGINT UNSIGNED DEFAULT NULL COMMENT '用户ID(账号不存在时为空)',
    `login_type`         VARCHAR(20) NOT NULL COMMENT 'PASSWORD/SMS/EMAIL/WECHAT/REFRESH',
    `identifier`         VARCHAR(100) DEFAULT NULL COMMENT '用户名/手机号/邮箱',
    `ip`                 VARCHAR(50) DEFAULT NULL,
    `user_agent`         VARCHAR(500) DEFAULT NULL,
    `client_fingerprint` VARCHAR(64) DEFAULT NULL,
    `success`            TINYINT(1) NOT NULL COMMENT '是否成功',
    `failure_reason`     VARCHAR(200) DEFAULT NULL,
    `gmt_create`         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_login_user_time` (`user_id`, `gmt_create`),
    KEY `idx_login_ip_time` (`ip`, `gmt_create`),
    KEY `idx_login_type_time` (`login_type`, `gmt_create`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='登录审计记录表';

-- ---------------------------------------------------------------------
-- 24. login_lock：账号登录锁定表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `login_lock` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `user_id`         BIGINT UNSIGNED NOT NULL COMMENT '用户ID',
    `lock_type`       VARCHAR(30) NOT NULL DEFAULT 'PASSWORD' COMMENT '锁定类型',
    `status`          VARCHAR(20) NOT NULL DEFAULT 'FAILING' COMMENT 'FAILING/ACTIVE/RELEASED',
    `fail_count`      INT NOT NULL DEFAULT 0 COMMENT '连续失败次数',
    `first_failed_at` DATETIME DEFAULT NULL COMMENT '首次失败时间',
    `locked_at`       DATETIME DEFAULT NULL COMMENT '锁定时间',
    `unlock_at`       DATETIME DEFAULT NULL COMMENT '解锁时间',
    `released_at`     DATETIME DEFAULT NULL COMMENT '解锁时间',
    `release_reason`  VARCHAR(200) DEFAULT NULL COMMENT '解锁原因',
    `gmt_create`      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `gmt_modified`    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_lock_type` (`user_id`, `lock_type`),
    KEY `idx_lock_status_unlock` (`status`, `unlock_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账号登录锁定表';

-- ---------------------------------------------------------------------
-- 25. auth_audit_log：鉴权与权限变更审计日志表
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `auth_audit_log` (
    `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `event_type`     VARCHAR(50) NOT NULL COMMENT 'ACCOUNT_LOCKED/UNLOCKED/USER_ROLE_CHANGED等',
    `operator_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '操作人ID(系统内操作为空)',
    `target_user_id` BIGINT UNSIGNED DEFAULT NULL COMMENT '目标用户ID',
    `target_id`      BIGINT UNSIGNED DEFAULT NULL COMMENT '目标角色/权限/锁定记录ID',
    `detail`         VARCHAR(1000) DEFAULT NULL COMMENT '事件详情',
    `ip`             VARCHAR(50) DEFAULT NULL,
    `gmt_create`     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_audit_event_time` (`event_type`, `gmt_create`),
    KEY `idx_audit_target_user` (`target_user_id`, `gmt_create`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='鉴权与权限变更审计日志表';

-- ---------------------------------------------------------------------
-- 26. track_event：用户行为埋点明细（旁路，只追加）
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
-- 27. user_profile：用户画像实时特征快照（定时落库）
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
-- 28. stream_window_stat：Flink 窗口聚合结果（旁路）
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
-- 29. stream_timeout_alert：Flink 工单超时预警（旁路）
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

-- =====================================================================
-- 旧库补列 / 补索引（幂等；新库执行时全部跳过）
-- 只补「代码实体已映射、早期 init.sql 没有」的字段。
-- =====================================================================

SET @db := DATABASE();

-- user：学号
SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND COLUMN_NAME='student_no'),
    'SELECT 1',
    "ALTER TABLE `user` ADD COLUMN `student_no` VARCHAR(30) DEFAULT NULL COMMENT '学号(学生唯一)' AFTER `username`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND INDEX_NAME='uk_user_student_no'),
    'SELECT 1',
    "ALTER TABLE `user` ADD UNIQUE KEY `uk_user_student_no` (`student_no`)"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- user：邮箱 / 微信 / 账号状态 / Token 版本 / 最后登录
SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND COLUMN_NAME='email'),
    'SELECT 1',
    "ALTER TABLE `user` ADD COLUMN `email` VARCHAR(100) DEFAULT NULL COMMENT '邮箱(邮箱验证码登录)' AFTER `phone`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND COLUMN_NAME='wx_openid'),
    'SELECT 1',
    "ALTER TABLE `user` ADD COLUMN `wx_openid` VARCHAR(64) DEFAULT NULL COMMENT '微信openid(扫码登录)' AFTER `email`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND COLUMN_NAME='status'),
    'SELECT 1',
    "ALTER TABLE `user` ADD COLUMN `status` VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '账号状态: ACTIVE/LOCKED/DISABLED' AFTER `wx_openid`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND COLUMN_NAME='token_version'),
    'SELECT 1',
    "ALTER TABLE `user` ADD COLUMN `token_version` BIGINT NOT NULL DEFAULT 0 COMMENT '全局Token版本(预留一次性吊销)' AFTER `status`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND COLUMN_NAME='last_login_at'),
    'SELECT 1',
    "ALTER TABLE `user` ADD COLUMN `last_login_at` DATETIME DEFAULT NULL COMMENT '最后登录时间' AFTER `room`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND INDEX_NAME='uk_user_email'),
    'SELECT 1',
    "ALTER TABLE `user` ADD UNIQUE KEY `uk_user_email` (`email`)"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND INDEX_NAME='uk_user_wx_openid'),
    'SELECT 1',
    "ALTER TABLE `user` ADD UNIQUE KEY `uk_user_wx_openid` (`wx_openid`)"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND INDEX_NAME='idx_user_phone'),
    'SELECT 1',
    "ALTER TABLE `user` ADD KEY `idx_user_phone` (`phone`)"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='user' AND INDEX_NAME='idx_user_status'),
    'SELECT 1',
    "ALTER TABLE `user` ADD KEY `idx_user_status` (`status`)"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- repair_order：联系电话 / 备用电话 / 完成时间
SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='repair_order' AND COLUMN_NAME='contact_phone'),
    'SELECT 1',
    "ALTER TABLE `repair_order` ADD COLUMN `contact_phone` VARCHAR(20) DEFAULT NULL COMMENT '联系电话' AFTER `room`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='repair_order' AND COLUMN_NAME='backup_phone'),
    'SELECT 1',
    "ALTER TABLE `repair_order` ADD COLUMN `backup_phone` VARCHAR(20) DEFAULT NULL COMMENT '备用电话' AFTER `contact_phone`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='repair_order' AND COLUMN_NAME='finish_time'),
    'SELECT 1',
    "ALTER TABLE `repair_order` ADD COLUMN `finish_time` DATETIME DEFAULT NULL COMMENT '完成时间(看板统计用)'"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- order_status_log：状态流转幂等键（旧库最常缺这一列）
SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='order_status_log' AND COLUMN_NAME='request_key'),
    'SELECT 1',
    "ALTER TABLE `order_status_log` ADD COLUMN `request_key` VARCHAR(64) DEFAULT NULL COMMENT '状态流转幂等键' AFTER `remark`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='order_status_log' AND INDEX_NAME='uk_order_request'),
    'SELECT 1',
    "ALTER TABLE `order_status_log` ADD UNIQUE KEY `uk_order_request` (`order_id`, `request_key`)"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- diagnosis_session：多轮对话 / 紧急等级 / 主动中止 / is_solved 可空
SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='diagnosis_session' AND COLUMN_NAME='conversation_id'),
    'SELECT 1',
    "ALTER TABLE `diagnosis_session` ADD COLUMN `conversation_id` VARCHAR(64) DEFAULT NULL COMMENT '多轮对话ID(前端生成,同一对话共用)' AFTER `user_id`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='diagnosis_session' AND COLUMN_NAME='emergency_level'),
    'SELECT 1',
    "ALTER TABLE `diagnosis_session` ADD COLUMN `emergency_level` VARCHAR(16) DEFAULT 'NORMAL' COMMENT '诊断结论紧急等级: HIGH/NORMAL' AFTER `matched_kb_id`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='diagnosis_session' AND COLUMN_NAME='aborted'),
    'SELECT 1',
    "ALTER TABLE `diagnosis_session` ADD COLUMN `aborted` TINYINT(1) UNSIGNED NOT NULL DEFAULT 0 COMMENT '用户是否主动中止: 0正常/1点停止或断链' AFTER `is_solved`"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='diagnosis_session'
          AND COLUMN_NAME='is_solved' AND IS_NULLABLE='YES'),
    'SELECT 1',
    "ALTER TABLE `diagnosis_session` MODIFY COLUMN `is_solved` TINYINT(1) UNSIGNED DEFAULT NULL COMMENT '是否自助解决: NULL未反馈/0未解决/1已解决'"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='diagnosis_session' AND INDEX_NAME='idx_conversation'),
    'SELECT 1',
    "ALTER TABLE `diagnosis_session` ADD KEY `idx_conversation` (`conversation_id`, `user_id`, `gmt_create`)"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- order_evaluation：被评师傅索引（评价统计用）
SET @ddl := (SELECT IF(EXISTS(SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA=@db AND TABLE_NAME='order_evaluation' AND INDEX_NAME='idx_worker'),
    'SELECT 1',
    "ALTER TABLE `order_evaluation` ADD KEY `idx_worker` (`worker_id`)"));
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 校验：输出当前表数量（应为 29）
SELECT COUNT(*) AS table_count
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE';
