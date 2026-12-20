package com.example.campusrepair.service;

import com.example.campusrepair.config.AiProperties;
import com.example.campusrepair.dto.OcrResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepairImageOcrServiceTest {

    @Test
    void shouldExtractOcrTextFromDedicatedCaller() {
        FakeAiClient aiClient = new FakeAiClient(new AiClient.ChatResponse(
                "{\"text\":\"302\",\"confidence\":0.91,\"engine\":\"paddle-ocr\",\"notes\":[]}",
                0, 0, 10, false, "PaddleOCR-VL-1.5"));
        AiProperties properties = new AiProperties();
        properties.setMaxImages(3);
        RepairImageOcrService service = new RepairImageOcrService(
                aiClient, new ObjectMapper(), new ImageDataUriSupport(properties));

        OcrResult result = service.extract(images(), List.of("门锁/门把手"));

        assertEquals("302", result.getText());
        assertEquals(0.91, result.getConfidence());
        assertEquals("paddle-ocr", result.getEngine());
        assertFalse(result.isFailed());
        assertFalse(result.isMock());
        assertEquals(1, aiClient.requests.size());
        assertEquals("repair_parse_ocr", aiClient.requests.get(0).caller());
        assertTrue(aiClient.requests.get(0).imageDataUris().get(0).startsWith("data:image/jpeg;base64,"));
        assertTrue(aiClient.requests.get(0).userText().contains("门锁/门把手"));
    }

    @Test
    void shouldMarkFailureWhenOcrJsonInvalid() {
        FakeAiClient aiClient = new FakeAiClient(new AiClient.ChatResponse("not json", 0, 0, 10, false));
        AiProperties properties = new AiProperties();
        RepairImageOcrService service = new RepairImageOcrService(
                aiClient, new ObjectMapper(), new ImageDataUriSupport(properties));

        OcrResult result = service.extract(images(), List.of());

        assertTrue(result.isFailed());
        assertEquals("", result.getText());
        assertFalse(result.safeNotes().isEmpty());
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
}
