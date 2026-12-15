package com.example.campusrepair.config;

import com.example.campusrepair.security.SecurityKeyHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 把配置文件中的 app.db.crypto.key 注入静态持有器，供非 Spring 管理的 JPA Converter 使用。 */
@Slf4j
@Component
public class SecurityKeyConfig {

    public SecurityKeyConfig(@Value("${app.db.crypto.key:${DB_CRYPTO_KEY:}}") String dbCryptoKey) {
        SecurityKeyHolder.setDbCryptoKey(dbCryptoKey);
        if (dbCryptoKey == null || dbCryptoKey.isBlank()) {
            log.info("[SECURITY] 未配置 DB_CRYPTO_KEY，数据库敏感字段保持明文兼容模式");
        } else {
            log.info("[SECURITY] 数据库敏感字段加密/盲索引已启用");
        }
    }
}
