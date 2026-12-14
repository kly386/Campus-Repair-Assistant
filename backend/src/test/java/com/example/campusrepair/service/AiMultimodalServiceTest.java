package com.example.campusrepair.service;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiMultimodalServiceTest {

    private final AiMultimodalService service = new AiMultimodalService(null, null, null, null);

    @Test
    void repairRelatedFalseIsNonRepair() {
        assertTrue(service.isNonRepairImage(Map.of(
                "repairRelated", false,
                "deviceType", "非报修图片",
                "visibleIssue", "胸部X光片")));
    }

    @Test
    void repairRelatedTrueIsRepair() {
        assertFalse(service.isNonRepairImage(Map.of(
                "repairRelated", true,
                "deviceType", "门锁",
                "visibleIssue", "门把手脱落")));
    }

    @Test
    void missingFlagFallsBackToMedicalKeywords() {
        assertTrue(service.isNonRepairImage(Map.of(
                "deviceType", "未知",
                "visibleIssue", "图片是一张胸部X光片，未见明显异常")));
    }

    @Test
    void normalRepairImageIsNotMistakenForNonRepair() {
        assertFalse(service.isNonRepairImage(Map.of(
                "deviceType", "水龙头",
                "visibleIssue", "水龙头接口持续滴水")));
    }

    @Test
    void nonRepairReplyMentionsReasonWithoutDanglingPunctuation() {
        String reply = service.nonRepairReply("图片显示的是胸部X光片，");
        assertTrue(reply.contains("胸部X光片"));
        assertFalse(reply.contains("，）"));
    }
}
