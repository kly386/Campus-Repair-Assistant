package com.example.campusrepair.security;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 正在实现加解密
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
    //判断是否是密文
    public static boolean isEncrypted(String value) {
        //是否是空值 是否以ENC( 开头 )结尾
        return value != null && value.startsWith(PREFIX) && value.endsWith(SUFFIX)
                && value.length() > PREFIX.length() + SUFFIX.length();
    }
    //把明文变成密文
    public static String encrypt(String plainText, String keyMaterial) {
        if (plainText == null) {
            return null;
        }

        try {
            //生成随机12位iv
            byte[] iv = new byte[IV_LENGTH];
            new SecureRandom().nextBytes(iv);
            //取得 AES-GCM 加密器。
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(keyMaterial), new GCMParameterSpec(TAG_BITS, iv));
            //把密码文字按 UTF-8 转成字节，再执行加密。
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            //拼接v1（12字节） + 密文 + tag
            byte[] combined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            //包装成ENC格式
            return PREFIX + VERSION_PREFIX + Base64.getEncoder().encodeToString(combined) + SUFFIX;
        } catch (Exception e) {
            throw new IllegalStateException("配置加密失败: " + e.getMessage(), e);
        }
    }
    //把密文变回明文
    public static String decrypt(String encoded, String keyMaterial) {
        if (!isEncrypted(encoded)) {
            return encoded;
        }
        //去掉外壳ENC( )
        String body = encoded.substring(PREFIX.length(), encoded.length() - SUFFIX.length());
        if (!body.startsWith(VERSION_PREFIX)) {
            throw new IllegalStateException("不支持的配置密文版本");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(body.substring(VERSION_PREFIX.length()));
            if (combined.length <= IV_LENGTH) {
                throw new IllegalArgumentException("密文长度不合法");
            }
            //拆出IV 取出前12字节
            byte[] iv = new byte[IV_LENGTH];
            //拆出密文和tag
            byte[] cipherText = new byte[combined.length - IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            System.arraycopy(combined, IV_LENGTH, cipherText, 0, cipherText.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            //初始化解密器
            cipher.init(Cipher.DECRYPT_MODE, key(keyMaterial), new GCMParameterSpec(TAG_BITS, iv));
            //验证并还原明文
            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("配置解密失败（请检查 CONFIG_ENC_KEY 是否正确）: " + e.getMessage(), e);
        }
    }
    //把任意主密钥变成 AES 密钥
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
