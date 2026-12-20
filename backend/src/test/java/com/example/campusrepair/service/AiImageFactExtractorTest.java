package com.example.campusrepair.service;

import com.example.campusrepair.config.AiProperties;
import com.example.campusrepair.dto.OcrResult;
import com.example.campusrepair.dto.RepairImageFacts;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiImageFactExtractorTest {

    @Test
    void shouldExtractFactsWithoutOcrCall() {
        FakeAiClient aiClient = new FakeAiClient(new AiClient.ChatResponse(
                "{\"repairRelated\":true,\"visibleText\":\"302室\",\"faultEvidence\":\"门锁卡住\","
                        + "\"deviceType\":\"门锁\","
                        + "\"needManualConfirm\":false,\"confidence\":0.86,\"notes\":[]}",
                0, 0, 10, false, "qwen-vl"));
        AiProperties properties = new AiProperties();
        properties.setMaxImages(3);
        AiImageFactExtractor extractor = new AiImageFactExtractor(aiClient, properties, new ObjectMapper());

        RepairImageFacts facts = extractor.extract("门锁卡住", images(), List.of("门锁/门把手"));

        assertEquals("302室", facts.getVisibleText());
        assertEquals("门锁卡住", facts.getFaultEvidence());
        assertEquals("门锁", facts.getDeviceType());
        assertTrue(facts.getImageTypes().contains("门锁/门把手"));
        assertEquals(1, aiClient.requests.size());
        assertEquals("repair_parse_image_facts", aiClient.requests.get(0).caller());
        assertFalse(aiClient.requests.get(0).userText().contains("OCR"));
    }
    @Test
    void shouldSkipVisionCallWithoutImages() {
        FakeAiClient aiClient = new FakeAiClient(null);
        AiProperties properties = new AiProperties();

        RepairImageFacts facts = extractor(aiClient, properties).extract("空调坏了", null);

        assertFalse(facts.isFailed());
        assertTrue(facts.isRepairRelated());
        assertTrue(aiClient.requests.isEmpty());
    }

    private AiImageFactExtractor extractor(AiClient aiClient, AiProperties properties) {
        return new AiImageFactExtractor(aiClient, properties, new ObjectMapper());
    }

    private List<MultipartFile> images() {
        return List.of(new MockMultipartFile("images", "a.jpg", "image/jpeg", new byte[]{1, 2, 3}));
    }

    private static class FakeAiClient implements AiClient {

        private final ChatResponse response;
        private final List<ChatRequest> requests = new ArrayList<>();

        private FakeAiClient(ChatResponse response) {
            this.response = response;
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            requests.add(request);
            return response;
        }
    }

    private static class FakeOcrService extends RepairImageOcrService {
        private final OcrResult result;

        private FakeOcrService(OcrResult result, AiProperties properties) {
            super(null, new ObjectMapper(), new ImageDataUriSupport(properties));
            this.result = result;
        }

        @Override
        public OcrResult extract(List<MultipartFile> images, List<String> imageTypes) {
            return result;
        }
    }
}
