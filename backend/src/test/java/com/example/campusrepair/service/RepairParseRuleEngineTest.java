package com.example.campusrepair.service;

import com.example.campusrepair.dto.RepairImageFacts;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepairParseRuleEngineTest {

    private final RepairParseRuleEngine engine = new RepairParseRuleEngine();

    @Test
    void shouldExtractBuildingAndRoom() {
        assertEquals("3号宿舍楼", engine.extractBuilding("3号宿舍楼302室空调不制冷"));
        assertEquals("302", engine.extractRoom("3号宿舍楼302室空调不制冷"));
    }

    @Test
    void shouldInferCategoryAndEmergencyFromSynonyms() {
        assertEquals("NETWORK", engine.inferCategoryCode("路由器红灯断网"));
        assertEquals("HIGH", engine.inferEmergency("路由器红灯断网"));
        assertEquals("APPLIANCE", engine.inferCategoryCode("3号宿舍楼302室空调不制冷"));
        assertEquals("MEDIUM", engine.inferEmergency("3号宿舍楼302室空调不制冷"));
    }

    @Test
    void shouldIgnoreNegatedRiskWords() {
        assertNotEqualsHigh(engine.inferEmergency("没有漏水，只是想咨询"));
        assertEquals("LOW", engine.inferEmergency("没有漏水，只是想咨询"));
    }

    @Test
    void shouldParseAppointmentTime() {
        String iso = engine.parseAppointmentTime("2099-01-02 14:30");
        assertEquals("2099-01-02T14:30:00", iso);
        String natural = engine.parseAppointmentTime("明天下午3点半");
        assertNotNull(natural);
        assertTrue(natural.endsWith("T15:30:00"));
    }

    @Test
    void shouldMatchLegacyCategoryAlias() {
        Map<String, Object> category = engine.matchCategory("水电维修", categories());
        assertNotNull(category);
        assertEquals("WATER", category.get("code"));
    }

    @Test
    void shouldExposeFieldEvidence() {
        RepairParseRuleEngine.RuleOutcome outcome = engine.analyze("3号宿舍楼302室水龙头漏水", null);
        assertEquals("3号宿舍楼", outcome.getEvidence().get("building").getValue());
        assertEquals("RULE", outcome.getEvidence().get("building").getSource());
        assertFalse(outcome.getEvidence().get("title").isNeedConfirm());
    }

    @Test
    void shouldNotGuessEmergencyForImageOnlyWithoutFault() {
        RepairImageFacts deviceOnly = new RepairImageFacts();
        deviceOnly.setDeviceType("空调");
        assertEquals("LOW", engine.analyze("", deviceOnly).getEmergencyLevel());

        RepairImageFacts visibleFault = new RepairImageFacts();
        visibleFault.setFaultEvidence("水管漏水");
        assertEquals("HIGH", engine.analyze("", visibleFault).getEmergencyLevel());

        RepairImageFacts brokenFault = new RepairImageFacts();
        brokenFault.setFaultEvidence("地砖破损");
        assertEquals("MEDIUM", engine.analyze("", brokenFault).getEmergencyLevel());
    }

    private void assertNotEqualsHigh(String value) {
        assertFalse("HIGH".equals(value));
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
}
