# Flink + Kafka：埋点采集与实时特征计算代码理解

> 本文用于答辩讲解，按「技术栈 → 谁负责 → 用什么工具 → 代码逻辑」组织。
> 所有行号基于当前仓库代码，路径相对项目根目录。

---

## 1. 一句话总览

系统把用户行为埋点从前端采集到后端，后端在落库的同时把事件旁路投递到 Kafka，再由独立的 Flink 作业按 `userId` 做有状态累加，实时计算用户画像特征并幂等写入 `user_profile`。

```
浏览器 track.js
   │ POST /api/track（带登录态）
   ▼
TrackController → TrackServiceImpl
   ├─ ① 明细写 MySQL：track_event
   ├─ ② 旁路发 Kafka：campus-track-event（key = userId）
   └─ ③ 本机内存累加：ConcurrentHashMap（毫秒级查询兜底）
                              │
                              ▼
                    Flink stream-job
   KafkaSource → TrackEventParser → keyBy(userId)
        → ProfileProcessFunction（ValueState 累加 + MapState 去重）
        → MysqlProfileSink（upsert）
        → MySQL：user_profile
                              │
                              ▼
              前端「我的画像」GET /api/profile/me
```

**总体定位**：这是一条**旁路实时链路**。埋点上报、Kafka、Flink 任一环节异常，只记录日志或停止更新画像，不影响报修、派单等主业务流程。

---

## 2. 技术栈与职责分工

| 层次 | 谁负责 | 用什么工具 | 核心职责 | 代码位置 |
|---|---|---|---|---|
| 采集层 | 前端埋点 SDK | 原生 `fetch`、Vue Router、`visibilitychange/pagehide` | 采集点击、点赞、收藏、分享、停留时长，保留 pageview/impression 事件类型；生成 `eventId/sessionId` | `frontend/src/utils/track.js` |
| 接入层 | 后端埋点接口 | Spring MVC、Jakarta Validation | 暴露 `POST /api/track`，`userId` 从登录态取 | `backend/.../controller/TrackController.java:47-56` |
| 业务层 | 埋点服务 | Spring Service、JPA、`ConcurrentHashMap` | 校验、归一化、明细落库、发 Kafka、内存实时累加 | `backend/.../service/impl/TrackServiceImpl.java:88-149` |
| 消息层 | Kafka | Kafka 3.7（KRaft 单节点）、`KafkaProducer` | 解耦后端与 Flink；削峰、缓冲、可回放；按 key 保序 | `docker-compose.yml:120-137`、`StreamEventPublisher.java` |
| 计算层 | Flink 作业 | Flink 1.18.1、Kafka Connector 3.0.2-1.18、Keyed State、Checkpoint | 按 `userId` 有状态聚合实时特征 | `stream-job/src/main/java/com/example/stream/*` |
| 存储层 | MySQL | JDBC、`INSERT ... ON DUPLICATE KEY UPDATE` | 存明细 `track_event` 与画像快照 `user_profile` | `docs/sql/track-profile.sql:15-55` |
| 展示层 | 前端画像页 | Vue、Axios | 查询实时画像、交互图、推荐、最近埋点 | `frontend/src/api/profile.js:5` |

版本依据：`stream-job/pom.xml:17-18` 固定 Flink `1.18.1`、Kafka Connector `3.0.2-1.18`；后端 Kafka 客户端在 `backend/pom.xml:116-120` 引入。

---

## 3. 采集链路：前端 → 后端 → Kafka

### 3.1 前端采集（`frontend/src/utils/track.js`）

**设计要点：事件模型统一，不在业务页面散写上报代码。**

| 逻辑 | 行号 | 说明 |
|---|---|---|
| 统一上报函数 | `47-83` | 组装 `eventId/eventType/targetType/targetId/page/durationMs/sessionId`，POST `/api/track` |
| 未登录不上报 | `52-56` | 没有 token 直接返回，避免无意义的 401 |
| 页面卸载可靠上报 | `67-76` | `fetch(..., { keepalive: true })` + `Authorization`、`X-Client-Fingerprint`，比 `sendBeacon` 更适合带鉴权头的场景 |
| 稳定事件 ID | `34-37` | 每条事件生成 UUID，用于 Kafka/Flink 消费端幂等去重 |
| 停留时长采集 | `98-131` | 路由切换、`visibilitychange`、`pagehide` 时用「离开时间 - 进入时间」计算，避免 `setInterval` 被后台节流 |
| 最短停留过滤 | `18-19`、`85-90` | 小于 1500ms 的停留不上报，避免污染平均停留时长 |
| 结构化点击采集 | `133-152` | 事件委托捕获 `[data-track-type]`，业务页面只加属性、不写上报代码 |
| 全局安装一次 | `frontend/src/main.js:8,12` | `installTracker(router)` 在应用启动时注册 |

> 当前 `router.afterEach` 只上报停留时长，不再自动上报 pageview；`pageview/impression` 仍保留在前后端事件白名单中，可按业务需要手动调用 `track()`。

**答辩表述**：前端负责“采准”，重点是停留时长算法、页面卸载可靠上报、登录态鉴权，以及用 `eventId` 为下游去重提供依据。

### 3.2 后端接收与分发（`TrackServiceImpl.java:88-149`）

一次上报在服务端完成三件事：

1. **校验与归一化**
   - 事件白名单只允许 7 类：`pageview/impression/click/like/favorite/share/stay`（`54-55`、`93-97`）。
   - 非 `stay` 事件停留时长强制为 0，`stay` 超过 30 分钟截断（`99`、`223-229`）。
   - 前端未传 `eventId` 时服务端补 UUID（`100-103`）。
2. **明细落库**
   - 组装 `TrackEvent` 实体，`userId` 和 `eventTime` 由服务端写入，防伪造、防篡改（`106-114`）。
   - 写 `track_event` 失败只告警，不影响前端主流程（`117-122`）。
3. **旁路投递 Kafka + 本机实时累加**
   - 调用 `streamEventPublisher.publishTrack(...)` 发到 `campus-track-event`（`124-126`）。
   - 同时用 `ConcurrentHashMap<Long, FeatureAcc>` 做内存原子累加（`128-148`），供 `/api/profile/me` 毫秒级读取。
   - 另有 `@Scheduled` 每 5 分钟把内存快照刷入 `user_profile`（`195-217`），作为单机兜底。

**为什么既写内存又上 Flink？**
- 内存累加：单机查询快，适合课堂演示和接口兜底。
- Flink 累加：计算可水平扩展、状态可 checkpoint 恢复，是多实例/生产化方向。两者计算规则保持一致（活跃度阈值、兴趣标签规则在 `ProfileProcessFunction` 与 `TrackServiceImpl` 中相同）。

### 3.3 Kafka 生产端（`StreamEventPublisher.java`）

| 逻辑 | 行号 | 说明 |
|---|---|---|
| 总开关与地址 | `41-51` | `app.stream.enabled`、bootstrap、工单 topic、埋点 topic |
| 延迟初始化 | `57-83` | 开关关闭时不创建任何连接，对主系统零影响 |
| 可靠性参数 | `68-76` | `acks=all` + `enable.idempotence=true` + 无限重试 + 有界超时 |
| 埋点发送 | `182-212` | 组装 JSON，发送到 `campus-track-event` |
| 分区键 | `199-200` | `key = userId`，保证同一用户埋点进入同一分区、按顺序计算 |
| 异步回调 | `200-208` | 成功记录 topic/partition/offset，失败只告警，不抛业务异常 |

配置入口：`backend/src/main/resources/application.properties:159-162`。
Topic 创建：`stream-job/start-real-stream.ps1:43-45` 中幂等创建，`campus-track-event` 为 **3 分区**；同一 `userId` 仍固定进同一分区，多分区用于并发消费与堆积治理。

---

## 4. Flink 实时特征计算

### 4.1 作业主流程（`stream-job/src/main/java/com/example/stream/StreamJob.java`）

埋点支线在 `126-161`：

| 步骤 | 行号 | 代码动作 | 作用 |
|---|---|---|---|
| 选择数据源 | `126-138` | `source=kafka` 时用 `KafkaSource` 消费 `campus-track-event`；否则用 `TrackGeneratorSource` 生成演示数据 | 支持真实链路与无 Kafka 演示两种模式 |
| 消费位点 | `131-132`、`172-179` | 默认 `committed`，无提交位点时从最早开始；checkpoint 成功后提交 offset | 避免作业启动前消息丢失 |
| 反序列化 | `141-145` | `TrackEventParser` 把 JSON 转 `TrackEvent`，并过滤 `null/userId` 为空的数据 | 单条脏数据不拖垮作业 |
| 按用户分组 | `148-158` | `keyBy(userId)` + `ProfileProcessFunction` | 同一用户的事件进入同一并行子任务，状态隔离 |
| 结果落库 | `161` | `MysqlProfileSink` 写 `user_profile` | 画像快照持久化 |

可靠性配置在 `67-77`：每 5 秒一次 checkpoint，`AT_LEAST_ONCE`，限制并发 checkpoint、设置超时与连续失败容忍次数。并行度由 `--parallelism` 控制（`69`），扩容时建议不超过 topic 分区数。

**为什么这里不用窗口？**
用户画像是“累计特征”，不是“每 10 秒的区间统计”，所以用 `keyBy + ValueState` 持续累加；工单统计那条线才用 `windowAll` 滚动窗口（`103-107`）。

### 4.2 事件解析（`TrackEventParser.java:17-28`）

- 空消息直接返回 `null`。
- Jackson 反序列化失败时记录 `warn` 并返回 `null`。
- 下游 `filter(event -> event != null && event.userId != null)` 统一丢弃脏数据（`StreamJob.java:144`）。

`TrackEvent` 字段与后端发送 JSON 一一对应，见 `TrackEvent.java:15-23`：`eventId/userId/eventType/targetType/targetId/page/durationMs/sessionId/eventTime`。

### 4.3 核心：实时特征聚合（`ProfileProcessFunction.java`）

这是整条链路最值得答辩展开的类。

| 逻辑 | 行号 | 说明 |
|---|---|---|
| 状态声明 | `32-35` | `ValueState<ProfileAcc>` 存每个用户的累计画像；`MapState<String, Boolean>` 存已处理 `eventId` |
| 状态初始化与 TTL | `37-48` | 去重集合设置 24 小时 TTL，避免状态无限膨胀 |
| 幂等去重 | `52-55` | 已处理的 `eventId` 直接返回，解决 Kafka/Flink 至少一次投递带来的重复计算 |
| 总量与分类累加 | `57-76` | `total++`；按 `click/like/favorite/share/stay` 分别累加；`stay` 时长按 30 分钟截断 |
| 维度统计 | `77-82` | `targetType`、`page` 计数，用于计算最常交互对象和最常访问页面 |
| 状态更新与输出 | `84-88` | 更新 `ValueState`、记录 `eventId`，并立刻输出一条最新画像 |
| 结果组装 | `91-107` | 计算平均停留、最热对象/页面、活跃度、兴趣标签 |
| 活跃度规则 | `110-118` | `>=50` 高活跃，`>=15` 中活跃，否则低活跃 |
| 兴趣标签规则 | `120-149` | 点赞 >=5 互动型；收藏 >=3 内容沉淀型；分享 >=2 传播型；平均停留 >=30s 深度浏览、<5s 浅层浏览；最热对象为报修/工单则报修高频，为知识库则知识库常客 |
| 累加器结构 | `159-172` | 每个用户一份：总计数、各行为计数、停留总时长、对象/页面计数 Map |

**答辩表述**：Flink 把“重复计算全表”变成“来一条只做一次加法”。状态按 `userId` 隔离，天然支持同一用户行为顺序计算；`eventId` 去重 + 幂等 Sink 保证“至少一次”语义下结果不重复。

### 4.4 结果落库（`MysqlProfileSink.java`）

| 逻辑 | 行号 | 说明 |
|---|---|---|
| Upsert SQL | `24-35` | `INSERT ... ON DUPLICATE KEY UPDATE`，有则更新、无则插入 |
| 写入与重连 | `61-76` | 首次失败尝试重连重写；仍失败则抛异常，让 Flink 从 checkpoint 重放 |
| 参数绑定 | `78-93` | 按画像字段逐项写入，`snapshot_time = NOW()` |
| 资源关闭 | `104-120` | 关闭 `PreparedStatement` 与 `Connection` |

幂等基础是 `user_profile` 表的唯一键 `uk_profile_user(user_id)`（`docs/sql/track-profile.sql:54`）。因此作业重启、失败重放不会产生重复用户行。

---

## 5. 可靠性、一致性与边界（答辩重点）

| 目标 | 实现手段 | 代码依据 |
|---|---|---|
| 不丢 | Producer `acks=all` + 幂等 + 无限重试；Flink checkpoint 成功后才提交 offset；Sink 写失败抛异常触发重放 | `StreamEventPublisher.java:68-76`；`StreamJob.java:70-77,131-132`；`MysqlProfileSink.java:61-76` |
| 不重 | 前端稳定 `eventId`；Flink `MapState` 去重（24h TTL）；`user_profile` 唯一键 + upsert | `track.js:34-37`；`ProfileProcessFunction.java:52-55,37-48`；`track-profile.sql:54` |
| 保序 | `campus-track-event` 以 `userId` 为 key，同一用户固定同一分区 | `StreamEventPublisher.java:199-200`；`start-real-stream.ps1:44-45` |
| 可恢复 | Flink Keyed State + Checkpoint；作业重启从 checkpoint 恢复累计状态 | `StreamJob.java:70-77`；`ProfileProcessFunction.java:32-48` |
| 旁路隔离 | 埋点接口整体 `try-catch`；Kafka 初始化/发送失败降级；Flink 停止只影响画像更新 | `TrackController.java:49-55`；`StreamEventPublisher.java:79-82,209-211`；`stream-job/README.md:109-112` |
| 可扩展 | `--parallelism` 扩容；topic 3 分区；`--checkpoint-ms` 可调 | `StreamJob.java:57,69,70-77` |

**一致性口径**：Flink 侧配置的是 `AT_LEAST_ONCE`，但通过 `eventId` 去重 + 唯一键 upsert，业务效果达到“不丢不重”，答辩时建议表述为「至少一次投递 + 幂等计算/幂等落库」。

**已知边界（主动交底更加分）**
1. 后端 `@Scheduled` 与 Flink 都会写 `user_profile`，同时运行可能互相覆盖；演示时应二选一，生产应统一由 Flink 写入。
2. Spring 内存画像只在单实例内有效，多实例部署会不一致；Flink 方案才是集群化方向。
3. `generator` 演示源与 `kafka` 真实源不要同时写同一张结果表，避免假数据污染。
4. Flink 状态默认在内存/本地，长期运行应启用 RocksDB StateBackend 并配置外部 checkpoint 目录。

---

## 6. 答辩话术（可直接背）

### 30 秒版

> 我们做了一条旁路的实时数据链路：前端 `track.js` 采集点击、点赞、收藏、分享和停留时长，统一上报到 `/api/track`；后端把明细写入 `track_event`，同时把事件投递到 Kafka 的 `campus-track-event`，用 `userId` 做分区键。独立部署的 Flink 作业从 Kafka 消费，按 `userId` 分组，用 `ValueState` 累加每个用户的行为特征，用带 TTL 的 `MapState` 按 `eventId` 去重，最后通过 `ON DUPLICATE KEY UPDATE` 幂等写入 `user_profile`。整条链路异常都不会影响报修主流程。

### 2 分钟版（按“为什么”展开）

> 第一，为什么用 Kafka：后端和 Flink 是两个独立进程，Kafka 充当异步缓冲和解耦层，后端只负责投递，Flink 按自己的节奏消费；消息可回放，Flink 重启不会丢数据。
>
> 第二，为什么用 Flink：画像特征是“边来边算”的累计指标。用数据库定时聚合延迟高、每次全表扫描压力大；Flink 把累计值放在 Keyed State 里，来一条事件只做一次加法，延迟低、可水平扩展、状态可 checkpoint 恢复。
>
> 第三，怎么保证不丢不重：生产端 `acks=all` + 幂等 + 无限重试；Flink 开启 checkpoint，成功后才提交 offset；消费端用前端生成的稳定 `eventId` 做去重，状态带 24 小时 TTL；落库用唯一键 upsert。这样在“至少一次”投递下，业务结果是不丢不重的。
>
> 第四，为什么叫旁路：埋点接口整体捕获异常，Kafka 不可用时降级为空转，Flink 停掉只是画像不再更新。学生报修、师傅接单这些主流程完全不依赖这条链路。

### 高频追问

| 问题 | 回答要点 |
|---|---|
| 为什么不用窗口算画像？ | 画像是累计值，不是区间值；用 `keyBy + ValueState` 持续累加。窗口用于工单统计那条线。 |
| 为什么用 `userId` 做 key？ | 同一用户事件进同一分区、同一并行子任务，状态隔离且顺序稳定。 |
| `eventId` 从哪来？ | 前端每条事件生成 UUID；服务端缺省时补 UUID；Flink 用它做幂等去重。 |
| 状态会不会无限增长？ | 去重 `MapState` 设置 24 小时 TTL；长期运行可换 RocksDB 并配置 checkpoint。 |
| 和 `@Scheduled` 定时落库什么关系？ | 定时任务是单机兜底；Flink 是可扩展的实时主链路，两者规则一致但演示时避免同时写同一张表。 |
| 为什么不用 `sendBeacon`？ | `sendBeacon` 不能带自定义鉴权头，会被鉴权拦截；改用 `fetch keepalive`。 |

---

## 7. 代码索引速查

| 主题 | 文件 | 关键行 |
|---|---|---|
| 前端上报 | `frontend/src/utils/track.js` | `47-83` |
| 页面停留 | `frontend/src/utils/track.js` | `98-131` |
| 点击事件委托 | `frontend/src/utils/track.js` | `133-152` |
| 埋点接口 | `backend/.../controller/TrackController.java` | `47-56` |
| 埋点业务主流程 | `backend/.../service/impl/TrackServiceImpl.java` | `88-149` |
| 内存累加器 | `backend/.../service/impl/TrackServiceImpl.java` | `358-401` |
| Kafka 生产端 | `backend/.../mq/StreamEventPublisher.java` | `57-83`、`182-212` |
| Kafka 配置 | `backend/src/main/resources/application.properties` | `159-162` |
| Kafka 容器 | `docker-compose.yml` | `120-137` |
| Topic 创建 | `stream-job/start-real-stream.ps1` | `43-45` |
| Flink 主流程 | `stream-job/.../StreamJob.java` | `126-161` |
| Checkpoint | `stream-job/.../StreamJob.java` | `67-77` |
| JSON 解析 | `stream-job/.../TrackEventParser.java` | `17-28` |
| 实时特征核心 | `stream-job/.../ProfileProcessFunction.java` | `51-149` |
| 画像落库 | `stream-job/.../MysqlProfileSink.java` | `24-35`、`61-93` |
| 建表 SQL | `docs/sql/track-profile.sql` | `15-55` |
| 启动说明 | `stream-job/README.md` | `21-43` |
