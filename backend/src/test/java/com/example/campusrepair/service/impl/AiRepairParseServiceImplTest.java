package com.example.campusrepair.service.impl;

import com.example.campusrepair.dto.RepairImageFacts;
import com.example.campusrepair.dto.RepairParseResult;
import com.example.campusrepair.service.AiClient;
import com.example.campusrepair.service.AiImageFactExtractor;
import com.example.campusrepair.service.RepairParseRuleEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiRepairParseServiceImplTest {

    @Test
    void shouldMergeRuleImageAndStructureResults() {
        FakeAiClient aiClient = new FakeAiClient(new AiClient.ChatResponse(
                "{\"title\":\"空调不制冷\",\"summary\":\"3号宿舍楼302室空调不制冷，较急\",\"confidence\":0.8,\"need_manual_confirm\":false}",
                0, 0, 10, false), null);
        RepairImageFacts facts = imageFacts();
        FakeImageFactExtractor imageFactExtractor = new FakeImageFactExtractor(facts);

        AiRepairParseServiceImpl service = service(aiClient, imageFactExtractor);
        RepairParseResult result = service.parse("3号宿舍楼302室空调不制冷，明天下午3点", null);

        assertEquals("3号宿舍楼", result.getBuilding());
        assertEquals("302", result.getRoom());
        assertEquals("APPLIANCE", result.getCategoryCode());
        assertEquals("MEDIUM", result.getEmergencyLevel());
        assertNotNull(result.getAppointmentTime());
        assertTrue(result.getAppointmentTime().endsWith("T15:00:00"));
        assertEquals("RULE", result.getFieldEvidence().get("building").getSource());
        assertFalse(result.isNeedConfirm());
        assertNotNull(result.getSummary());
        assertFalse(result.getSummary().isEmpty());
        assertEquals("repair_parse_structure", aiClient.requests.get(0).caller());
        assertEquals("3号宿舍楼302室空调不制冷，明天下午3点", imageFactExtractor.lastText);
    }

    @Test
    void shouldDegradeToRulesWhenStructureModelFails() {
        FakeAiClient aiClient = new FakeAiClient(null, new IllegalStateException("offline"));
        RepairImageFacts facts = new RepairImageFacts();
        facts.setFailed(true);
        facts.setNeedManualConfirm(true);

        RepairParseResult result = service(aiClient, new FakeImageFactExtractor(facts))
                .parse("3号宿舍楼302室水龙头漏水", null);

        assertEquals("3号宿舍楼", result.getBuilding());
        assertEquals("302", result.getRoom());
        assertEquals("WATER", result.getCategoryCode());
        assertEquals("HIGH", result.getEmergencyLevel());
        assertTrue(result.isNeedConfirm());
        assertFalse(result.getNotes().isEmpty());
    }

    @Test
    void shouldKeepCategoryIdWhenCategoryTableUnavailable() {
        FakeAiClient aiClient = new FakeAiClient(null, new IllegalStateException("offline"));
        RepairImageFacts facts = new RepairImageFacts();
        facts.setFailed(true);
        facts.setNeedManualConfirm(true);

        AiRepairParseServiceImpl service = new AiRepairParseServiceImpl(aiClient,
                new FakeJdbcTemplate(List.of()), new ObjectMapper(),
                new RepairParseRuleEngine(), new FakeImageFactExtractor(facts));
        RepairParseResult result = service.parse("3号宿舍楼302室空调不制冷", null);

        assertEquals("APPLIANCE", result.getCategoryCode());
        assertEquals("设备与电器", result.getCategoryName());
        assertEquals(4L, result.getCategoryId());
    }

    @Test
    void shouldCaptureTwoStageCallerTags() {
        FakeAiClient aiClient = new FakeAiClient(new AiClient.ChatResponse(
                "{\"title\":\"咨询\",\"category\":\"其他报修\",\"emergency_level\":\"LOW\",\"confidence\":0.4}",
                0, 0, 10, false), null);

        service(aiClient, new FakeImageFactExtractor(new RepairImageFacts()))
                .parse("想咨询水龙头维修", null);

        assertEquals("repair_parse_structure", aiClient.requests.get(0).caller());
    }

    private AiRepairParseServiceImpl service(AiClient aiClient, AiImageFactExtractor imageFactExtractor) {
        return new AiRepairParseServiceImpl(aiClient, new FakeJdbcTemplate(categories()), new ObjectMapper(),
                new RepairParseRuleEngine(), imageFactExtractor);
    }

    private RepairImageFacts imageFacts() {
        RepairImageFacts facts = new RepairImageFacts();
        facts.setRepairRelated(true);
        facts.setVisibleText("302");
        facts.setFaultEvidence("空调不制冷");
        facts.setDeviceType("空调");
        facts.setConfidence(0.9);
        return facts;
    }

    private List<Map<String, Object>> categories() {
        return List.of(
                category(1L, "水类故障", "WATER"),
                category(2L, "网络通讯", "NETWORK"),
                category(3L, "门窗家具", "FURNITURE"),
                category(4L, "设备与电器", "APPLIANCE"),
                category(5L, "其他报修", "OTHER"),
                category(6L, "电类故障", "ELECTRIC"),
                category(7L, "土建设施", "CIVIL"));
    }

    private Map<String, Object> category(Long id, String name, String code) {
        return Map.of("id", id, "name", name, "code", code);
    }

    private static class FakeAiClient implements AiClient {

        private final ChatResponse response;
        private final RuntimeException error;
        private final List<ChatRequest> requests = new ArrayList<>();

        private FakeAiClient(ChatResponse response, RuntimeException error) {
            this.response = response;
            this.error = error;
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            requests.add(request);
            if (error != null) {
                throw error;
            }
            return response;
        }
    }

    private static class FakeJdbcTemplate extends JdbcTemplate {

        private final List<Map<String, Object>> categories;

        private FakeJdbcTemplate(List<Map<String, Object>> categories) {
            this.categories = categories;
        }

        @Override
        public List<Map<String, Object>> queryForList(String sql) {
            return categories;
        }
    }

    private static class FakeImageFactExtractor extends AiImageFactExtractor {

        private final RepairImageFacts facts;
        private String lastText;
        private List<MultipartFile> lastImages;

        private FakeImageFactExtractor(RepairImageFacts facts) {
            super(null, null, new ObjectMapper());
            this.facts = facts;
        }

        @Override
        public RepairImageFacts extract(String text, List<MultipartFile> images) {
            lastText = text;
            lastImages = images;
            return facts;
        }
    }
}
