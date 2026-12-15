package com.example.stream;

import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.api.common.serialization.SimpleStringSchema;
import org.apache.flink.api.java.functions.KeySelector;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.streaming.api.CheckpointingMode;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.apache.flink.streaming.api.windowing.assigners.TumblingProcessingTimeWindows;
import org.apache.flink.streaming.api.windowing.time.Time;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;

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

       //段1：读参数 运行之后命令行的参数window-seconds 没有默认是10s
        String source = param(params, "source", env("STREAM_SOURCE", "generator"));
        int windowSeconds = intParam(params, "window-seconds", 10);
        int timeoutMinutes = intParam(params, "timeout-minutes", 1);
        long generatorInterval = longParam(params, "generator-interval-ms", 800L);

        String kafkaBootstrap = param(params, "kafka-bootstrap", env("KAFKA_BOOTSTRAP", "localhost:9092"));
        String kafkaTopic = param(params, "kafka-topic", env("KAFKA_TOPIC", "campus-order-event"));
        String kafkaGroup = param(params, "kafka-group", "campus-stream-job");

        // 埋点画像流水线：单独一个 topic，与工单事件解耦
        String trackTopic = param(params, "track-topic", env("TRACK_TOPIC", "campus-track-event"));
        long trackInterval = longParam(params, "track-interval-ms", 800L);
        String trackStartOffset = param(params, "track-start-offset", env("TRACK_START_OFFSET", "committed"));
        int parallelism = intParam(params, "parallelism", 1);
        long checkpointMs = longParam(params, "checkpoint-ms", 5000L);

        String jdbcUrl = param(params, "jdbc-url", env("JDBC_URL",
                "jdbc:mysql://localhost:3306/campus_repair"
                        + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                        + "&useSSL=false&allowPublicKeyRetrieval=true"));
        String jdbcUser = param(params, "jdbc-user", env("DB_USERNAME", "root"));
        String jdbcPassword = param(params, "jdbc-password", env("DB_PASSWORD", "root"));

        // 2.创建执行环境Flink 的"大环境"
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setParallelism(Math.max(1, parallelism)); //默认 1；堆积时可通过 --parallelism 扩容（不超过 topic 分区数）
        if (checkpointMs > 0) {
            // 消费端确认：checkpoint 成功后 KafkaSource 才提交 offset，失败重放由 eventId 去重保证幂等
            env.enableCheckpointing(checkpointMs, CheckpointingMode.AT_LEAST_ONCE);   // 5 秒一次
            env.getCheckpointConfig().setMinPauseBetweenCheckpoints(1000L);           // 两次之间至少隔 1 秒
            env.getCheckpointConfig().setCheckpointTimeout(60000L);                   // 单次 60 秒超时
            env.getCheckpointConfig().setMaxConcurrentCheckpoints(1);                 // 不并发做 checkpoint
            env.getCheckpointConfig().setTolerableCheckpointFailureNumber(3);         // 连续失败 3 次才让作业挂
        }
        //3. 选择数据源 kafka GeneratorSource (默认假数据)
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

        //4. 把原本的json文本翻译成工单对象
        DataStream<OrderEvent> events = raw
                .map(new EventParser())
                .name("parse-json")
                .filter(event -> event != null)
                .name("drop-invalid");
        //5.工单支线的两条路线
        // 1) 滚动窗口聚合 -> stream_window_stat（统计 没输入就10s一段（一个桶））
        DataStream<StatRow> stats = events
                .windowAll(TumblingProcessingTimeWindows.of(Time.seconds(windowSeconds)))
                .process(new StatWindowFunction())
                .name("window-aggregate");
        stats.addSink(new MysqlStatSink(jdbcUrl, jdbcUser, jdbcPassword)).name("mysql-stat-sink");

        // 2) 有状态超时预警 -> stream_timeout_alert  //keyby按照工单号分组 同一个同单号的所有事情全部交给一个人来做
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

        // 6埋点 -> 用户画像实时特征 -> user_profile
        //   (1) 与工单事件用不同 topic；generator 模式用 TrackGeneratorSource 假数据
        DataStream<String> trackRaw;
        if ("kafka".equalsIgnoreCase(source)) {
            KafkaSource<String> trackKafkaSource = KafkaSource.<String>builder()
                    .setBootstrapServers(kafkaBootstrap)
                    .setTopics(trackTopic)
                    .setGroupId(kafkaGroup + "-track")
                    .setStartingOffsets(resolveTrackStartOffsets(trackStartOffset))
                    .setProperty("commit.offsets.on.checkpoint", "true")
                    .setValueOnlyDeserializer(new SimpleStringSchema())
                    .build();
            trackRaw = env.fromSource(trackKafkaSource, WatermarkStrategy.noWatermarks(), "track-kafka-source");
        } else {
            trackRaw = env.addSource(new TrackGeneratorSource(trackInterval)).name("track-generator-source");
        }

        // (2) 翻译：JSON -> TrackEvent，丢掉脏数据
        DataStream<TrackEvent> trackEvents = trackRaw
                .map(new TrackEventParser())
                .name("parse-track-json")
                .filter(event -> event != null && event.userId != null)
                .name("drop-invalid-track");

        //（3）按 userId 分组 -> 实时算画像
        DataStream<UserProfileRow> profiles = trackEvents
                .keyBy(new KeySelector<TrackEvent, Long>() {
                    private static final long serialVersionUID = 1L;

                    @Override
                    public Long getKey(TrackEvent event) {
                        return event.userId;
                    }
                })
                .process(new ProfileProcessFunction())
                .name("profile-aggregate");

        //（4）落库
        profiles.addSink(new MysqlProfileSink(jdbcUrl, jdbcUser, jdbcPassword)).name("mysql-profile-sink");

        System.out.println("[STREAM-JOB] windowSeconds=" + windowSeconds
                + " timeoutMinutes=" + timeoutMinutes + " jdbc=" + jdbcUrl
                + " trackTopic=" + trackTopic + " trackStartOffset=" + trackStartOffset
                + " parallelism=" + env.getParallelism() + " checkpointMs=" + checkpointMs);
        //7.开始启动项目
        env.execute("campus-repair-stream-job");  //启动项目
    }

    /** 埋点消费起始位点：默认 committed（无提交位点时从最早开始，避免作业启动前消息丢失） */
    private static OffsetsInitializer resolveTrackStartOffsets(String mode) {
        String value = mode == null ? "" : mode.trim().toLowerCase();
        return switch (value) {
            case "latest" -> OffsetsInitializer.latest();
            case "earliest" -> OffsetsInitializer.earliest();
            default -> OffsetsInitializer.committedOffsets(OffsetResetStrategy.EARLIEST);
        };
    }

    //内部使用的一些私有方法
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
