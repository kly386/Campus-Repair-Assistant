package com.example.stream;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.flink.api.common.functions.MapFunction;

/** JSON -> OrderEvent。 */
public class EventParser implements MapFunction<String, OrderEvent> {

    private static final long serialVersionUID = 1L;
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Override
    public OrderEvent map(String json) throws Exception {
        return MAPPER.readValue(json, OrderEvent.class);
    }
}
