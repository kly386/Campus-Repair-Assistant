-- =====================================================================
-- 安全加固：数据库敏感字段加密列宽 + 盲索引列（可重复执行）
-- 开启 DB_CRYPTO_KEY 后，real_name/phone/email/wx_openid/contact_phone/backup_phone
-- 以 enc:v1:... 密文存储；phone_hash/email_hash/wx_hash 用于登录精确查询。
-- =====================================================================
USE campus_repair;
SET NAMES utf8mb4;

ALTER TABLE `user`
    MODIFY COLUMN `real_name` VARCHAR(255) NOT NULL COMMENT '姓名（开启DB_CRYPTO_KEY后为AES-GCM密文）',
    MODIFY COLUMN `phone` VARCHAR(255) DEFAULT NULL COMMENT '手机号（可加密）',
    MODIFY COLUMN `email` VARCHAR(255) DEFAULT NULL COMMENT '邮箱（可加密）',
    MODIFY COLUMN `wx_openid` VARCHAR(255) DEFAULT NULL COMMENT '微信openid（可加密）';

ALTER TABLE `repair_order`
    MODIFY COLUMN `contact_phone` VARCHAR(255) DEFAULT NULL COMMENT '联系电话（开启DB_CRYPTO_KEY后为AES-GCM密文）',
    MODIFY COLUMN `backup_phone` VARCHAR(255) DEFAULT NULL COMMENT '备用电话（开启DB_CRYPTO_KEY后为AES-GCM密文）';

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD COLUMN `phone_hash` VARCHAR(64) DEFAULT NULL', 'SELECT 1')
            FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND COLUMN_NAME='phone_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD COLUMN `email_hash` VARCHAR(64) DEFAULT NULL', 'SELECT 1')
            FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND COLUMN_NAME='email_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD COLUMN `wx_hash` VARCHAR(64) DEFAULT NULL', 'SELECT 1')
            FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND COLUMN_NAME='wx_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD KEY `idx_user_phone_hash` (`phone_hash`)', 'SELECT 1')
            FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND INDEX_NAME='idx_user_phone_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD KEY `idx_user_email_hash` (`email_hash`)', 'SELECT 1')
            FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND INDEX_NAME='idx_user_email_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SET @sql = (SELECT IF(COUNT(*)=0, 'ALTER TABLE `user` ADD KEY `idx_user_wx_hash` (`wx_hash`)', 'SELECT 1')
            FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='user' AND INDEX_NAME='idx_user_wx_hash');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;

SELECT table_name, column_name, column_type
FROM information_schema.COLUMNS
WHERE table_schema = 'campus_repair'
  AND ((table_name = 'user' AND column_name IN ('real_name','phone','email','wx_openid','phone_hash','email_hash','wx_hash'))
    OR (table_name = 'repair_order' AND column_name IN ('contact_phone', 'backup_phone')));
