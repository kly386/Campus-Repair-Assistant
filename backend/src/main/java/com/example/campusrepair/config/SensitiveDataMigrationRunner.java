package com.example.campusrepair.config;

import com.example.campusrepair.security.AesStringAttributeConverter;
import com.example.campusrepair.security.BlindIndexUtil;
import com.example.campusrepair.security.SecurityKeyHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCrypt;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 启动时迁移历史明文数据：
 * 1) 已配置 DB_CRYPTO_KEY 时，把 user / repair_order 表中遗留的明文敏感字段加密并补齐盲索引；
 * 2) 把遗留明文密码升级为 BCrypt，避免演示账号长期以明文保存
 * 1. 把用户表中的敏感字段加密，并补齐盲索引；
 * 2. 把报修工单中的联系电话加密；
 * 3. 把遗留的明文密码转换成 BCrypt。
 * 已加密字段不会重复加密，失败只告警不阻塞启动。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SensitiveDataMigrationRunner implements ApplicationRunner {

    private static final Pattern BCRYPT_PATTERN = Pattern.compile("^\\$2[aby]\\$\\d{2}\\$.*");

    private final JdbcTemplate jdbcTemplate;

    @Value("${app.db.crypto.key:${DB_CRYPTO_KEY:}}")
    private String dbCryptoKey;

    @Value("${app.security.data-migration-enabled:true}")
    private boolean migrationEnabled;

    @Override
    public void run(ApplicationArguments args) {
        if (!migrationEnabled) {
            return;
        }
        migratePasswords();
        if (dbCryptoKey == null || dbCryptoKey.isBlank()) {
            log.info("[SECURITY] 未配置 DB_CRYPTO_KEY，跳过历史敏感字段加密迁移");
            return;
        }
        SecurityKeyHolder.setDbCryptoKey(dbCryptoKey);
        AesStringAttributeConverter converter = new AesStringAttributeConverter();
        try {
            int users = migrateUsers(converter);
            int orders = migrateOrders(converter);
            if (users > 0 || orders > 0) {
                log.info("[SECURITY] 历史敏感字段迁移完成：user={} 行，repair_order={} 行", users, orders);
            }
        } catch (Exception e) {
            log.warn("[SECURITY] 历史敏感字段迁移失败（不影响启动）: {}", e.getMessage());
        }
    }

    private int migrateUsers(AesStringAttributeConverter converter) {
        //用户表迁移
        List<UserRow> rows = jdbcTemplate.query(
                "SELECT id, real_name, phone, email, wx_openid, phone_hash, email_hash, wx_hash FROM `user`",
                (rs, rowNum) -> new UserRow(
                        rs.getLong("id"),
                        rs.getString("real_name"),
                        rs.getString("phone"),
                        rs.getString("email"),
                        rs.getString("wx_openid"),
                        rs.getString("phone_hash"),
                        rs.getString("email_hash"),
                        rs.getString("wx_hash")));
        int changed = 0;
        for (UserRow row : rows) {
            try {
                String realName = encryptIfNeeded(row.realName(), converter);
                String phonePlain = converter.convertToEntityAttribute(row.phone());
                String phone = encryptIfNeeded(row.phone(), converter);
                String emailPlain = converter.convertToEntityAttribute(row.email());
                String email = encryptIfNeeded(row.email(), converter);
                String wxPlain = converter.convertToEntityAttribute(row.wxOpenid());
                String wxOpenid = encryptIfNeeded(row.wxOpenid(), converter);
                String phoneHash = BlindIndexUtil.hmac(trim(phonePlain));
                String emailHash = BlindIndexUtil.hmac(
                        emailPlain == null ? null : emailPlain.trim().toLowerCase());
                String wxHash = BlindIndexUtil.hmac(trim(wxPlain));
                if (Objects.equals(row.realName(), realName)
                        && Objects.equals(row.phone(), phone)
                        && Objects.equals(row.email(), email)
                        && Objects.equals(row.wxOpenid(), wxOpenid)
                        && Objects.equals(row.phoneHash(), phoneHash)
                        && Objects.equals(row.emailHash(), emailHash)
                        && Objects.equals(row.wxHash(), wxHash)) {
                    continue;
                }
                jdbcTemplate.update("""
                        UPDATE `user`
                        SET real_name = ?, phone = ?, email = ?, wx_openid = ?,
                            phone_hash = ?, email_hash = ?, wx_hash = ?
                        WHERE id = ?
                        """, realName, phone, email, wxOpenid, phoneHash, emailHash, wxHash, row.id());
                changed++;
            } catch (Exception e) {
                log.warn("[SECURITY] 用户 {} 敏感字段迁移跳过: {}", row.id(), e.getMessage());
            }
        }
        return changed;
    }

    private int migrateOrders(AesStringAttributeConverter converter) {
        List<OrderRow> rows = jdbcTemplate.query(
                //工单表迁移
                "SELECT id, contact_phone, backup_phone FROM repair_order",
                (rs, rowNum) -> new OrderRow(
                        rs.getLong("id"),
                        rs.getString("contact_phone"),
                        rs.getString("backup_phone")));
        int changed = 0;
        for (OrderRow row : rows) {
            try {
                String contactPhone = encryptIfNeeded(row.contactPhone(), converter);
                String backupPhone = encryptIfNeeded(row.backupPhone(), converter);
                if (Objects.equals(row.contactPhone(), contactPhone)
                        && Objects.equals(row.backupPhone(), backupPhone)) {
                    continue;
                }
                jdbcTemplate.update("""
                        UPDATE repair_order
                        SET contact_phone = ?, backup_phone = ?
                        WHERE id = ?
                        """, contactPhone, backupPhone, row.id());
                changed++;
            } catch (Exception e) {
                log.warn("[SECURITY] 工单 {} 联系电话迁移跳过: {}", row.id(), e.getMessage());
            }
        }
        return changed;
    }

    private void migratePasswords() {
        List<PasswordRow> rows = jdbcTemplate.query(
                "SELECT id, password FROM `user` WHERE password IS NOT NULL AND password <> ''",
                (rs, rowNum) -> new PasswordRow(rs.getLong("id"), rs.getString("password")));
        int changed = 0;
        for (PasswordRow row : rows) {
            if (BCRYPT_PATTERN.matcher(row.password()).matches()) {
                continue;
            }
            try {
                String hashed = BCrypt.hashpw(row.password(), BCrypt.gensalt());
                jdbcTemplate.update("UPDATE `user` SET password = ? WHERE id = ?", hashed, row.id());
                changed++;
            } catch (Exception e) {
                log.warn("[SECURITY] 用户 {} 明文密码升级失败: {}", row.id(), e.getMessage());
            }
        }
        if (changed > 0) {
            log.info("[SECURITY] 已将 {} 个遗留明文密码升级为 BCrypt", changed);
        }
    }

    private String encryptIfNeeded(String dbValue, AesStringAttributeConverter converter) {
        if (dbValue == null || dbValue.isBlank()
                || dbValue.startsWith(AesStringAttributeConverter.PREFIX)) {
            return dbValue;
        }
        return converter.convertToDatabaseColumn(dbValue);
    }

    private String trim(String value) {
        return value == null ? null : value.trim();
    }

    private record UserRow(Long id, String realName, String phone, String email, String wxOpenid,
                           String phoneHash, String emailHash, String wxHash) {
    }

    private record OrderRow(Long id, String contactPhone, String backupPhone) {
    }

    private record PasswordRow(Long id, String password) {
    }
}
