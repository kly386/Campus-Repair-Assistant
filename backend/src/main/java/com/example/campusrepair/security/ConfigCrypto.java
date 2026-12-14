package com.example.campusrepair.security;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 配置项加解密工具：AES-256-GCM，密文格式 ENC(v1:base64(iv + cipher + tag))。
 *
 * <p>密钥不写进代码，由环境变量 CONFIG_ENC_KEY 提供；任意字符串会经 SHA-256 派生为 32 字节密钥。</p>
 */
public final class ConfigCrypto {

    private static final String PREFIX = "ENC(";
    private static final String SUFFIX = ")";
    private static final String VERSION_PREFIX = "v1:";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private ConfigCrypto() {
    }

    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX) && value.endsWith(SUFFIX)
                && value.length() > PREFIX.length() + SUFFIX.length();
    }

    public static String encrypt(String plainText, String keyMaterial) {
        if (plainText == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(keyMaterial), new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return PREFIX + VERSION_PREFIX + Base64.getEncoder().encodeToString(combined) + SUFFIX;
        } catch (Exception e) {
            throw new IllegalStateException("配置加密失败: " + e.getMessage(), e);
        }
    }

    public static String decrypt(String encoded, String keyMaterial) {
        if (!isEncrypted(encoded)) {
            return encoded;
        }
        String body = encoded.substring(PREFIX.length(), encoded.length() - SUFFIX.length());
        if (!body.startsWith(VERSION_PREFIX)) {
            throw new IllegalStateException("不支持的配置密文版本");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(body.substring(VERSION_PREFIX.length()));
            if (combined.length <= IV_LENGTH) {
                throw new IllegalArgumentException("密文长度不合法");
            }
            byte[] iv = new byte[IV_LENGTH];
            byte[] cipherText = new byte[combined.length - IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            System.arraycopy(combined, IV_LENGTH, cipherText, 0, cipherText.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(keyMaterial), new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("配置解密失败（请检查 CONFIG_ENC_KEY 是否正确）: " + e.getMessage(), e);
        }
    }

    private static SecretKeySpec key(String keyMaterial) throws Exception {
        if (keyMaterial == null || keyMaterial.isBlank()) {
            throw new IllegalStateException("未配置 CONFIG_ENC_KEY，无法加解密 ENC(...) 配置");
        }
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(keyMaterial.getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(digest, "AES");
    }

    /** 命令行工具：encrypt/decrypt <明文或密文> <密钥>，便于把 application.properties 中的明文生成 ENC(...)。 */
    public static void main(String[] args) {
        if (args == null || args.length < 3) {
            System.out.println("用法: ConfigCrypto encrypt|decrypt <value> <key>");
            return;
        }
        if ("encrypt".equalsIgnoreCase(args[0])) {
            System.out.println(encrypt(args[1], args[2]));
        } else if ("decrypt".equalsIgnoreCase(args[0])) {
            System.out.println(decrypt(args[1], args[2]));
        } else {
            System.out.println("仅支持 encrypt 或 decrypt");
        }
    }
}
