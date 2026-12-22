package com.example.campusrepair.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 这是服务端的安全核心
 * 接口参数加解密服务：AES-256-GCM，密钥来自 PARAM_CRYPTO_KEY。
 * 信封 JSON：{ cipherText, iv, timestamp, nonce, sign }；
 * sign = HMAC-SHA256(cipherText.iv.timestamp.nonce)，nonce 在 5 分钟窗口内不可重复。
 */
@Component
public class ParamCryptoService {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final long MAX_CLOCK_SKEW_MS = 5 * 60 * 1000L;

    private final ObjectMapper objectMapper;
    private final String keyMaterial;
    private final ConcurrentHashMap<String, Long> usedNonces = new ConcurrentHashMap<>();
    //读取spring配置 没有就读取环境变量
    public ParamCryptoService(ObjectMapper objectMapper,
                              @Value("${app.security.param-crypto-key:${PARAM_CRYPTO_KEY:}}") String keyMaterial) {
        this.objectMapper = objectMapper;
        this.keyMaterial = keyMaterial;
    }

    /**
     * 如果是加密信封则返回解密后的 JSON 字符串；普通请求体返回 null。
     */
    public String decryptIfEnvelope(byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(rawBody);
            if (node == null || !node.hasNonNull("cipherText")) {
                return null;
            }
            //检查服务器密钥
            if (keyMaterial == null || keyMaterial.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "参数已加密，但服务端未配置 PARAM_CRYPTO_KEY");
            }
            String cipherText = node.path("cipherText").asText("");
            String ivText = node.path("iv").asText("");
            String timestamp = node.hasNonNull("timestamp") ? String.valueOf(node.path("timestamp").asLong()) : "";
            String nonce = node.path("nonce").asText("");
            String sign = node.path("sign").asText("");
            if (ivText.isBlank() || timestamp.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "加密请求缺少 iv 或 timestamp");
            }
            if (nonce.isBlank() || sign.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "加密请求缺少 nonce 或签名");
            }
            long ts = node.path("timestamp").asLong(0L);
            if (Math.abs(System.currentTimeMillis() - ts) > MAX_CLOCK_SKEW_MS) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "加密请求已过期，请重试");
            }
            String payload = cipherText + "." + ivText + "." + timestamp + "." + nonce;
            String expectedSign = sign(payload);
            if (!MessageDigest.isEqual(expectedSign.getBytes(StandardCharsets.UTF_8),
                    sign.getBytes(StandardCharsets.UTF_8))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求签名校验失败");
            }
            cleanupNonces();
            if (usedNonces.putIfAbsent(nonce, System.currentTimeMillis() + MAX_CLOCK_SKEW_MS) != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求重复，请勿重放");
            }
            byte[] iv = Base64.getDecoder().decode(ivText);
            byte[] cipherBytes = Base64.getDecoder().decode(cipherText);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, aesKey(keyMaterial), new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求参数解密失败");
        }
    }

    /** 生成加密信封（测试/联调工具方法）。 */
    public Map<String, Object> encryptEnvelope(String plainJson) {
        if (keyMaterial == null || keyMaterial.isBlank()) {
            throw new IllegalStateException("未配置 PARAM_CRYPTO_KEY");
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, aesKey(keyMaterial), new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plainJson.getBytes(StandardCharsets.UTF_8));
            String cipherText = Base64.getEncoder().encodeToString(encrypted);
            String ivText = Base64.getEncoder().encodeToString(iv);
            long timestamp = System.currentTimeMillis();
            String nonce = UUID.randomUUID().toString();
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("cipherText", cipherText);
            envelope.put("iv", ivText);
            envelope.put("timestamp", timestamp);
            envelope.put("nonce", nonce);
            envelope.put("sign", sign(cipherText + "." + ivText + "." + timestamp + "." + nonce));
            return envelope;
        } catch (Exception e) {
            throw new IllegalStateException("参数加密失败: " + e.getMessage(), e);
        }
    }

    private String sign(String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(deriveDigest(keyMaterial), "HmacSHA256"));
        return Base64.getEncoder().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }

    private SecretKeySpec aesKey(String material) throws Exception {
        return new SecretKeySpec(deriveDigest(material), "AES");
    }

    private byte[] deriveDigest(String material) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
    }

    private void cleanupNonces() {
        long now = System.currentTimeMillis();
        usedNonces.entrySet().removeIf(entry -> entry.getValue() < now);
    }
}
