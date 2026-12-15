package com.example.campusrepair.ai;

import com.example.campusrepair.search.util.HighlightUtils;
import com.example.campusrepair.util.CaptchaGenerator;
import com.example.campusrepair.util.CosineSimilarity;
import com.example.campusrepair.util.VectorBytes;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AI 测试：通用工具类（验证码、余弦相似度、向量字节互转、高亮安全转义）。 */
class AiUtilityAiTest {

    @Test
    void captchaGeneratorShouldProduceFourCharsAndPngDataUri() {
        String code = CaptchaGenerator.randomCode();
        assertEquals(4, code.length());
        assertTrue(code.matches("[A-Z2-9]+"));

        String dataUri = CaptchaGenerator.toDataUri(code);
        assertTrue(dataUri.startsWith("data:image/png;base64,"));
        assertTrue(dataUri.length() > 100);
    }

    @Test
    void cosineSimilarityShouldHandleNormalEmptyAndInvalidVectors() {
        assertEquals(1.0, CosineSimilarity.of(new float[]{1, 0}, new float[]{1, 0}), 1e-6);
        assertEquals(0.0, CosineSimilarity.of(new float[]{1, 0}, new float[]{0, 1}), 1e-6);
        assertEquals(0.0, CosineSimilarity.of(new float[]{0, 0}, new float[]{1, 1}), 1e-6);
        assertEquals(0.0, CosineSimilarity.of(new float[]{1}, new float[]{1, 2}), 1e-6);
        assertEquals(0.0, CosineSimilarity.of(null, new float[]{1}), 1e-6);
    }

    @Test
    void vectorBytesShouldRoundTripFloatArray() {
        float[] vector = {0.1f, -2.5f, 3.75f};
        byte[] bytes = VectorBytes.toBytes(vector);
        assertArrayEquals(vector, VectorBytes.toFloats(bytes), 0.0001f);
        assertNull(VectorBytes.toBytes(null));
        assertNull(VectorBytes.toFloats(new byte[]{1, 2, 3}));
    }

    @Test
    void highlightUtilsShouldEscapeHtmlBeforeAddingMarkTags() {
        String fragment = "空调__HL_S__不制冷__HL_E__<script>alert(1)</script>";
        String html = HighlightUtils.toSafeHtml(fragment);
        assertTrue(html.contains("<mark>不制冷</mark>"));
        assertTrue(html.contains("&lt;script&gt;"));
        assertTrue(!html.contains("<script>"));
        assertEquals("", HighlightUtils.toSafeHtml(null));
        assertEquals("abc", HighlightUtils.stripTags("a__HL_S__b__HL_E__c").replace("a", "a"));
    }
}
