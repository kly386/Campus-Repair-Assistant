package com.example.campusrepair.config;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 安全字段结构自检：旧库启动时自动补齐加密列/盲索引列，避免必须手工迁移才能启动。
 * 失败只记录告警，不阻塞应用启动。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SecuritySchemaInitializer {

    private final JdbcTemplate jdbcTemplate;

    @PostConstruct
    public void init() {
        try {
            ensureColumn("user", "real_name", "VARCHAR(255) NOT NULL DEFAULT ''");
            ensureColumn("user", "phone", "VARCHAR(255) DEFAULT NULL");
            ensureColumn("user", "email", "VARCHAR(255) DEFAULT NULL");
            ensureColumn("user", "wx_openid", "VARCHAR(255) DEFAULT NULL");
            ensureColumn("user", "phone_hash", "VARCHAR(64) DEFAULT NULL");
            ensureColumn("user", "email_hash", "VARCHAR(64) DEFAULT NULL");
            ensureColumn("user", "wx_hash", "VARCHAR(64) DEFAULT NULL");
            ensureColumn("repair_order", "contact_phone", "VARCHAR(255) DEFAULT NULL");
            ensureColumn("repair_order", "backup_phone", "VARCHAR(255) DEFAULT NULL");
            ensureIndex("user", "idx_user_phone_hash", "phone_hash");
            ensureIndex("user", "idx_user_email_hash", "email_hash");
            ensureIndex("user", "idx_user_wx_hash", "wx_hash");
        } catch (Exception e) {
            log.warn("[SECURITY] 安全加密列自检失败（不影响启动，但开启 DB_CRYPTO_KEY 前请执行 security-encryption-patch.sql）: {}",
                    e.getMessage());
        }
    }

    private void ensureColumn(String table, String column, String definition) {
        Integer exists = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?
                """, Integer.class, table, column);
        if (exists != null && exists == 0) {
            jdbcTemplate.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + definition);
            log.info("[SECURITY] 已自动补充列 {}.{}", table, column);
            return;
        }
        if (definition.startsWith("VARCHAR(255)")) {
            Integer length = jdbcTemplate.queryForObject("""
                    SELECT CHARACTER_MAXIMUM_LENGTH FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?
                    """, Integer.class, table, column);
            if (length != null && length < 255) {
                jdbcTemplate.execute("ALTER TABLE `" + table + "` MODIFY COLUMN `" + column + "` " + definition);
                log.info("[SECURITY] 已扩展列宽 {}.{} -> 255", table, column);
            }
        }
    }

    private void ensureIndex(String table, String indexName, String column) {
        Integer exists = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?
                """, Integer.class, table, indexName);
        if (exists != null && exists == 0) {
            jdbcTemplate.execute("ALTER TABLE `" + table + "` ADD KEY `" + indexName + "` (`" + column + "`)");
        }
    }
}
