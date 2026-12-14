package com.example.stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.flink.streaming.api.functions.source.RichSourceFunction;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/**
 * 假数据生成器
 * 演示用事件源：无需 Kafka，周期性生成随机工单事件，
 * 便于本地直接观察窗口聚合与超时预警。
 * 演示使用：假数据
 */
@SuppressWarnings("deprecation")
public class GeneratorSource extends RichSourceFunction<String> {

    private static final long serialVersionUID = 1L;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final String[] BUILDINGS = {"1号宿舍楼", "2号宿舍楼", "3号教学楼", "图书馆", "实验楼"};
    private static final String[] CATEGORIES = {"水电维修", "网络故障", "门锁维修", "空调维修", "家具维修"};
    private static final String[] NON_TERMINAL = {"SUBMITTED", "ASSIGNED", "ON_THE_WAY", "PROCESSING", "PENDING_ACCEPT"};
    private static final String[] EMERGENCY = {"LOW", "MEDIUM", "HIGH"};

    private final long intervalMs;
    private volatile boolean running = true;

    public GeneratorSource(long intervalMs) {
        this.intervalMs = intervalMs;
    }

    @Override
    public void run(SourceContext<String> ctx) throws Exception {
        Random random = new Random();
        while (running) {  //一直循环永远不停止
            long orderId = 1000 + random.nextInt(40);  //随机一个工单号 40个号码 便于理解卡住
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("eventId", java.util.UUID.randomUUID().toString());
            event.put("eventType", "GENERATOR");
            event.put("orderId", orderId);
            event.put("fromStatus", null);
            event.put("toStatus", randomStatus(random));  //随机状态（95%概率非终结  5%概率终结  便于理解预警）
            event.put("building", BUILDINGS[random.nextInt(BUILDINGS.length)]);
            int categoryId = random.nextInt(CATEGORIES.length);
            event.put("categoryId", categoryId);
            event.put("categoryName", CATEGORIES[categoryId]);
            event.put("emergencyLevel", EMERGENCY[random.nextInt(EMERGENCY.length)]);
            event.put("workerId", null);
            event.put("studentId", (long) random.nextInt(100));
            event.put("eventTime", LocalDateTime.now().format(TIME_FMT));
            ctx.collect(MAPPER.writeValueAsString(event)); //把事件发出去
            Thread.sleep(intervalMs);  //等800ms再来一条
        }
    }

    private String randomStatus(Random random) {
        int r = random.nextInt(100);
        if (r < 5) {
            return "COMPLETED";
        }
        if (r < 10) {
            return "CANCELLED";
        }
        return NON_TERMINAL[random.nextInt(NON_TERMINAL.length)];
    }

    @Override
    public void cancel() {
        running = false;
    }
}
