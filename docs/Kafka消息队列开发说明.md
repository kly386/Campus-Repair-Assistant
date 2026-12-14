# Kafka 消息队列在项目中的开发说明

> 本文档说明校园快修助手当前 Kafka 消息队列的开发接入情况，包括消息主题、生产者、消费者、Flink 流计算联动、可靠性配置、运行方式和验证方法。
> 当前代码位置：`backend` 为 Spring Boot 后端，`stream-job` 为独立 Flink 流计算模块。

---

## 1. 总体架构

项目中 Kafka 承担两条主要链路：

```text
① 实时埋点/画像链路（Flink + Kafka）
前端 track.js
  └─ POST /api/track
       └─ TrackServiceImpl：写 track_event + 内存实时画像
            └─ StreamEventPublisher.publishTrack（key = userId）
                 └─ Kafka topic: campus-track-event
                      └─ Flink StreamJob（--source=kafka）
                           └─ ProfileProcessFunction（按 userId 用 ValueState 实时聚合）
                                └─ 幂等 upsert user_profile
                                     └─ 前端「我的画像」页面展示

② 评价事件业务链路（Outbox + Kafka 消费者）
学生提交评价 EvaluationServiceImpl
  └─ 同一事务：写 order_evaluation + mq_outbox
       └─ OutboxRelay 定时扫描 mq_outbox
            └─ Kafka topic: campus-evaluation-event（key = orderId）
                 └─ EvaluationEventConsumer（独立消费组，手动提交 offset）
                      └─ EvaluationEventProcessor
                           ├─ mq_consume_log 去重
                           ├─ 写维修师傅 EVALUATION 通知
                           └─ 评分≥4且结论非空：生成 PENDING 知识候选
                                └─ 现有管理端知识审核页处理

③ 工单事件旁路（已有）
RepairOrderServiceImpl.createOrder / OrderProgressServiceImpl.transition
  └─ StreamEventPublisher.publishSubmitted / publishTransition（key = orderId）
       └─ Kafka topic: campus-order-event
            └─ Flink StreamJob 工单窗口统计 + 超时预警
```

---

## 2. Kafka 主题（Topic）设计

| Topic | 分区键（Key） | 用途 | 分区建议 |
|---|---|---|---|
| `campus-order-event` | `orderId` | 工单创建/状态流转事件，供 Flink 统计与超时预警 | 1~3 |
| `campus-track-event` | `userId` | 前端点击/点赞/收藏/分享/停留等埋点 | 3（同一用户固定同分区保序） |
| `campus-evaluation-event` | `orderId` | 评价提交业务事件，驱动通知与知识回流候选 | 3 |
| `campus-evaluation-event-DLQ` | 原消息 key | 评价事件重试耗尽后的死信队列 | 1 |

> 不建议把评价事件塞进 `campus-order-event`，否则 Flink 工单统计/超时逻辑会把它误当成工单事件。

本地启动脚本 `stream-job/start-real-stream.ps1` 会自动创建以上 topic（如不存在）。

---

## 3. 生产者实现

核心类：`backend/src/main/java/com/example/campusrepair/mq/StreamEventPublisher.java`

关键配置：

```properties
app.stream.enabled=${STREAM_ENABLED:true}
app.stream.kafka.bootstrap-servers=${KAFKA_BOOTSTRAP:localhost:9092}
app.stream.kafka.topic=${KAFKA_TOPIC:campus-order-event}
app.stream.kafka.track-topic=${TRACK_TOPIC:campus-track-event}
```

Producer 可靠性配置（代码中固定）：

- `acks=all`：等待所有 ISR 副本确认；
- `enable.idempotence=true`：Producer 幂等，避免重试产生重复/乱序；
- `retries=Integer.MAX_VALUE`；
- `max.in.flight.requests.per.connection=5`；
- `delivery.timeout.ms=120000`；
- `request.timeout.ms=30000`；
- `linger.ms=10`；
- 启动失败自动降级为空转，不影响主业务。

提供的方法：

| 方法 | 说明 |
|---|---|
| `publishSubmitted(RepairOrder)` | 工单创建事件，发送到 `campus-order-event` |
| `publishTransition(RepairOrder, from, to)` | 工单状态流转事件，发送到 `campus-order-event` |
| `publishTrack(userId, eventId, eventType, ...)` | 埋点事件，发送到 `campus-track-event`，key=`userId`，带发送结果回调日志 |
| `sendRaw(topic, key, payload)` | 同步确认发送，供 OutboxRelay 与 DLQ 投递使用 |
| `isEnabled()` | Kafka 是否可用 |

关闭 Kafka 的方式：

```powershell
$env:STREAM_ENABLED = "false"
```

未开启时生产者不创建连接，工单/评价主业务照常运行。

---

## 4. 实时埋点链路（Flink + Kafka）

### 4.1 前端采集

文件：`frontend/src/utils/track.js`

- 采集 `pageview / impression / click / like / favorite / share / stay`；
- 每条事件生成稳定 `eventId`（用于 Kafka/Flink 幂等去重）；
- 路由跳转自动上报 pageview + stay 停留时长；
- 使用 `fetch(..., { keepalive: true })` 支持页面关闭时上报。

### 4.2 后端接收与发布

文件：`backend/src/main/java/com/example/campusrepair/service/impl/TrackServiceImpl.java`

流程：

1. `POST /api/track`（`TrackController`）接收，`userId` 从登录态 `AuthContext` 获取；
2. 补齐 `eventId`（前端未传则服务端生成）；
3. 写明细表 `track_event`（失败只告警，不影响前端）；
4. 内存中用原子类实时累加用户画像（毫秒级查询）；
5. 调用 `streamEventPublisher.publishTrack(...)` 发到 `campus-track-event`；
6. 每 5 分钟定时把内存画像快照刷入 `user_profile`。

### 4.3 Flink 消费与画像计算

文件：`stream-job/src/main/java/com/example/stream/StreamJob.java`

两种数据源：

- `--source=generator`：不依赖 Kafka，内置随机埋点/工单事件演示；
- `--source=kafka`：从 Kafka 消费真实事件。

埋点分支：

```text
campus-track-event
  └─ KafkaSource（group = campus-stream-job-track）
       └─ TrackEventParser：JSON -> TrackEvent（坏数据丢弃）
            └─ keyBy(userId)
                 └─ ProfileProcessFunction
                      ├─ ValueState<ProfileAcc>：累加点击/点赞/收藏/分享/停留、最热页面/对象
                      ├─ MapState 按 eventId 去重（24 小时 TTL）
                      └─ 输出 UserProfileRow
                           └─ MysqlProfileSink：INSERT ... ON DUPLICATE KEY UPDATE
```

Flink 可靠性相关参数：

| 参数 | 默认 | 说明 |
|---|---|---|
| `--source` | `generator` | `kafka` 时消费真实 Kafka |
| `--track-topic` | `campus-track-event` | 埋点主题 |
| `--track-start-offset` | `committed` | `committed/earliest/latest`，无提交位点时从 earliest 开始避免丢消息 |
| `--checkpoint-ms` | `5000` | checkpoint 间隔，设为 0 可关闭 |
| `--parallelism` | `1` | 并行度，建议不超过 topic 分区数 |
| `--jdbc-url` / `--jdbc-user` / `--jdbc-password` | 本地 MySQL | 结果写库配置 |

Producer 侧与 Flink 侧配合实现：

- Producer `acks=all` + 幂等发送；
- Flink 开启 checkpoint，KafkaSource 设置 `commit.offsets.on.checkpoint=true`；
- `ProfileProcessFunction` 用 `MapState` 按 `eventId` 去重；
- `MysqlProfileSink` 写失败抛异常触发 checkpoint 重放，不再静默丢数据。

---

## 5. 评价事件业务链路（Outbox + Kafka 消费者）

### 5.1 配置

```properties
app.mq.evaluation.enabled=${EVALUATION_MQ_ENABLED:false}
app.mq.evaluation.topic=${EVALUATION_TOPIC:campus-evaluation-event}
app.mq.evaluation.group-id=${EVALUATION_GROUP_ID:campus-evaluation-consumer}
app.mq.evaluation.dlq-topic=${EVALUATION_DLQ_TOPIC:campus-evaluation-event-DLQ}
app.mq.outbox.relay-interval-ms=${OUTBOX_RELAY_INTERVAL_MS:2000}
```

默认 `EVALUATION_MQ_ENABLED=false`：未启动 Kafka 时保持原有同步通知/知识回流，避免影响功能；演示 Kafka 时启动后端加：

```powershell
$env:STREAM_ENABLED = "true"
$env:EVALUATION_MQ_ENABLED = "true"
```

### 5.2 生产者：Outbox 本地消息表

文件：

- `backend/src/main/java/com/example/campusrepair/mq/EvaluationEventOutbox.java`
- `backend/src/main/java/com/example/campusrepair/mq/OutboxRelay.java`
- `backend/src/main/java/com/example/campusrepair/entity/MqOutbox.java`
- `backend/src/main/java/com/example/campusrepair/repository/MqOutboxRepository.java`

流程：

1. `EvaluationServiceImpl.submit()` 在保存评价的同一数据库事务中写入 `mq_outbox`；
2. 消息 ID 固定为 `EVALUATION_SUBMITTED:{orderId}`，同一工单只产生一条；
3. `OutboxRelay` 独立后台线程定时读取 `PENDING` 且到重试时间的消息，调用 `StreamEventPublisher.sendRaw()` 同步确认发送；
4. 发送成功标记 `SENT`；失败保留 `PENDING`，按指数退避重试（最长 60 秒）；
5. 若 Kafka 未开启或 Outbox 不可用，`EvaluationServiceImpl` 自动降级为原来的同步通知/候选逻辑。

事件 payload 字段：`eventId`、`eventType`、`orderId`、`orderNo`、`evaluationId`、`studentId`、`workerId`、`score`、`comment`、`title`、`description`、`result`、`categoryId`、`eventTime`。

### 5.3 消费者：EvaluationEventConsumer

文件：`backend/src/main/java/com/example/campusrepair/mq/EvaluationEventConsumer.java`

- 独立 KafkaConsumer 后台线程，group=`campus-evaluation-consumer`；
- `enable.auto.commit=false` 手动提交；
- `auto.offset.reset=earliest`；
- `max.poll.records=1`，按 offset 顺序逐条处理；
- 处理成功才提交 offset；
- 单条消息失败重试 3 次，仍失败投递 DLQ，DLQ 成功后再提交原 offset，避免丢消息/阻塞分区；
- Kafka 暂不可用时线程不退出，sleep 后重试拉取。

### 5.4 业务处理器：EvaluationEventProcessor

文件：`backend/src/main/java/com/example/campusrepair/mq/EvaluationEventProcessor.java`

处理步骤：

1. 解析 payload，缺少 `orderId` 抛异常；
2. `INSERT IGNORE INTO mq_consume_log(message_id, topic, status)`，返回 0 表示重复消息，直接幂等跳过；
3. 有 `workerId` 时写 `notification`（type=`EVALUATION`）；
4. 评分 ≥ 4 且 `result` 非空时检查 `knowledge_base.existsBySourceOrderId(orderId)`，不存在才写 `knowledge_base` 候选：
   - `source=ORDER`
   - `source_order_id=orderId`
   - `review_status=PENDING`
   - `index_status=PENDING`
   - `helpful=0`
   - `content_version=1`
5. 候选不会自动审核，仍由管理端知识审核页处理。

### 5.5 相关数据表

SQL 脚本：`docs/sql/evaluation-event-mq.sql`（已同步到 `docs/sql/install.sql`）

- `mq_outbox`：本地消息表（message_id 唯一、topic、message_key、payload、status、retry_count、next_retry_at、last_error）；
- `mq_consume_log`：消费幂等日志（message_id 唯一）。

`EvaluationEventOutbox` 启动时也会自动 `CREATE TABLE IF NOT EXISTS` 兜底。

---

## 6. 四项 Kafka 可靠性指标落地情况

| 指标 | 项目实现 |
|---|---|
| **消息不丢失（三端确认）** | 生产端：Outbox 同事务 + `acks=all` + 幂等 Producer + 同步确认后标记 SENT；消费端：手动提交 offset + 处理成功才提交 + 失败重试/DLQ；Flink 埋点侧：checkpoint + offset 提交 + Sink 失败抛异常重放 |
| **消息重复（幂等去重）** | Producer 幂等发送；埋点带 `eventId`，Flink `MapState` 去重；评价事件稳定 `messageId` + `mq_consume_log` 唯一键 + `sourceOrderId` 查重 |
| **消息不乱序（分区键）** | 埋点 key=`userId`；工单/评价事件 key=`orderId`；消费端单条拉取、按 offset 顺序处理；Producer 幂等保证重试不乱序 |
| **堆积治理** | 埋点/评价 topic 3 分区；Flink 支持 `--parallelism` 扩容；Outbox 独立线程限流重试；消费者失败重试 + DLQ；可通过 Kafka consumer group 查看 lag，必要时扩容消费实例/分区 |

查看消费者堆积：

```powershell
docker exec campus-repair-kafka /opt/bitnami/kafka/bin/kafka-consumer-groups.sh `
  --bootstrap-server localhost:9092 `
  --describe --group campus-evaluation-consumer
```

---

## 7. 启动与验证

### 7.1 启动 Kafka + Flink（真实链路）

```powershell
cd stream-job
.\start-real-stream.ps1
```

然后启动后端时设置：

```powershell
$env:STREAM_ENABLED = "true"
$env:EVALUATION_MQ_ENABLED = "true"
```

### 7.2 演示模式（无需 Kafka）

```powershell
cd stream-job
mvn -q -DskipTests package
java -jar target\stream-job-0.0.1-SNAPSHOT.jar --source=generator --window-seconds=10 --timeout-minutes=1
```

### 7.3 验证埋点画像

1. 打开前端页面，点击/点赞/收藏/分享或停留；
2. 查看「我的画像」页：事件数、点击/点赞/收藏/分享、平均停留、兴趣标签会实时变化；
3. 查看 `user_profile` 表由 Flink 写入。

### 7.4 验证评价事件链路

1. 开启 `EVALUATION_MQ_ENABLED=true`；
2. 学生提交评价；
3. 查 `mq_outbox`：出现 `message_id=EVALUATION_SUBMITTED:{orderId}`，成功后状态为 `SENT`；
4. 查 `mq_consume_log`：出现对应消息 ID（重复消费会跳过）；
5. 维修师傅通知中心出现评价通知；
6. 评分 ≥4 且维修结论非空时，知识审核页出现 `PENDING` 候选。

---

## 8. 相关代码文件索引

| 模块 | 文件 |
|---|---|
| 事件发布 | `backend/.../mq/StreamEventPublisher.java` |
| 评价 Outbox | `backend/.../mq/EvaluationEventOutbox.java`、`OutboxRelay.java`、`entity/MqOutbox.java` |
| 评价消费 | `backend/.../mq/EvaluationEventConsumer.java`、`EvaluationEventProcessor.java` |
| 埋点接收 | `backend/.../controller/TrackController.java`、`service/impl/TrackServiceImpl.java`、`dto/TrackEventRequest.java` |
| 前端埋点 | `frontend/src/utils/track.js` |
| 工单事件 | `backend/.../service/impl/RepairOrderServiceImpl.java`、`OrderProgressServiceImpl.java` |
| Flink 作业 | `stream-job/src/main/java/com/example/stream/StreamJob.java` |
| Flink 埋点画像 | `stream-job/.../TrackEvent.java`、`TrackEventParser.java`、`TrackGeneratorSource.java`、`ProfileProcessFunction.java`、`UserProfileRow.java`、`MysqlProfileSink.java` |
| SQL | `docs/sql/evaluation-event-mq.sql`、`docs/sql/track-profile.sql`、`docs/sql/stream-dashboard.sql` |
| 启动脚本 | `stream-job/start-real-stream.ps1`、`stop-real-stream.ps1` |

---

## 9. 注意事项与限制

- 本地 `docker-compose.yml` 是一个单 broker Kafka，适合演示；生产多副本需要设置 `replication.factor=3`、`min.insync.replicas=2` 等。
- 默认 `EVALUATION_MQ_ENABLED=false`，未启动 Kafka 时评价仍走同步逻辑；演示 Kafka 时务必设置 `true`。
- Outbox 发送失败会一直保留 `PENDING` 并退避重试，不会静默丢弃；可查 `mq_outbox.last_error` 排查。
- 评价事件消费者重试耗尽会投递 `campus-evaluation-event-DLQ`；没有自动重放工具，需要人工查看/重投。
- 埋点产生的 `track_event` 明细仍会写库，即使 Kafka 关闭也不影响埋点接口返回。
