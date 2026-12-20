package com.example.campusrepair;

import com.example.campusrepair.security.AesStringAttributeConverter;
import com.example.campusrepair.security.ConfigCrypto;
import com.example.campusrepair.security.FileSecurityValidator;
import com.example.campusrepair.security.ParamCryptoService;
import com.example.campusrepair.security.SafeUrlValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityFeaturesTest {

    @AfterEach
    void clearKey() {
        System.clearProperty("app.db.crypto.key");
    }

    @Test
    void configCryptoRoundTripAndPlainPassThrough() {
        String encrypted = ConfigCrypto.encrypt("my-secret-value", "test-key");
        assertTrue(ConfigCrypto.isEncrypted(encrypted));
        assertEquals("my-secret-value", ConfigCrypto.decrypt(encrypted, "test-key"));
        assertEquals("plain", ConfigCrypto.decrypt("plain", "test-key"));
        assertThrows(IllegalStateException.class, () -> ConfigCrypto.decrypt(encrypted, "wrong-key"));
    }

    @Test
    void environmentPostProcessorDecryptsEncProperties() {
        org.springframework.core.env.StandardEnvironment env =
                new org.springframework.core.env.StandardEnvironment();
        env.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("test",
                Map.of("config.enc.key", "env-test-key",
                        "demo.secret", ConfigCrypto.encrypt("hello", "env-test-key"))));
        new com.example.campusrepair.config.SensitiveConfigEnvironmentPostProcessor()
                .postProcessEnvironment(env, new org.springframework.boot.SpringApplication());
        assertEquals("hello", env.getProperty("demo.secret"));
    }

    @Test
    void paramCryptoDecryptEnvelopeAndPassPlainJson() throws Exception {
        ParamCryptoService service = new ParamCryptoService(new ObjectMapper(), "param-test-key");
        String plain = "{\"username\":\"student\",\"password\":\"student123\"}";
        Map<String, Object> envelope = service.encryptEnvelope(plain);
        String raw = new ObjectMapper().writeValueAsString(envelope);
        assertEquals(plain, service.decryptIfEnvelope(raw.getBytes(StandardCharsets.UTF_8)));
        // 同一个信封重放应被拒绝
        assertThrows(ResponseStatusException.class,
                () -> service.decryptIfEnvelope(raw.getBytes(StandardCharsets.UTF_8)));
        assertEquals(null, service.decryptIfEnvelope("{\"username\":\"student\"}".getBytes(StandardCharsets.UTF_8)));

        envelope.put("sign", "tampered");
        String tampered = new ObjectMapper().writeValueAsString(envelope);
        assertThrows(ResponseStatusException.class,
                () -> service.decryptIfEnvelope(tampered.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void fileValidatorAcceptsRealPngAndRejectsDisguisedScript() {
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        MockMultipartFile ok = new MockMultipartFile("files", "photo.png", "image/png", png);
        assertEquals("photo.png", FileSecurityValidator.validate(ok));

        MockMultipartFile fake = new MockMultipartFile("files", "evil.jpg", "image/jpeg",
                "#!/bin/sh\necho hacked".getBytes(StandardCharsets.UTF_8));
        assertThrows(ResponseStatusException.class, () -> FileSecurityValidator.validate(fake));

        MockMultipartFile traversal = new MockMultipartFile("files", "../a.jpg", "image/jpeg", png);
        assertThrows(ResponseStatusException.class, () -> FileSecurityValidator.validate(traversal));

        byte[] pdf = "%PDF-1.4\n".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile okPdf = new MockMultipartFile("file", "manual.pdf", "application/pdf", pdf);
        assertEquals("manual.pdf", FileSecurityValidator.validate(okPdf));
        MockMultipartFile fakePdf = new MockMultipartFile("file", "fake.pdf", "application/pdf",
                "not a pdf".getBytes(StandardCharsets.UTF_8));
        assertThrows(ResponseStatusException.class, () -> FileSecurityValidator.validate(fakePdf));
    }

    @Test
    void highlightEscapesHtmlBeforeAddingMarkTags() {
        String raw = "<script>alert(1)</script> " + com.example.campusrepair.search.util.HighlightUtils.PRE_TAG
                + "漏水" + com.example.campusrepair.search.util.HighlightUtils.POST_TAG;
        String html = com.example.campusrepair.search.util.HighlightUtils.toSafeHtml(raw);
        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("&lt;script&gt;"));
        assertTrue(html.contains("<mark>漏水</mark>"));
    }

    @Test
    void dbConverterEncryptsWhenKeyConfiguredAndReadsLegacyPlaintext() {
        System.setProperty("app.db.crypto.key", "db-test-key");
        AesStringAttributeConverter converter = new AesStringAttributeConverter();
        String encrypted = converter.convertToDatabaseColumn("13800000000");
        assertTrue(encrypted.startsWith(AesStringAttributeConverter.PREFIX));
        assertFalse(encrypted.contains("13800000000"));
        assertEquals("13800000000", converter.convertToEntityAttribute(encrypted));
        assertEquals("legacy-plain", converter.convertToEntityAttribute("legacy-plain"));
    }

    @Test
    void blindIndexIsDeterministicAndNormalizes() {
        System.setProperty("app.db.crypto.key", "db-test-key");
        String h1 = com.example.campusrepair.security.BlindIndexUtil.hmac("13800000000");
        String h2 = com.example.campusrepair.security.BlindIndexUtil.hmac("13800000000");
        assertEquals(h1, h2);
        assertEquals(64, h1.length());
        com.example.campusrepair.entity.User user = new com.example.campusrepair.entity.User();
        user.setPhone("13800000000");
        user.setEmail(" Student@Example.com ");
        user.setWxOpenid("openid-1");
        user.refreshBlindIndexes();
        assertEquals(com.example.campusrepair.security.BlindIndexUtil.hmac("13800000000"), user.getPhoneHash());
        assertEquals(com.example.campusrepair.security.BlindIndexUtil.hmac("student@example.com"), user.getEmailHash());
        assertEquals(com.example.campusrepair.security.BlindIndexUtil.hmac("openid-1"), user.getWxHash());
    }

    @Test
    void safeUrlValidatorBlocksSsrfTargets() {
        assertThrows(IllegalArgumentException.class, () -> SafeUrlValidator.validate("http://127.0.0.1/admin"));
        assertThrows(IllegalArgumentException.class, () -> SafeUrlValidator.validate("http://169.254.169.254/latest/meta-data"));
        assertThrows(IllegalArgumentException.class, () -> SafeUrlValidator.validate("file:///etc/passwd"));
        assertEquals("https", SafeUrlValidator.validate("https://example.com/path").getScheme());
    }

    @Test
    void configuredEndpointValidatorAllowsLoopbackForLocalProxyButBlocksInternalTargets() {
        assertEquals("http", SafeUrlValidator.validateConfiguredEndpoint("http://127.0.0.1:11434/v1").getScheme());
        assertThrows(IllegalArgumentException.class,
                () -> SafeUrlValidator.validateConfiguredEndpoint("http://169.254.169.254/latest/meta-data"));
        assertThrows(IllegalArgumentException.class,
                () -> SafeUrlValidator.validateConfiguredEndpoint("http://192.168.1.10/api"));
        assertThrows(IllegalArgumentException.class,
                () -> SafeUrlValidator.validateConfiguredEndpoint("http://10.0.0.8/api"));
    }
}
