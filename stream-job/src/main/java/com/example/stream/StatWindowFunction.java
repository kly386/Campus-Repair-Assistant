package com.example.stream;

import org.apache.flink.streaming.api.functions.windowing.ProcessAllWindowFunction;
import org.apache.flink.streaming.api.windowing.windows.TimeWindow;
import org.apache.flink.util.Collector;

import java.util.HashMap;
import java.util.Map;

/**
 * 滚动窗口聚合：一次遍历同时产出 TOTAL / BUILDING / CATEGORY / STATUS 四类统计行
 * 伙计甲 数维修单子
 * 每 10 秒被叫一次，把这段时间内的所有事件数一遍。。
 */
public class StatWindowFunction extends ProcessAllWindowFunction<OrderEvent, StatRow, TimeWindow> {

    private static final long serialVersionUID = 1L;

    @Override
    public void process(Context context, Iterable<OrderEvent> elements, Collector<StatRow> out) {
        long windowStart = context.window().getStart();
        long windowEnd = context.window().getEnd();

        long total = 0;
        Map<String, Long> byBuilding = new HashMap<>();
        Map<String, Long> byCategory = new HashMap<>();
        Map<String, Long> byStatus = new HashMap<>();

        for (OrderEvent event : elements) {
            total++;
            byBuilding.merge(event.buildingDim(), 1L, Long::sum);
            byCategory.merge(event.categoryDim(), 1L, Long::sum);
            byStatus.merge(event.statusDim(), 1L, Long::sum);
        }
        if (total == 0) {
            return;
        }

        out.collect(new StatRow(windowStart, windowEnd, "TOTAL", "", total));
        for (Map.Entry<String, Long> entry : byBuilding.entrySet()) {
            out.collect(new StatRow(windowStart, windowEnd, "BUILDING", entry.getKey(), entry.getValue()));
        }
        for (Map.Entry<String, Long> entry : byCategory.entrySet()) {
            out.collect(new StatRow(windowStart, windowEnd, "CATEGORY", entry.getKey(), entry.getValue()));
        }
        for (Map.Entry<String, Long> entry : byStatus.entrySet()) {
            out.collect(new StatRow(windowStart, windowEnd, "STATUS", entry.getKey(), entry.getValue()));
        }
    }
}
