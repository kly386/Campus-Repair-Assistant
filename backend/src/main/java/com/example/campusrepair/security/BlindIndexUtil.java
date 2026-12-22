package com.example.campusrepair.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**给敏感字段生成盲索引
 * 盲索引（HMAC-SHA256）：用于加密字段的精确查询。
 * 同一明文 + 同一密钥得到同一索引，但无法从索引反推明文。
 */
public final class BlindIndexUtil {

    private BlindIndexUtil() {
    }

    public static String hmac(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String key = resolveKey();
        if (key == null || key.isBlank()) {
            return null;
        }
        try {
            byte[] keyBytes = MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8));
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keyBytes, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("盲索引计算失败", e);
        }
    }
   //获取密钥
    private static String resolveKey() {
        return SecurityKeyHolder.dbCryptoKey();
    }
}
