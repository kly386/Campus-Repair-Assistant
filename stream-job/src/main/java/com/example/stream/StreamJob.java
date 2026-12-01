package com.example.stream;

import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.java.functions.KeySelector;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.windowing.assigners.TumblingProcessingTimeWindows;
import org.apache.flink.streaming.api.windowing.time.Time;

import java.util.HashMap;
import java.util.Map;

/**
 * 校园快修实时流计算作业入口。
 *
 * <p>两种数据源：
 * <ul>
 *   <li>generator（默认）：内置随机事件源，无需 Kafka，便于本地演示；</li>
 *   <li>kafka：消费后端发布的工单事件，真实业务链路。</li>
 * </ul>
 *
 * 运行方式（先打包再运行，详见 README）：
 * <pre>
 *   mvn -q -DskipTests package
 *   java -jar target/stream-job-0.0.1-SNAPSHOT.jar --source=generator --window-seconds=10 --timeout-minutes=1
 *   java -jar target/stream-job-0.0.1-SNAPSHOT.jar --source=kafka --kafka-bootstrap=localhost:9092
 * </pre>
 */
@SuppressWarnings("deprecation")
public final class StreamJob {

    private StreamJob() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> params = parseArgs(args);

        String source = param(params, "source", env("STREAM_SOURCE", "generator"));
        int windowSeconds = intParam(params, "window-seconds", 10);
        int timeoutMinutes = intParam(params, "timeout-minutes", 1);
        long generatorInterval = longParam(params, "generator-interval-ms", 800L);

        String kafkaBootstrap = param(params, "kafka-bootstrap", env("KAFKA_BOOTSTRAP", "localhost:9092"));
        String kafkaTopic = param(params, "kafka-topic", env("KAFKA_TOPIC", "campus-order-event"));
        String kafkaGroup = param(params, "kafka-group", "campus-stream-job");

        String jdbcUrl = param(params, "jdbc-url", env("JDBC_URL",
                "jdbc:mysql://localhost:3306/campus_repair"
                        + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                        + "&useSSL=false&allowPublicKeyRetrieval=true"));
        String jdbcUser = param(params, "jdbc-user", env("DB_USERNAME", "root"));
        String jdbcPassword = param(params, "jdbc-password", env("DB_PASSWORD", "root"));

        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setParallelism(1);

        DataStream<String> raw;
        if ("kafka".equalsIgnoreCase(source)) {
            KafkaSource<String> kafkaSource = KafkaSource.<String>builder()
                    .setBootstrapServers(kafkaBootstrap)
                    .setTopics(kafkaTopic)
                    .setGroupId(kafkaGroup)
                    .setStartingOffsets(OffsetsInitializer.latest())
                    .setValueOnlyDeserializer(new SimpleStringSchema())
                    .build();
            raw = env.fromSource(kafkaSource, WatermarkStrategy.noWatermarks(), "kafka-source");
            System.out.println("[STREAM-JOB] source=kafka bootstrap=" + kafkaBootstrap + " topic=" + kafkaTopic);
        } else {
            raw = env.addSource(new GeneratorSource(generatorInterval)).name("generator-source");
            System.out.println("[STREAM-JOB] source=generator intervalMs=" + generatorInterval);
        }

        DataStream<OrderEvent> events = raw
                .map(new EventParser())
                .name("parse-json")
                .filter(event -> event != null)
                .name("drop-invalid");

        // 1) 滚动窗口聚合 -> stream_window_stat
        DataStream<StatRow> stats = events
                .windowAll(TumblingProcessingTimeWindows.of(Time.seconds(windowSeconds)))
                .process(new StatWindowFunction())
                .name("window-aggregate");
        stats.addSink(new MysqlStatSink(jdbcUrl, jdbcUser, jdbcPassword)).name("mysql-stat-sink");

        // 2) 有状态超时预警 -> stream_timeout_alert
        DataStream<TimeoutAlert> alerts = events
                .keyBy(new KeySelector<OrderEvent, Long>() {
                    private static final long serialVersionUID = 1L;

                    @Override
                    public Long getKey(OrderEvent event) {
                        return event.orderId == null ? -1L : event.orderId;
                    }
                })
                .process(new TimeoutProcessFunction(timeoutMinutes * 60_000L))
                .name("timeout-detector");
        alerts.addSink(new MysqlAlertSink(jdbcUrl, jdbcUser, jdbcPassword)).name("mysql-alert-sink");

        System.out.println("[STREAM-JOB] windowSeconds=" + windowSeconds
                + " timeoutMinutes=" + timeoutMinutes + " jdbc=" + jdbcUrl);
        env.execute("campus-repair-stream-job");
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> params = new HashMap<>();
        if (args == null) {
            return params;
        }
        for (String arg : args) {
            if (arg != null && arg.startsWith("--") && arg.contains("=")) {
                int idx = arg.indexOf('=');
                params.put(arg.substring(2, idx), arg.substring(idx + 1));
            }
        }
        return params;
    }

    private static String param(Map<String, String> params, String key, String defaultValue) {
        String value = params.get(key);
        return value == null || value.isEmpty() ? defaultValue : value;
    }

    private static int intParam(Map<String, String> params, String key, int defaultValue) {
        try {
            return Integer.parseInt(param(params, key, String.valueOf(defaultValue)));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static long longParam(Map<String, String> params, String key, long defaultValue) {
        try {
            return Long.parseLong(param(params, key, String.valueOf(defaultValue)));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static String env(String key, String defaultValue) {
        String value = System.getenv(key);
        return value == null || value.isEmpty() ? defaultValue : value;
    }
}
