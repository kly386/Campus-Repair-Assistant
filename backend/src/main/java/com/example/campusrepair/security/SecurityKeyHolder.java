package com.example.campusrepair.security;

/** 运行时数据库加密/盲索引密钥容器，由 Spring 配置注入后供 JPA Converter 与工具类读取。 */
public final class SecurityKeyHolder {

    private static volatile String dbCryptoKey;

    private SecurityKeyHolder() {
    }

    public static void setDbCryptoKey(String key) {
        dbCryptoKey = key;
    }

    public static String dbCryptoKey() {
        String key = System.getProperty("app.db.crypto.key");
        if (key == null || key.isBlank()) {
            key = System.getenv("DB_CRYPTO_KEY");
        }
        if (key == null || key.isBlank()) {
            key = dbCryptoKey;
        }
        return key;
    }
}
