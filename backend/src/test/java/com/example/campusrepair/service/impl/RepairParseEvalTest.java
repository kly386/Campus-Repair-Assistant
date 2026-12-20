package com.example.campusrepair.service.impl;

import com.example.campusrepair.dto.RepairImageFacts;
import com.example.campusrepair.dto.RepairParseResult;
import com.example.campusrepair.service.AiClient;
import com.example.campusrepair.service.AiImageFactExtractor;
import com.example.campusrepair.service.RepairParseRuleEngine;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepairParseEvalTest {

    private static final double MIN_BUILDING_ACCURACY = 0.98;
    private static final double MIN_ROOM_ACCURACY = 1.0;
    private static final double MIN_CATEGORY_ACCURACY = 0.96;
    private static final double MIN_EMERGENCY_ACCURACY = 0.94;
    private static final double MIN_CONFIRM_RECALL = 1.0;

    @Test
    void phase0RuleBaselineMeetsThresholds() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode dataset;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("repair-parse-evalset.json")) {
            assertTrue(in != null, "缺少 Phase0 评测集");
            dataset = mapper.readTree(in);
        }
        JsonNode samples = dataset.path("samples");
        assertTrue(samples.isArray(), "评测集格式错误");
        assertTrue(samples.size() >= 50, "Phase0 至少需要 50 条样本");

        AiRepairParseServiceImpl service = new AiRepairParseServiceImpl(
                new OfflineAiClient(), new FakeJdbcTemplate(), mapper,
                new RepairParseRuleEngine(), new OfflineImageFactExtractor(mapper));

        int buildingHit = 0;
        int roomHit = 0;
        int categoryHit = 0;
        int emergencyHit = 0;
        int confirmHit = 0;
        List<String> failures = new ArrayList<>();

        for (JsonNode sample : samples) {
            String id = sample.path("id").asText("?");
            String text = sample.path("text").asText("");
            JsonNode expected = sample.path("expected");
            RepairParseResult actual = service.parse(text, List.of());
            String building = expected.path("building").asText("");
            String room = expected.path("room").asText("");
            String category = expected.path("categoryCode").asText("");
            String emergency = expected.path("emergency").asText("");

            boolean okBuilding = equalsIgnoreSpace(building, actual.getBuilding());
            boolean okRoom = equalsIgnoreSpace(room, actual.getRoom());
            boolean okCategory = category.equals(actual.getCategoryCode());
            boolean okEmergency = emergency.equals(actual.getEmergencyLevel());
            boolean okConfirm = actual.isNeedConfirm();

            if (okBuilding) buildingHit++;
            if (okRoom) roomHit++;
            if (okCategory) categoryHit++;
            if (okEmergency) emergencyHit++;
            if (okConfirm) confirmHit++;
            if (!okBuilding || !okRoom || !okCategory || !okEmergency || !okConfirm) {
                failures.add(id + " expected=" + expected + " actual=" + actual.getBuilding()
                        + "/" + actual.getRoom() + "/" + actual.getCategoryCode() + "/"
                        + actual.getEmergencyLevel() + "/confirm=" + actual.isNeedConfirm());
            }
        }

        int total = samples.size();
        double buildingAccuracy = ratio(buildingHit, total);
        double roomAccuracy = ratio(roomHit, total);
        double categoryAccuracy = ratio(categoryHit, total);
        double emergencyAccuracy = ratio(emergencyHit, total);
        double confirmRecall = ratio(confirmHit, total);

        System.out.printf(Locale.ROOT,
                "Phase0 eval: n=%d building=%.2f room=%.2f category=%.2f emergency=%.2f confirm=%.2f%n",
                total, buildingAccuracy, roomAccuracy, categoryAccuracy, emergencyAccuracy, confirmRecall);
        if (!failures.isEmpty()) {
            System.out.println("Phase0 failures: " + String.join(" | ", failures));
        }

        assertEquals(total, samples.size());
        assertTrue(buildingAccuracy >= MIN_BUILDING_ACCURACY, "楼栋准确率低于阈值");
        assertTrue(roomAccuracy >= MIN_ROOM_ACCURACY, "房间准确率低于阈值");
        assertTrue(categoryAccuracy >= MIN_CATEGORY_ACCURACY, "分类准确率低于阈值");
        assertTrue(emergencyAccuracy >= MIN_EMERGENCY_ACCURACY, "紧急度准确率低于阈值");
        assertTrue(confirmRecall >= MIN_CONFIRM_RECALL, "降级确认召回低于阈值");
    }

    private boolean equalsIgnoreSpace(String expected, String actual) {
        return expected == null ? actual == null || actual.isEmpty()
                : expected.replaceAll("\\s+", "").equals(actual == null ? "" : actual.replaceAll("\\s+", ""));
    }

    private double ratio(int hit, int total) {
        return total == 0 ? 0.0 : (double) hit / total;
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

    private static class OfflineAiClient implements AiClient {
        @Override
        public ChatResponse chat(ChatRequest request) {
            throw new IllegalStateException("offline eval");
        }
    }

    private static class OfflineImageFactExtractor extends AiImageFactExtractor {
        private final ObjectMapper mapper;

        private OfflineImageFactExtractor(ObjectMapper mapper) {
            super(null, null, mapper);
            this.mapper = mapper;
        }

        @Override
        public RepairImageFacts extract(String text, java.util.List<org.springframework.web.multipart.MultipartFile> images) {
            return new RepairImageFacts();
        }
    }

    private static class FakeJdbcTemplate extends JdbcTemplate {
        @Override
        public List<Map<String, Object>> queryForList(String sql) {
            return List.of(
                    Map.of("id", 1L, "name", "水类故障", "code", "WATER"),
                    Map.of("id", 2L, "name", "网络通讯", "code", "NETWORK"),
                    Map.of("id", 3L, "name", "门窗家具", "code", "FURNITURE"),
                    Map.of("id", 4L, "name", "设备与电器", "code", "APPLIANCE"),
                    Map.of("id", 5L, "name", "其他报修", "code", "OTHER"),
                    Map.of("id", 6L, "name", "电类故障", "code", "ELECTRIC"),
                    Map.of("id", 7L, "name", "土建设施", "code", "CIVIL"));
        }
    }
}
