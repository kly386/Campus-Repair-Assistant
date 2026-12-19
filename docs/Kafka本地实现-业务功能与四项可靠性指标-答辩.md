# Kafka 本地实现：业务功能与四项可靠性指标（答辩版）

> 本文按「本地怎么部署 → 承载哪些业务 → 四项指标怎么落地 → 答辩怎么答」组织。
> 行号基于当前仓库代码，路径相对项目根目录。
>
> 先给结论：本地 Kafka 不是只做演示，而是承载了三条真实业务旁路：
> **评价事件链路（Outbox + 独立消费者）**、**埋点画像链路（Flink 消费）**、**工单事件链路（Flink 统计/超时预警）**。
> 其中评价链路是可靠性设计最完整的一条，答辩时优先讲它。

---

## 1. 本地 Kafka 拓扑与配置

### 1.1 本地部署形态

```yaml
# docker-compose.yml:120-137
kafka:
  image: bitnami/kafka:3.7
  container_name: campus-repair-kafka
  profiles: ["stream"]          # 默认不启动，按需开启
  ports: ["9092:9092"]
  KAFKA_CFG_PROCESS_ROLES: "controller,broker"   # KRaft，无需 ZooKeeper
  KAFKA_CFG_LISTENERS: "PLAINTEXT://:9092,CONTROLLER://:9093"
  KAFKA_CFG_ADVERTISED_LISTENERS: "PLAINTEXT://localhost:9092"
  KAFKA_CFG_AUTO_CREATE_TOPICS_ENABLE: "true"
```

| 项目 | 本地实现 | 代码位置 |
|---|---|---|
| 启动方式 | Docker Compose `--profile stream`，单 broker、KRaft 模式 | `docker-compose.yml:120-137` |
| 对外地址 | `localhost:9092` | `docker-compose.yml:131-133` |
| Topic 创建 | 启动脚本幂等创建，避免 Flink 启动时 topic 不存在 | `stream-job/start-real-stream.ps1:43-48` |
| 总开关 | `STREAM_ENABLED`，关闭后不建立任何 Kafka 连接 | `application.properties:159` |
| 评价链路开关 | `EVALUATION_MQ_ENABLED`，默认 false，保持同步兜底 | `application.properties:166` |

### 1.2 Topic 与业务分工

| Topic | 分区数 | 消息 Key | 生产者 | 消费者 | 业务功能 |
|---|---:|---|---|---|---|
| `campus-evaluation-event` | 3 | `orderId` | `EvaluationEventOutbox` + `OutboxRelay` | `EvaluationEventConsumer` | 评价后通知师傅、生成知识候选 |
| `campus-evaluation-event-DLQ` | 1 | 原消息 key | `EvaluationEventConsumer` | 人工/后续工具 | 评价事件重试耗尽后的死信 |
| `campus-track-event` | 3 | `userId` | `StreamEventPublisher.publishTrack` | Flink `StreamJob` | 实时计算用户画像特征 |
| `campus-order-event` | 1 | `orderId` | `publishSubmitted/publishTransition` | Flink `StreamJob` | 工单窗口统计、超时预警 |

> 本地是单 broker，副本因子为 1，适合课程演示；生产环境应使用 3 副本并设置 `min.insync.replicas=2`，否则 broker 宕机时仍可能丢数据。

---

## 2. 业务功能代码讲解

### 2.1 评价事件链路：Outbox + Kafka + 幂等消费

这是本地 Kafka 可靠性设计最完整的业务链路，解决了「数据库已提交、消息发不出去」的经典一致性问题。

#### 第一步：业务提交与 Outbox 同事务

`EvaluationServiceImpl.submit()` 整体带 `@Transactional`（`EvaluationServiceImpl.java:64-112`）：

| 步骤 | 行号 | 业务动作 |
|---|---|---|
| 校验工单状态、评价权限、一单一评 | `68-85` | 只有已完成工单的学生本人/管理员可评价 |
| 保存评价记录 | `97` | 写 `order_evaluation` |
| 写 Outbox | `99-102` | Kafka 开启且 Outbox 可用时，调用 `evaluationEventOutbox.enqueue(...)` |
| 失败降级 | `103-109` | Outbox 不可用时走原来的同步通知/知识候选，保证功能可用 |

关键点：评价记录和 `mq_outbox` 在**同一个数据库事务**里提交，要么都成功，要么都回滚，不会出现“评价成功但事件没落库”。

`EvaluationEventOutbox.enqueue()`（`EvaluationEventOutbox.java:91-133`）：

| 设计 | 行号 | 说明 |
|---|---|---|
| 稳定消息 ID | `95-98` | `EVALUATION_SUBMITTED:{orderId}`，同一工单永远同一条消息 |
| 组装业务事件 | `100-114` | 评价、工单、师傅、评分、维修结论等字段 |
| 写 Outbox | `116-125` | `status=PENDING`，`message_key=orderId`（`119`） |
| 失败降级 | `128-132` | 写 Outbox 失败返回 false，由调用方走同步分支 |

#### 第二步：OutboxRelay 异步投递 Kafka

`OutboxRelay` 使用独立后台线程，不占用公共 `@Scheduled` 调度池（`OutboxRelay.java:38-49`），避免 Kafka 抖动影响派单、画像等其他定时任务。

```text
PENDING 且 next_retry_at <= now
        │  ORDER BY id ASC
        ▼
sendRaw(topic, key, payload)  ← 同步等待 Broker 确认（10 秒超时）
        ├─ 成功：status=SENT，清空 next_retry_at/last_error
        └─ 失败：retry_count+1，指数退避 2/4/8/.../60 秒，保持 PENDING
```

| 逻辑 | 行号 | 说明 |
|---|---|---|
| 查询待发送消息 | `OutboxRelay.java:75` | `findPendingDue(now)` |
| 同步确认发送 | `77` | 调用 `StreamEventPublisher.sendRaw` |
| 成功标记 SENT | `79-83` | 只有 Broker 确认后才标记 |
| 失败指数退避 | `85-92` | `min(60, 1 << min(retry,6))` 秒 |
| 保序处理 | `96-99` | 发送失败立即 `break`，不处理后续消息，避免后发先至 |
| 扫描 SQL | `MqOutboxRepository.java:19-26` | `ORDER BY m.id ASC`，按入库顺序投递 |

#### 第三步：EvaluationEventConsumer 手动确认消费

消费者没有使用 Spring `@KafkaListener`，而是原生 `KafkaConsumer` + 独立线程（`EvaluationEventConsumer.java:87-122`），目的是完全掌控 offset 提交、重试、DLQ 和单条处理顺序。

| 配置/逻辑 | 行号 | 作用 |
|---|---|---|
| `enable.auto.commit=false` | `93` | 关闭自动提交，业务成功后才提交 |
| `auto.offset.reset=earliest` | `94` | 新消费组从最早消息开始，避免漏消费 |
| `max.poll.records=1` | `95` | 单条拉取，严格按 offset 处理 |
| 处理成功提交 offset | `128` | `commitSync(offset + 1)` |
| 处理失败回退 offset | `129-135` | `seek` 回当前消息，不提交、不跳过 |
| 单条重试 3 次 | `36`、`138-152` | 3 次仍失败进入 DLQ |
| DLQ 成功后再提交 | `153-156` | 防止“原消息没处理、offset 却已提交” |

#### 第四步：EvaluationEventProcessor 业务副作用

`EvaluationEventProcessor.process()` 带 `@Transactional`（`EvaluationEventProcessor.java:36-59`）：

1. 用 `mq_consume_log` 的 `message_id` 唯一键做幂等（`47-53`）。
2. 写维修师傅 `EVALUATION` 通知（`55`、`61-89`）。
3. 评分 `>=4` 且维修结论非空时，生成 `PENDING` 知识候选（`56`、`91-126`），仍由管理端审核，不自动入库。

**业务价值一句话**：评价提交后，师傅能收到通知；高质量维修结论能沉淀为知识候选；整个过程与评价主事务解耦，Kafka 故障时不阻塞学生评价。

### 2.2 埋点画像链路：Kafka + Flink

```text
前端 track.js
  └─ POST /api/track
       └─ TrackServiceImpl.report()
            ├─ 写 track_event 明细
            ├─ 内存原子累加（毫秒级查询兜底）
            └─ publishTrack(key=userId)
                 └─ campus-track-event
                      └─ Flink KafkaSource
                           └─ TrackEventParser → keyBy(userId)
                                └─ ProfileProcessFunction（ValueState 累加 + MapState 去重）
                                     └─ user_profile（幂等 upsert）
```

| 业务环节 | 行号 | 说明 |
|---|---|---|
| 前端生成稳定 `eventId` | `frontend/src/utils/track.js:34-37` | 供 Flink 消费端幂等去重 |
| 后端校验并归一化 | `TrackServiceImpl.java:88-99` | 白名单 7 类事件，停留时长截断 |
| 明细落库 | `TrackServiceImpl.java:117-122` | `track_event`，失败不影响前端 |
| 发 Kafka | `TrackServiceImpl.java:124-126` | 调用 `publishTrack`，失败只告警 |
| 构造消息 | `StreamEventPublisher.java:182-208` | JSON 字段与 Flink POJO 对应 |
| 分区键 | `StreamEventPublisher.java:199-200` | `key=userId` |
| Flink 消费 | `StreamJob.java:126-138` | `KafkaSource`，group 为 `campus-stream-job-track` |
| 状态聚合 | `ProfileProcessFunction.java:51-89` | 按用户累加点击/点赞/收藏/分享/停留 |
| 去重 | `ProfileProcessFunction.java:52-55` | `MapState` 按 `eventId` 去重，24h TTL |
| 落库 | `MysqlProfileSink.java:24-35` | `ON DUPLICATE KEY UPDATE` |

**业务价值一句话**：用户点一下、停留多久，画像能秒级变化；Flink 把“每次全表聚合”改成“来一条只做一次加法”。

### 2.3 工单事件链路：旁路统计与超时预警

| 业务触发点 | 行号 | 发布方法 | Key |
|---|---|---|---|
| 学生创建工单 | `RepairOrderServiceImpl.java:89-95` | `publishSubmitted` | `orderId` |
| 工单状态流转 | `OrderProgressServiceImpl.java:167-170` | `publishTransition` | `orderId` |
| Kafka 消息构造 | `StreamEventPublisher.java:136-150` | `buildEvent` | `orderId` |
| 实际发送 | `StreamEventPublisher.java:152-163` | `producer.send(new ProducerRecord<>(topic, key, json))` | `orderId` |

Flink 侧消费后做两件事：滚动窗口统计写入 `stream_window_stat`，按 `orderId` 的 `ValueState + Timer` 做超时预警写入 `stream_timeout_alert`（`StreamJob.java:101-121`）。

### 2.4 不要混淆：进程内队列不是 Kafka

`OrderMessageQueue` 是 JDK `ArrayBlockingQueue` 实现的**单进程内存队列**（`OrderMessageQueue.java:30-35`），用于工单提交后异步自动派单：

- 有界容量 1024，满时拒绝生产者，防止内存被压垮（`30-31`、`59-68`）。
- 单消费者线程 + 最多重试 3 次（`96-132`）。
- 进程重启消息即丢失，不具备 Kafka 的持久化、跨进程、可回放能力。

答辩口径：**自动派单用进程内队列做轻量削峰；跨进程的画像、评价、工单事件才走 Kafka**。两者定位不同，不是重复建设。

---

## 3. 四项指标靶向回答

### 3.1 指标一：消息丢失（三端确认方法）

先明确“三端”：

| 端 | 要确认什么 | 本项目实现 | 代码依据 |
|---|---|---|---|
| 生产端 | 消息是否成功交给 Broker | Outbox 同事务 + `sendRaw().get(10s)`，确认后才标记 `SENT`；普通事件用回调记录失败 | `EvaluationEventOutbox.java:91-133`；`OutboxRelay.java:75-99`；`StreamEventPublisher.java:105-118` |
| Broker 端 | 是否写入并达到确认条件 | `acks=all`，等待 ISR 确认；Producer 幂等 + 无限重试 | `StreamEventPublisher.java:68-76` |
| 消费端 | 业务是否处理成功 | 关闭自动提交，处理成功才 `commitSync`；失败 `seek` 回退；重试 3 次后进 DLQ，DLQ 成功才提交 | `EvaluationEventConsumer.java:93-96,124-157` |

**三段闭环怎么讲：**

1. **生产端不丢**：评价事件不是“先发 Kafka 再写库”，而是“评价 + Outbox 同一事务落库”，后台线程再投递。即使 Kafka 当时不可用，消息仍在 `mq_outbox` 里保持 `PENDING`，恢复后继续重试。
2. **Broker 端确认**：`acks=all` 表示 Leader 等待 ISR 中所有副本确认后才返回；`sendRaw` 用 `.get(10, TimeUnit.SECONDS)` 同步等待这个确认，确认失败不会误标 `SENT`。
3. **消费端不丢**：`enable.auto.commit=false`，业务处理成功后才提交 offset；处理失败 `seek` 回原 offset，宁可重复也不跳过；重试耗尽先写 DLQ，DLQ 成功后才提交原消息 offset。

**Flink 埋点侧对应实现：**

- `StreamJob.java:70-77` 开启 checkpoint，5 秒一次。
- `StreamJob.java:131-132` 设置 `commit.offsets.on.checkpoint=true`，checkpoint 成功后才提交 offset。
- `MysqlProfileSink.java:61-76` 写库失败重连后仍失败则抛异常，触发 Flink 从 checkpoint 重放，不静默丢数据。

**必须主动交底的边界：**

- 本地单 broker、副本因子 1，`acks=all` 只能确认到当前唯一副本；生产要 3 副本 + `min.insync.replicas=2`。
- 埋点/工单链路是旁路异步发送，失败只告警，不阻塞业务；真正要求“业务消息不丢”的是评价链路的 Outbox 方案。
- DLQ 目前没有自动重放工具，需要人工查看/重投。

**一句话答辩：**
> 生产端用 Outbox 同事务 + 同步确认，Broker 端用 `acks=all`，消费端用“处理成功才提交 offset + 失败 seek + DLQ 兜底”，三端都确认后才算这条消息完成。

### 3.2 指标二：消息重复（幂等去重）

Kafka 默认是“至少一次”，网络抖动、重试、消费者重启都可能重复，所以项目在不同层都放了幂等键。

| 层级 | 幂等键 | 去重手段 | 代码依据 |
|---|---|---|---|
| 生产端 | `messageId = EVALUATION_SUBMITTED:{orderId}` | Outbox 表 `message_id` 唯一键；`existsByMessageId` 先查再写 | `EvaluationEventOutbox.java:95-98`；`evaluation-event-mq.sql:24` |
| Broker/Producer | Producer 幂等 | `enable.idempotence=true`，防止同会话重试产生重复/乱序 | `StreamEventPublisher.java:70-72` |
| 消费端（评价） | `messageId` | `INSERT IGNORE INTO mq_consume_log`，唯一键冲突返回 0 直接跳过 | `EvaluationEventProcessor.java:47-53`；`evaluation-event-mq.sql:36` |
| 业务副作用（评价） | `source_order_id` | 生成知识候选前 `existsBySourceOrderId` 查重 | `EvaluationEventProcessor.java:97-100` |
| 消费端（埋点） | 前端 `eventId` | Flink `MapState` 去重，24 小时 TTL | `ProfileProcessFunction.java:37-48,52-55` |
| 结果落库（画像） | `user_id` | `ON DUPLICATE KEY UPDATE` 幂等 upsert | `MysqlProfileSink.java:24-35`；`track-profile.sql:54` |

**为什么 Producer 幂等还不够？**

Producer 幂等只保证“同一个 Producer 会话内重试不重复”，但以下场景仍会重复：

- 应用重启后 Outbox 重新投递；
- 消费者处理成功但提交 offset 前宕机；
- 跨会话、跨实例的重复发送。

所以必须有业务级幂等：评价用 `mq_consume_log` 唯一键，埋点用 `eventId` 状态去重，画像是“可重算”的累计值，用 upsert 兜底。

**一致性口径：**
> Kafka 侧是“至少一次”，项目通过“稳定业务键 + 唯一约束 + 幂等 upsert”达到业务效果上的“不重”。答辩时不要直接说 Kafka 端到端 exactly-once。

### 3.3 指标三：消息不乱序（分区键）

Kafka 只保证**同一分区内**按 offset 有序，所以项目把所有需要保序的实体固定成同一个 key。

| 业务 | Key | 作用 | 代码依据 |
|---|---|---|---|
| 工单创建/状态流转 | `orderId` | 同一工单的事件按发生顺序进入同一分区 | `StreamEventPublisher.java:158` |
| 埋点画像 | `userId` | 同一用户的行为顺序稳定，Flink 按用户聚合 | `StreamEventPublisher.java:199-200` |
| 评价事件 | `orderId` | 同一工单评价事件固定同分区；Outbox 按 id 顺序投递 | `EvaluationEventOutbox.java:119`；`MqOutboxRepository.java:24` |

**消费端如何配合保序：**

- `EvaluationEventConsumer` 使用**单线程 + `max.poll.records=1` + 手动提交**（`88-96`、`124-136`），逐条处理，失败 `seek` 回原 offset，不会跳过前面的消息去处理后面的。
- `OutboxRelay` 查询按 `ORDER BY id ASC`（`MqOutboxRepository.java:24`），发送失败立即 `break`（`OutboxRelay.java:96-99`），避免后一条先成功、前一条还在重试。
- Flink 侧 `keyBy(userId)`（`StreamJob.java:148-158`）后，同一用户状态只在一个并行子任务中更新。

**边界：**
- 增加分区数时，默认分区器对同一 key 的映射可能变化，扩容期间要评估顺序影响；本地固定 3 分区，避免频繁变更。
- 多消费者实例时，Kafka 保证的是“分区内有序”，不是“全局有序”；项目只要求同一业务实体有序，所以按 `orderId/userId` 分区即可。

**一句话答辩：**
> 需要保序的实体全部做消息 key：工单和评价用 `orderId`，埋点用 `userId`；同一 key 固定同一分区，再配合单条消费、失败回退 offset、Outbox 按 id 顺序投递，保证同一业务实体不乱序。

### 3.4 指标四：堆积治理处理技术

堆积治理分四层：**入口削峰、分区并行、消费限流、失败隔离**。

| 层次 | 技术手段 | 代码/配置依据 | 适用场景 |
|---|---|---|---|
| 入口削峰 | Kafka 作为缓冲队列，生产端异步发送，业务请求不等待下游 | `StreamEventPublisher.java:152-163,182-212` | 埋点高峰、评价集中提交 |
| 进程内削峰 | 有界 `ArrayBlockingQueue`，满时拒绝，防止内存被打爆 | `OrderMessageQueue.java:30-35,59-68` | 单机自动派单，非 Kafka |
| 分区并行 | 埋点/评价 topic 3 分区；Flink `--parallelism` 可调，建议不超过分区数 | `start-real-stream.ps1:44-47`；`StreamJob.java:57,69` | 消费能力不足、lag 持续上涨 |
| 消费限流 | 评价消费者 `max.poll.records=1`，单条处理，优先保证顺序和可重试 | `EvaluationEventConsumer.java:95` | 评价事件要求严格顺序 |
| 失败隔离 | 单条重试 3 次后进 DLQ，避免坏消息无限阻塞分区 | `EvaluationEventConsumer.java:36,138-157` | 脏数据、下游暂时不可用 |
| 重试节流 | Outbox 指数退避，最长 60 秒；独立线程，不阻塞其他定时任务 | `OutboxRelay.java:38-49,85-92` | Kafka 抖动、Broker 不可用 |
| 扫描优化 | `(status, next_retry_at)` 联合索引，只扫到期 PENDING | `evaluation-event-mq.sql:25` | Outbox 消息量大 |
| 可观测 | 消费者组 lag、Outbox `PENDING` 数量、`retry_count/last_error` | `OutboxRelay.java:85-92`；`evaluation-event-mq.sql:17-20` | 日常巡检、答辩演示 |

**堆积治理的判断顺序（答辩可背）：**

1. 先看 lag：是持续上涨还是短时峰值。
2. 短时峰值：Kafka 缓冲 + Outbox 退避即可吸收，不必立刻扩容。
3. 持续上涨：先确认消费者是否被单条坏消息拖住；有 DLQ 则坏消息隔离后恢复。
4. 仍不足：增加消费者实例（不超过分区数）或增加分区；Flink 调大 `--parallelism`。
5. 最后才考虑扩 broker/磁盘，本地单 broker 不适合真实高并发。

**本地限制（主动交底）：**

- 单 broker、单消费者线程、`max.poll.records=1`，吞吐有限，定位是课程演示。
- `campus-order-event` 只有 1 分区，是工单链路的天然瓶颈；埋点/评价为 3 分区。
- 评价消费者的 3 次重试是同步 sleep，极端情况下会拉长单条处理时间，但 `max.poll.interval.ms=300000` 留出了足够空间。
- DLQ 没有自动重放，需要人工处理。

**查看堆积的命令：**

```powershell
docker exec campus-repair-kafka /opt/bitnami/kafka/bin/kafka-consumer-groups.sh `
  --bootstrap-server localhost:9092 `
  --describe --group campus-evaluation-consumer
```

---

## 4. 答辩话术

### 4.1 30 秒总述

> 本地 Kafka 用 Docker Compose 的 KRaft 单节点启动，承载三条业务旁路：评价事件走 Outbox + 独立消费者，埋点和工单事件交给 Flink。可靠性上，生产端有 Outbox 同事务和同步确认，Broker 端 `acks=all`，消费端手动提交 offset、失败回退、重试耗尽进 DLQ；重复用稳定业务键和唯一约束做幂等；顺序用 `orderId/userId` 做分区键；堆积用 3 分区、Flink 并行度、Outbox 退避和 DLQ 分层治理。

### 4.2 2 分钟版（按四项指标展开）

> 第一，消息不丢。评价链路不是直接发 Kafka，而是评价记录和 `mq_outbox` 在同一个事务里提交，后台 `OutboxRelay` 再投递；只有 `sendRaw().get()` 拿到 Broker 确认后才标记 `SENT`。Broker 端 `acks=all`，消费端关闭自动提交，业务成功才 `commitSync`，失败 `seek` 回退，重试 3 次还失败就进 DLQ，DLQ 成功后才提交原 offset。
>
> 第二，消息不重。生产端用固定 `messageId=EVALUATION_SUBMITTED:orderId`，Outbox 表有唯一键；消费端用 `mq_consume_log` 的唯一键 + `INSERT IGNORE` 做幂等，知识候选再用 `sourceOrderId` 查重；埋点用前端 `eventId`，Flink 用 24 小时 TTL 的 `MapState` 去重，画像落库用唯一键 upsert。
>
> 第三，消息不乱序。工单和评价用 `orderId` 做 key，埋点用 `userId` 做 key，同一实体固定同一分区；消费端单线程、单条拉取、失败回退 offset；Outbox 按 id 顺序投递，失败就停，避免后发先至。
>
> 第四，堆积治理。Kafka 先做缓冲，埋点/评价 3 分区支持水平扩容；Flink 用 `--parallelism` 扩容；评价消费者用单条处理和 DLQ 隔离坏消息；Outbox 用指数退避和联合索引降低扫描压力。日常通过 consumer group lag 和 Outbox 的 `PENDING/retry_count` 做监控。

### 4.3 高频追问

| 问题 | 回答要点 |
|---|---|
| 为什么不用 `@KafkaListener`？ | 需要完全掌控手动提交、单条重试、`seek` 回退和 DLQ，原生 `KafkaConsumer` 更直观；Spring 方案也能做，但本地选择显式控制。 |
| Outbox 和直接发 Kafka 有什么区别？ | 直接发存在“数据库提交成功、Kafka 发送失败”的不一致；Outbox 把业务和消息放同一事务，后台补偿投递，保证最终一致。 |
| Producer 幂等是否等于不重复？ | 不等于。只保证单会话重试不重复，跨会话、跨实例、消费端重复仍需业务幂等键。 |
| 为什么评价消费者一次只拉一条？ | 评价事件要求同一 `orderId` 严格按顺序，单条处理便于失败回退和精确提交；吞吐换顺序可靠性。 |
| 堆积了怎么办？ | 先看 lag 趋势；坏消息进 DLQ；再扩消费者/分区或 Flink 并行度；本地单 broker 只适合演示。 |
| 本地单 broker 怎么保证不丢？ | 代码层面已经做了三端确认，但单副本无法抵御 broker 宕机；生产要 3 副本 + `min.insync.replicas=2`。 |

---

## 5. 代码索引速查

| 主题 | 文件 | 关键行 |
|---|---|---|
| Kafka 本地容器 | `docker-compose.yml` | `120-137` |
| Topic 创建 | `stream-job/start-real-stream.ps1` | `43-48` |
| Kafka 配置开关 | `backend/src/main/resources/application.properties` | `159-171` |
| Producer 可靠性参数 | `backend/.../mq/StreamEventPublisher.java` | `57-83` |
| 同步确认发送 | `backend/.../mq/StreamEventPublisher.java` | `105-118` |
| 工单/埋点发送与 key | `backend/.../mq/StreamEventPublisher.java` | `152-163`、`182-212` |
| 评价提交与 Outbox | `backend/.../service/impl/EvaluationServiceImpl.java` | `64-112` |
| Outbox 入队 | `backend/.../mq/EvaluationEventOutbox.java` | `91-133` |
| Outbox 中继 | `backend/.../mq/OutboxRelay.java` | `38-101` |
| Outbox 查询 SQL | `backend/.../repository/MqOutboxRepository.java` | `19-26` |
| 评价消费者 | `backend/.../mq/EvaluationEventConsumer.java` | `87-157` |
| 评价业务处理 | `backend/.../mq/EvaluationEventProcessor.java` | `36-126` |
| Outbox/去重表 | `docs/sql/evaluation-event-mq.sql` | `11-37` |
| 进程内队列 | `backend/.../mq/OrderMessageQueue.java` | `30-35`、`59-68`、`115-132` |
| Flink 埋点消费 | `stream-job/.../StreamJob.java` | `126-161` |
| Flink checkpoint | `stream-job/.../StreamJob.java` | `70-77`、`131-132` |
| 埋点状态去重 | `stream-job/.../ProfileProcessFunction.java` | `37-55` |
| 画像幂等落库 | `stream-job/.../MysqlProfileSink.java` | `24-35`、`61-76` |
