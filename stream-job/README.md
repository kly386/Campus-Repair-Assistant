# stream-job —— 校园快修实时流计算作业（Flink）

独立的 Apache Flink 流计算作业，**不属于 backend 构建**，与主系统旁路解耦。
结果写入 `stream_window_stat` / `stream_timeout_alert` / `user_profile`：
前两者由后端 `/api/stream/overview` 只读展示，`user_profile` 是行为埋点实时聚合出的用户画像快照。

## 1. 处理拓扑

```
Source(generator | kafka)
  └─> map: JSON -> OrderEvent
       ├─> windowAll(滚动窗口) -> TOTAL/BUILDING/CATEGORY/STATUS -> stream_window_stat
       └─> keyBy(orderId) + ValueState + Timer -> 超时预警   -> stream_timeout_alert

TrackSource(generator | kafka: campus-track-event)
  └─> map: JSON -> TrackEvent
       └─> keyBy(userId) + ProfileProcessFunction(ValueState 累加)
            -> UserProfileRow -> user_profile
```

### 1.1 行为埋点 → 实时用户画像（任务2）

这一支就是「采集点击 / 点赞 / 收藏 / 分享 / 停留时长，并实时计算用户画像」的实现，链路如下：

| 环节 | 位置 | 说明 |
|------|------|------|
| 前端采集 | `frontend/src/utils/track.js` | 路由 pageview + 停留时长 + `data-track-type` 点击 + 页面内 like/favorite/share |
| 后端接收 | `backend/.../controller/TrackController.java` | `POST /api/track`，userId 从登录态取 |
| 后端落明细 | `backend/.../service/impl/TrackServiceImpl.java` | 写 `track_event`，内存原子累加做毫秒级画像 |
| 后端发 Kafka | `backend/.../mq/StreamEventPublisher.java#publishTrack` | `STREAM_ENABLED=true` 时发到 `campus-track-event`，key=userId |
| Flink 聚合 | `stream-job/.../ProfileProcessFunction.java` | 按 userId 用 `ValueState` 累加各类计数、最热页面/对象、活跃度、兴趣标签；`MapState` 按 eventId 去重 |
| Flink 落库 | `stream-job/.../MysqlProfileSink.java` | `INSERT ... ON DUPLICATE KEY UPDATE` 幂等写 `user_profile`；写入失败抛异常触发 checkpoint 重放 |
| 页面展示 | `frontend/src/views/Profile.vue`（菜单「我的画像」） | 画像、交互图、推荐、最近埋点 |

前置 SQL：`docs/sql/track-profile.sql`（建 `track_event` / `user_profile` 表 + 「我的画像」菜单）。
启动 generator 模式即可无需 Kafka 直接观察画像变化；真实链路需 `STREAM_ENABLED=true` 并启动 Kafka。

### 1.2 埋点消息队列可靠性配置

- **不丢消息**：Kafka Producer 开启 `acks=all` + `enable.idempotence=true` + 无限重试；Flink 开启 checkpoint，KafkaSource 在 checkpoint 成功后提交 offset；画像 Sink 写失败抛异常触发重放。
- **重复幂等**：前端每条事件生成稳定 `eventId`，Flink `ProfileProcessFunction` 用带 TTL 的 `MapState` 按 `eventId` 去重，画像 upsert 幂等。
- **分区保序**：`campus-track-event` 以 `userId` 作为消息 key，同一用户埋点固定进入同一分区；默认创建 3 个分区。
- **堆积治理**：支持 `--parallelism` 扩容（不超过分区数）、`--checkpoint-ms` 调整 checkpoint 间隔、`--track-start-offset` 控制消费起点；通过 `kafka-consumer-groups --describe` 观察 lag。

## 2. 前置

1. 执行 SQL：`docs/sql/stream-dashboard.sql`（建结果表 + 菜单）。
2. MySQL 可连接（默认 `127.0.0.1:13306/campus_repair`，账号 `root/ChangeMe_123`，
   可用 `JDBC_URL` / `DB_USERNAME` / `DB_PASSWORD` 环境变量覆盖）。
3. JDK 17 + Maven 3.9。

## 3. 运行

### 3.1 演示模式（无需 Kafka，推荐）

一键后台启动（自动使用 `JAVA_HOME` 和本机 `mysql-master` 13306）：

```powershell
cd stream-job
.\start-stream.ps1
```

停止：`.\stop-stream.ps1`。日志：`stream-job/logs/stream.log`。

也可以先打包再前台运行（作业会常驻，Ctrl+C 停止）：

```powershell
cd stream-job
mvn -q -DskipTests package
java -jar target\stream-job-0.0.1-SNAPSHOT.jar --source=generator --window-seconds=10 --timeout-minutes=1
```

约 10 秒后打开前端「实时流计算」页即可看到窗口数据随刷新滚动变化；
约 1 分钟后出现超时预警（演示用阈值设小）。

### 3.2 真实链路（Kafka）

1. 启动 Kafka：`docker compose --profile stream up -d kafka`
2. 后端开启事件发布：设置环境变量 `STREAM_ENABLED=true`（默认 `localhost:9092`）。
3. 先打包再运行：

```powershell
cd stream-job
mvn -q -DskipTests package
java -jar target\stream-job-0.0.1-SNAPSHOT.jar --source=kafka --kafka-bootstrap=localhost:9092 --window-seconds=10 --timeout-minutes=30
```

> Kafka 与 PostgreSQL 无关；本项目只用 MySQL 存结果。

## 4. 参数

| 参数 | 默认 | 说明 |
|------|------|------|
| `--source` | `generator` | `generator` 或 `kafka` |
| `--window-seconds` | `10` | 滚动窗口长度 |
| `--timeout-minutes` | `1` | 超时预警阈值（演示值，生产建议 30） |
| `--generator-interval-ms` | `800` | 演示事件生成间隔 |
| `--kafka-bootstrap` | `localhost:9092` | Kafka 地址 |
| `--kafka-topic` | `campus-order-event` | 工单事件主题 |
| `--kafka-group` | `campus-stream-job` | 消费组 |
| `--track-topic` | `campus-track-event` | 行为埋点主题（画像链路） |
| `--track-interval-ms` | `800` | generator 模式埋点生成间隔 |
| `--track-start-offset` | `committed` | 埋点消费起点：`committed`（无提交位点时从 earliest 开始）/`earliest`/`latest` |
| `--parallelism` | `1` | Flink 并行度，堆积时可调大，建议不超过 track topic 分区数 |
| `--checkpoint-ms` | `5000` | checkpoint 间隔（毫秒），设为 0 可关闭 |
| `--jdbc-url` | `jdbc:mysql://localhost:3306/campus_repair?...` | 结果库 |
| `--jdbc-user` / `--jdbc-password` | `root` / `root` | 数据库账号 |

也可用环境变量：`STREAM_SOURCE`、`KAFKA_BOOTSTRAP`、`KAFKA_TOPIC`、`TRACK_TOPIC`、`JDBC_URL`、`DB_USERNAME`、`DB_PASSWORD`。

## 5. 集群提交（可选）

本地 `java -jar` 用的是 shade 打包的 fat jar（已包含 compile 范围的 Flink 依赖）。若要提交到独立 Flink 集群：

1. 将 `pom.xml` 中 `flink-streaming-java`、`flink-clients` 作用域改为 `provided`；
2. 用 `maven-shade-plugin` 打出含 Kafka 连接器/MySQL 驱动的作业 jar（不能包含 Flink 核心）；
3. `flink run -c com.example.stream.StreamJob target/stream-job.jar --source=kafka ...`。

## 6. 与主系统的关系

- 停掉本作业：只是结果表不再更新，前端显示「未启动」空态，**不影响**报修/派单/认证。
- 后端未开 `STREAM_ENABLED`：不向 Kafka 发事件，主流程零影响。
