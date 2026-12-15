package com.example.stream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** AI 测试（TestSpark 工作流生成后人工校验）：Flink 作业 Kafka JSON 解析器。 */
class StreamParsersAiTest {

    @Test
    void trackEventParserShouldParseValidJsonAndKeepEventId() {
        TrackEventParser parser = new TrackEventParser();
        TrackEvent event = parser.map("""
                {"eventId":"e-1","userId":9,"eventType":"click","targetType":"order",
                 "targetId":12,"page":"/orders","durationMs":0,"sessionId":"s-1",
                 "eventTime":"2026-12-15T10:00:00","unknownField":"ignored"}
                """);

        assertNotNull(event);
        assertEquals("e-1", event.eventId);
        assertEquals(9L, event.userId);
        assertEquals("click", event.eventType);
        assertEquals(12L, event.targetId);
        assertEquals("s-1", event.sessionId);
    }

    @Test
    void trackEventParserShouldReturnNullForBlankOrBrokenJson() {
        TrackEventParser parser = new TrackEventParser();
        assertNull(parser.map(null));
        assertNull(parser.map("   "));
        assertNull(parser.map("{broken json"));
    }

    @Test
    void orderEventParserShouldParseStatusAndDimensions() {
        EventParser parser = new EventParser();
        OrderEvent event = parser.map("""
                {"eventId":"o-1","eventType":"STATUS_CHANGED","orderId":30,
                 "fromStatus":"ASSIGNED","toStatus":"ON_THE_WAY",
                 "building":"1号楼","categoryId":4,"workerId":8,"studentId":9}
                """);

        assertNotNull(event);
        assertEquals(30L, event.orderId);
        assertEquals("STATUS_CHANGED", event.eventType);
        assertEquals("1号楼", event.buildingDim());
        assertEquals("类别4", event.categoryDim());
        assertEquals("ON_THE_WAY", event.statusDim());
    }

    @Test
    void orderEventParserShouldUseSafeDefaultsForMissingFields() {
        OrderEvent event = new EventParser().map("{\"orderId\":31}");
        assertNotNull(event);
        assertEquals("未知楼栋", event.buildingDim());
        assertEquals("未知类别", event.categoryDim());
        assertEquals("UNKNOWN", event.statusDim());
        assertNull(new EventParser().map(""));
    }
}
