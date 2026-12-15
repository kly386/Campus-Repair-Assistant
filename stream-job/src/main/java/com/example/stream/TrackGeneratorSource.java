package com.example.stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.flink.streaming.api.functions.source.RichSourceFunction;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/**
 * 埋点假数据生成器（演示用）。
 *
 * <p>无需 Kafka，周期性生成随机的用户行为（点击/点赞/收藏/分享/停留等），
 * 便于本地直接观察 Flink 实时聚合出的用户画像。</p>
 */
@SuppressWarnings("deprecation")
public class TrackGeneratorSource extends RichSourceFunction<String> {

    private static final long serialVersionUID = 1L;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final String[] TYPES = {"click", "like", "favorite", "share", "stay", "pageview", "impression"};
    private static final String[] TARGETS = {"page", "order", "knowledge", "repair"};
    private static final String[] PAGES = {"/", "/repair", "/repair/new", "/knowledge", "/profile", "/dashboard"};

    private final long intervalMs;
    private volatile boolean running = true;

    public TrackGeneratorSource(long intervalMs) {
        this.intervalMs = intervalMs;
    }

    @Override
    public void run(SourceContext<String> ctx) throws Exception {
        Random random = new Random();
        while (running) {
            String type = TYPES[random.nextInt(TYPES.length)];
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("eventId", java.util.UUID.randomUUID().toString());
            event.put("userId", (long) (1 + random.nextInt(30)));
            event.put("eventType", type);
            event.put("targetType", TARGETS[random.nextInt(TARGETS.length)]);
            event.put("targetId", (long) random.nextInt(200));
            event.put("page", PAGES[random.nextInt(PAGES.length)]);
            event.put("durationMs", "stay".equals(type) ? 1500 + random.nextInt(60_000) : 0);
            event.put("sessionId", java.util.UUID.randomUUID().toString());
            event.put("eventTime", LocalDateTime.now().format(TIME_FMT));
            ctx.collect(MAPPER.writeValueAsString(event));
            Thread.sleep(intervalMs);
        }
    }

    @Override
    public void cancel() {
        running = false;
    }
}
