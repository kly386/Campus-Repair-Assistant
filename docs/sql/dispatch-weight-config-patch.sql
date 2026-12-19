-- =====================================================================
-- 调度评分权重配置补丁（开璐瑶 2026-12-14 / P1）
--
-- 背景：原评分模型把 40/30/20/10 写在 Java 代码里，改权重必须重新打包。
-- 现在四项分值统一从 system_config 读取，config_value 使用 0~1 的占比，
-- 修改后下一次自动派单立即生效（无需重启）。
--
-- 执行方式（主库执行一次，从库自动复制）：
--   docker cp docs/sql/dispatch-weight-config-patch.sql mysql-master:/tmp/w.sql
--   docker exec -i mysql-master sh -c "mysql --default-character-set=utf8mb4 -uroot -p*** campus_repair < /tmp/w.sql"
--
-- 脚本可重复执行；会覆盖这四项的 config_value 为当前标准默认值。
-- =====================================================================
USE campus_repair;

INSERT INTO `system_config` (`config_key`, `config_value`, `description`) VALUES
    ('dispatch.weight.specialty', '0.4', '派单匹配-专长匹配权重（40分）'),
    ('dispatch.weight.load',      '0.3', '派单匹配-负载均衡权重（30分）'),
    ('dispatch.weight.distance',  '0.2', '派单匹配-区域就近权重（20分）'),
    ('dispatch.weight.urgency',   '0.1', '派单匹配-紧急加权权重（10分）')
ON DUPLICATE KEY UPDATE
    `config_value` = VALUES(`config_value`),
    `description`  = VALUES(`description`);

-- 校验输出
SELECT `config_key`, `config_value`, `description` FROM `system_config`
WHERE `config_key` LIKE 'dispatch.weight.%'
ORDER BY `config_key`;
