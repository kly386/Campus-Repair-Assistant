-- =====================================================================
-- 学生学号（唯一）：user 表新增 student_no 字段 + 唯一索引
-- 说明：可重复执行；非学生账号该字段为 NULL（MySQL 唯一索引允许多个 NULL）。
-- 务必在「重启后端前」执行本脚本，否则 User 实体映射新字段会导致查询报错。
-- =====================================================================
USE campus_repair;
SET NAMES utf8mb4;

DROP PROCEDURE IF EXISTS `patch_user_student_no`;
DELIMITER $$
CREATE PROCEDURE `patch_user_student_no`()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user' AND COLUMN_NAME = 'student_no'
    ) THEN
        ALTER TABLE `user`
            ADD COLUMN `student_no` VARCHAR(30) DEFAULT NULL COMMENT '学号(学生唯一)' AFTER `username`;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.STATISTICS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user' AND INDEX_NAME = 'uk_user_student_no'
    ) THEN
        ALTER TABLE `user` ADD UNIQUE KEY `uk_user_student_no` (`student_no`);
    END IF;
END$$
DELIMITER ;

CALL `patch_user_student_no`();
DROP PROCEDURE IF EXISTS `patch_user_student_no`;

-- 校验输出
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user' AND COLUMN_NAME = 'student_no';
