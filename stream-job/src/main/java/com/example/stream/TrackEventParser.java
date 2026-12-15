package com.example.stream;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.flink.api.common.functions.MapFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** JSON -> TrackEvent，非法消息返回 null 交由下游过滤，避免单条脏数据拖垮作业。 */
public class TrackEventParser implements MapFunction<String, TrackEvent> {

    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(TrackEventParser.class);
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Override
    public TrackEvent map(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            return MAPPER.readValue(json, TrackEvent.class);
        } catch (Exception e) {
            LOG.warn("[TRACK-PARSE] 丢弃无法解析的埋点: {} ({})", abbreviate(json), e.getMessage());
            return null;
        }
    }

    private String abbreviate(String json) {
        String trimmed = json.trim();
        return trimmed.length() <= 200 ? trimmed : trimmed.substring(0, 200) + "...";
    }
}
