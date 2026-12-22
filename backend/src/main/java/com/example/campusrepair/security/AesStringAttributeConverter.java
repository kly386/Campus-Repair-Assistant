package com.example.campusrepair.security;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 数据库敏感字段透明加密（AES-256-GCM）。
 *真正执行converter“透明加密”的组件
 * <p>密文格式 enc:v1:base64(iv + cipher + tag)；未配置 DB_CRYPTO_KEY 时保持明文，
 * 兼容本地开发/旧数据。历史明文数据读取时原样返回，新写入自动加密。</p>
 */
@Converter
public class AesStringAttributeConverter implements AttributeConverter<String, String> {

    public static final String PREFIX = "enc:v1:";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    @Override
    public String convertToDatabaseColumn(String attribute) {
        //以下内容不重复加密
        if (attribute == null || attribute.isBlank() || attribute.startsWith(PREFIX)) {
            return attribute;
        }
        //获取密钥
        String key = resolveKey();
        if (key == null || key.isBlank()) {
            return attribute;
        }
        try {
            //生成随机IV
            byte[] iv = new byte[IV_LENGTH];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, deriveKey(key), new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(attribute.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            //最终密文
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("数据库敏感字段加密失败", e);
        }
    }

    @Override
    //解密方式
    public String convertToEntityAttribute(String dbData) {
        if (dbData == null || !dbData.startsWith(PREFIX)) {
            return dbData;
        }
        String key = resolveKey();
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("数据库存在加密字段但未配置 DB_CRYPTO_KEY");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(dbData.substring(PREFIX.length()));
            if (combined.length <= IV_LENGTH) {
                throw new IllegalArgumentException("密文长度不合法");
            }
            byte[] iv = new byte[IV_LENGTH];
            byte[] cipherText = new byte[combined.length - IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            System.arraycopy(combined, IV_LENGTH, cipherText, 0, cipherText.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            //验证并加密
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(key), new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("数据库敏感字段解密失败", e);
        }
    }

    private String resolveKey() {
        return SecurityKeyHolder.dbCryptoKey();
    }
    //主密钥如何变成 AES 密钥
    private SecretKeySpec deriveKey(String material) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(material.getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(digest, "AES");
    }
}
