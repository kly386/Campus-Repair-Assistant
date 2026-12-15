# 埋点 + Kafka + Flink · 纯小白代码导读

> 这份文档只讲**一条主线**：用户在页面上的行为（点击/点赞/收藏/分享/停留）是怎么被采集、怎么经 Kafka 送到 Flink、又怎么被实时算成「用户画像」并落库的。
>
> 假设你：**没学过 Java、没听过 Flink、没看过项目代码**。所有术语第一次出现都会用大白话解释。
>
> 路径相对项目根目录：`E:\2026Campus Repair Assistant\Campus-Repair-Assistant\`
> 文中“第 X 行”以**当前版本代码**为准，改代码后按内容找即可。

---

## 目录

- [第 0 章：一句话看懂整条线](#第-0-章一句话看懂整条线)
- [第 1 章：技术栈（这条线用到的所有技术）](#第-1-章技术栈这条线用到的所有技术)
- [第 2 章：完整数据链路图](#第-2-章完整数据链路图)
- [第 3 章：第一段——埋点采集（前端 + 后端）](#第-3-章第一段埋点采集前端--后端)
- [第 4 章：第二段——Kafka（传送带）](#第-4-章第二段kafka传送带)
- [第 5 章：第三段——Flink（实时算画像）](#第-5-章第三段flink实时算画像)
- [第 6 章：落库表 user_profile 与 track_event](#第-6-章落库表-user_profile-与-track_event)
- [第 7 章：怎么跑起来、怎么验证](#第-7-章怎么跑起来怎么验证)
- [第 8 章：踩过的坑](#第-8-章踩过的坑)
- [第 9 章：术语小词典](#第-9-章术语小词典)
- [第 10 章：答辩问答话术](#第-10-章答辩问答话术)

---

## 第 0 章：一句话看懂整条线

> **用户在页面上点一下 → 前端发一条埋点 → 后端收下并存明细、同时把这条埋点丢进 Kafka → Flink 从 Kafka 读出来，按用户实时累加 → 算成“画像”写进 MySQL。**

用大白话打比方：

| 环节 | 打个比方 |
|---|---|
| 前端埋点 | 店里装了个摄像头，顾客每做一件事就记一笔 |
| 后端 | 收银员，把这笔记录抄进登记本，同时塞进一个“信箱” |
| **Kafka** | 那个**信箱 / 传送带**，把记录送到后厨，还能排队缓冲不丢 |
| **Flink** | 后厨的师傅，拿到一条条记录，**边来边算**，算出每个人的画像 |
| MySQL | 最终的账本，画像写进去随时能查 |

**为什么中间要夹一个 Kafka？** 因为“后端”和“Flink”是**两个各自独立运行的程序**，不能直接互相调用。Kafka 就是它们之间的“信箱”：后端只管往里投，Flink 只管从里取，谁也不依赖谁（这叫**解耦**）。而且 Flink 忙不过来时，消息会先在 Kafka 里排队，不会丢。

---

## 第 1 章：技术栈（这条线用到的所有技术）

| 技术 | 版本 | 在这条线里干什么 | 小白理解 |
|---|---|---|---|
| **前端 fetch** | 浏览器原生 | 前端把埋点 POST 给后端 `/api/track` | 网页和后端“打电话” |
| **Spring Boot** | （项目现有） | 后端 Web 服务，接收埋点 | 网站的后台程序 |
| **Apache Kafka** | bitnami/kafka 3.7（KRaft 模式） | 后端和 Flink 之间的消息队列 | 传送带 / 信箱 |
| **Apache Flink** | 1.18.1 | 从 Kafka 读埋点、实时算画像 | 边来边算的“计算引擎” |
| **Flink Kafka Connector** | 3.0.2-1.18 | 让 Flink 能连 Kafka 读数据 | 插头 |
| **flink-connector-base** | 1.18.1 | 连接器运行期必需（缺了会报 `RecordEmitter` 找不到） | 插头里的零件 |
| **Jackson** | 2.15.4 | JSON 文本 ↔ Java 对象互转 | 翻译官 |
| **MySQL 8** | 驱动 mysql-connector-j 8.3.0 | 存埋点明细和画像 | 账本 |
| **JDBC** | — | Java 连 MySQL 的标准方式 | 程序连数据库的“电话线” |
| **Maven + shade** | 3.9 / 3.5.2 | 下依赖、打成可独立运行的 jar | 采购 + 打包 |
| **Docker / Compose** | — | 一键启动 Kafka 容器 | 不用手装 Kafka |
| **SLF4J** | 1.7.36 | 打日志 | 程序的“打印输出” |

> **KRaft 模式**：新版 Kafka 不用再单独装 ZooKeeper，自己就能管集群。`docker-compose.yml` 里 `KAFKA_CFG_PROCESS_ROLES: "controller,broker"` 就是它。

---

## 第 2 章：完整数据链路图

```
 ┌────────────── 前端 Vue（用户操作） ──────────────┐
 │  点击/点赞/收藏/分享 → track('like', ...)         │
 │  翻页面 → track('pageview')                        │
 │  离开页面 → track('stay', {durationMs})            │
 │            │  POST /api/track                      │
 └────────────┼───────────────────────────────────────┘
              ▼
 ┌────────────── 后端 Spring Boot（8081） ──────────────┐
 │  TrackController  //api/track                        │
 │      ↓                                               │
 │  TrackServiceImpl.report()                           │
 │      ├─ ① 写明细进 track_event 表                     │
 │      └─ ② StreamEventPublisher.publishTrack() ──┐    │
 └──────────────────────────────────────────────────┼───┘
                                                     │ 发到 Kafka
                                                     ▼
                              ┌──────────────────────────────┐
                              │  Kafka topic:                 │
                              │  campus-track-event（埋点频道）│
                              └──────────────┬───────────────┘
                                             ▼
 ┌────────────── Flink 作业 StreamJob ─────────────────────────────┐
 │  KafkaSource 读 campus-track-event                                │
 │      ↓                                                            │
 │  TrackEventParser：JSON → TrackEvent 对象                          │
 │      ↓                                                            │
 │  keyBy(userId)：按用户分组（同一个人进同一条支线）                   │
 │      ↓                                                            │
 │  ProfileProcessFunction：ValueState 累加点击/点赞/收藏/分享/停留     │
 │      每条埋点 → 更新状态 → 输出最新画像                              │
 │      ↓                                                            │
 │  MysqlProfileSink：upsert 写入 user_profile                          │
 └──────────────────────────────┬───────────────────────────────────┘
                                ▼
                    MySQL  user_profile（每个用户一行画像）
                                │
                                ▼
                    后端 /api/profile/me → 前端「我的画像」页
```

---

## 第 3 章：第一段——埋点采集（前端 + 后端）

### 3.1 前端：`frontend/src/utils/track.js`（共 122 行）

这是**前端埋点 SDK**，负责在用户行为发生时把事件发给后端。

**上报地址（第 16 行）**

```js
const ENDPOINT = '/api/track';   // 所有埋点都 POST 到这里
```

**最短停留过滤（第 19 行）**：低于 1500ms 的停留算“点进来就走”，不上报，避免污染平均停留时长。

```js
const MIN_STAY_MS = 1500;
```

**核心上报函数 `track()`（第 40–74 行）**

```js
export function track(eventType, options = {}) {
  const token = getAccessToken();
  if (!token) return false;            // 未登录不上报（接口要求登录态）
  const body = JSON.stringify({
    eventType,                          // click/like/favorite/share/stay/pageview...
    targetType: options.targetType ?? null,
    targetId: options.targetId ?? null,
    page: options.page || location.pathname,
    durationMs: options.durationMs ?? 0, // 只有 stay 事件有值
    sessionId: currentSessionId()
  });
  fetch(ENDPOINT, {
    method: 'POST',
    keepalive: true,                    // 页面关闭也能把请求发完
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
      'X-Client-Fingerprint': getClientFingerprint()
    },
    body
  }).catch(() => {});                    // 埋点失败静默吞掉，不影响页面
  return true;
}
```

> 注意：这里**不传 userId**，只传行为。userId 由后端从登录态里取——防止有人伪造别人的行为。这是安全设计，答辩可讲。

**全局自动埋点 `installTracker()`（第 87–122 行）**：在 `main.js` 里安装一次，之后所有页面自动有了 pageview 和停留统计。

```js
export function installTracker(router) {
  router.afterEach((to) => {            // 每次路由跳转
    const now = Date.now();
    if (currentPage) reportStay(currentPage, now - enterAt); // 算上一页停留
    currentPage = to.path; enterAt = now;
    track('pageview', { page: to.path });   // 记一次页面浏览
  });
  document.addEventListener('visibilitychange', () => { ... }); // 切后台时上报停留（第103–114行）
  window.addEventListener('pagehide', () => { ... });           // 关页面前上报停留（第116–121行）
}
```

**停留时长为什么不用 `setInterval` 计时？** 因为浏览器会对后台标签页的定时器降频，计时必然失真。这里用“进入时间戳 → 离开时 `Date.now()` 差值”，更准（第 6–13 行的注释写了这个坑，答辩可讲）。

**页面里怎么用（举例）**——`frontend/src/views/Profile.vue`：

```js
import { track } from '../utils/track';                                   // 第107行
list.forEach((item) => track('impression', { targetType: 'knowledge', targetId: item.id })); // 第197行：曝光
track('click', { targetType: 'knowledge', targetId: item.id });            // 第204行：点击
track(type, { targetType: 'knowledge', targetId: item.id });               // 第222行：点赞/收藏/分享(like/favorite/share)
```

`Orders.vue`(第 249 行)、`Repair.vue`(第 396 行) 也有对工单的 `click` 埋点。全局安装在第 `frontend/src/main.js` 第 8 行。

### 3.2 后端：`TrackController` → `TrackService` → `TrackServiceImpl`

**`backend/.../controller/TrackController.java`（第 44–48 行）—— 埋点入口**

```java
@PostMapping("/track")
public ApiResponse<Void> track(@Valid @RequestBody TrackEventRequest request) {
    trackService.report(AuthContext.userId(), request);   // userId 从登录态取，不用前端传
    return ApiResponse.success("ok", null);
}
```

后端还有两个查询接口：
- `GET /profile/me`（第 51–54 行）：查当前用户画像
- `GET /profile/events`（第 57–73 行）：查最近 20 条埋点，方便自查

**`backend/.../service/impl/TrackServiceImpl.java` `report()`（约第 84–135 行）—— 核心三件事**

```java
// ① 组装一条埋点明细（eventTime 用服务端时间，防篡改）
TrackEvent event = new TrackEvent();
event.setUserId(userId);
event.setEventType(type);       // pageview/click/like/favorite/share/stay...
event.setTargetType(...); event.setTargetId(...); event.setPage(...);
event.setDurationMs(duration);  event.setSessionId(...);
event.setEventTime(LocalDateTime.now());

// ② 明细写进 track_event 表（失败只 warn，不影响页面）
try { trackEventRepository.save(event); } catch (Exception e) { log.warn(...); }

// ③ 把这条埋点发到 Kafka，交给 Flink 实时算画像
streamEventPublisher.publishTrack(userId, type, event.getTargetType(), event.getTargetId(),
        event.getPage(), event.getDurationMs(), event.getSessionId());
```

> 第 ③ 步就是“埋点”和“Kafka + Flink”接上的地方。注意它和 ② 是**并行互不影响**的：明细入库失败也不影响发 Kafka，发 Kafka 失败也不影响页面。

---

## 第 4 章：第二段——Kafka（传送带）

### 4.1 Kafka 在这条线里做什么

后端产生了埋点，但它和 Flink 是两个独立程序。后端把埋点**发到 Kafka 的一个“频道”里**，Flink 从这个频道**读**。这个频道就叫 **topic**。

这条线用的 topic 是：**`campus-track-event`**（埋点专用；工单事件走另一个 `campus-order-event`，互不干扰）。

### 4.2 后端怎么发（`backend/.../mq/StreamEventPublisher.java`，共 160 行）

**开关 + 配置（第 41–51 行）**

```java
@Value("${app.stream.enabled:false}") private boolean enabled;                              // 总开关
@Value("${app.stream.kafka.bootstrap-servers:localhost:9092}") private String bootstrapServers; // Kafka 地址
@Value("${app.stream.kafka.track-topic:campus-track-event}") private String trackTopic;       // 埋点 topic
```

**初始化（第 55–74 行）**：开关没开就**不建任何连接**直接返回；开了才创建 `KafkaProducer`，连不上自动降级（不影响后端启动）。

```java
@PostConstruct
public void init() {
    if (!enabled) { log.info("事件发布未开启，跳过 Kafka 初始化"); return; }
    try { producer = new KafkaProducer<>(props); }
    catch (Exception e) { producer = null; }   // 连不上也不拖垮后端
}
```

**发埋点方法 `publishTrack()`（第 133–159 行）—— 重点**

```java
public void publishTrack(Long userId, String eventType, String targetType, Long targetId,
                         String page, Integer durationMs, String sessionId) {
    if (!enabled || producer == null || userId == null) return;
    Map<String, Object> event = new LinkedHashMap<>(8);
    event.put("userId", userId);
    event.put("eventType", eventType);
    event.put("targetType", targetType);
    event.put("targetId", targetId);
    event.put("page", page);
    event.put("durationMs", durationMs == null ? 0 : durationMs);
    event.put("sessionId", sessionId);
    event.put("eventTime", LocalDateTime.now().format(TIME_FMT));
    String json = objectMapper.writeValueAsString(event);                 // 转成 JSON
    producer.send(new ProducerRecord<>(trackTopic, String.valueOf(userId), json)); // 发到 campus-track-event，key=userId
}
```

> **key 为什么用 userId？** Kafka 里同一个 key 的消息会进同一个分区（partition），这样同一个用户的埋点总被同一条 Flink 支线处理，累加不会乱（第 136–137 行注释）。

**“非侵入”体现在**：`publish()`（第 120–131 行）失败只记一条 warn 日志，**绝不抛异常**，报修、登录等业务照常。

### 4.3 配置项（`backend/src/main/resources/application.properties` 第 113–118 行）

```properties
app.stream.enabled=${STREAM_ENABLED:true}                     # 默认开启（无 Kafka 也能启动，只是不发）
app.stream.kafka.bootstrap-servers=${KAFKA_BOOTSTRAP:localhost:9092}
app.stream.kafka.topic=${KAFKA_TOPIC:campus-order-event}       # 工单 topic
app.stream.kafka.track-topic=${TRACK_TOPIC:campus-track-event} # 埋点 topic
```

### 4.4 Kafka 服务怎么起（`docker-compose.yml` 的 `kafka` 服务）

- 用镜像 `bitnami/kafka:3.7`，端口 `9092`。
- 用 `profiles: ["stream"]`，所以**默认不启动**，要显式拉起：
  ```powershell
  docker compose --profile stream up -d kafka
  ```
- `KAFKA_CFG_AUTO_CREATE_TOPICS_ENABLE: "true"`（自动建 topic）。但 Flink 启动时会先查 topic 元数据，**topic 还不存在会直接失败**，所以启动脚本里会主动建好两个 topic（见第 7 章）。

---

## 第 5 章：第三段——Flink（实时算画像）

> Flink 代码都在 `stream-job/src/main/java/com/example/stream/` 目录下。

### 5.1 总入口 `StreamJob.java` —— 埋点支线在这里装配（第 110–143 行）

```java
// ① 选埋点数据源：kafka 模式读真实埋点，generator 模式造假数据
DataStream<String> trackRaw;
if ("kafka".equalsIgnoreCase(source)) {
    KafkaSource<String> trackKafkaSource = KafkaSource.<String>builder()
            .setBootstrapServers(kafkaBootstrap)
            .setTopics(trackTopic)                       // campus-track-event
            .setGroupId(kafkaGroup + "-track")
            .setStartingOffsets(OffsetsInitializer.latest()) // 只消费“启动之后”的新消息
            .setValueOnlyDeserializer(new SimpleStringSchema())
            .build();
    trackRaw = env.fromSource(trackKafkaSource, WatermarkStrategy.noWatermarks(), "track-kafka-source");
} else {
    trackRaw = env.addSource(new TrackGeneratorSource(trackInterval)).name("track-generator-source");
}

// ② 翻译：JSON -> TrackEvent，丢掉脏数据
DataStream<TrackEvent> trackEvents = trackRaw
        .map(new TrackEventParser())
        .filter(event -> event != null && event.userId != null)
        .name("drop-invalid-track");

// ③ 按 userId 分组 -> 实时算画像
DataStream<UserProfileRow> profiles = trackEvents
        .keyBy(new KeySelector<TrackEvent, Long>() {
            public Long getKey(TrackEvent event) { return event.userId; }
        })
        .process(new ProfileProcessFunction())
        .name("profile-aggregate");

// ④ 落库
profiles.addSink(new MysqlProfileSink(jdbcUrl, jdbcUser, jdbcPassword)).name("mysql-profile-sink");
```

**逐句人话**：
- ① `KafkaSource` 就是“从 Kafka 读数据的插头”，读 `campus-track-event`。
- ② `map` 把 JSON 文本变成 Java 对象（翻译官），`filter` 丢掉解析失败的。
- ③ `keyBy(userId)` 是**灵魂**：让同一个用户的所有埋点都去同一条支线，这样累加才对；`process(ProfileProcessFunction)` 是真正算画像的机器。
- ④ `addSink(MysqlProfileSink)` 把结果写进 MySQL。

相关参数在第 51–53 行（`track-topic`、`track-interval-ms` 等），环境在第 63–64 行（`setParallelism(1)` 表示用 1 个人干活，演示足够）。

### 5.2 数据模板 `TrackEvent.java`

规定了“一条埋点长什么样”（字段与后端发的 JSON 一一对应）：

```java
public Long userId;        // 用户ID（服务端写入）
public String eventType;   // click/like/favorite/share/stay/pageview/impression
public String targetType;  // page/order/knowledge/repair
public Long targetId;      // 对象ID
public String page;        // 页面路由
public int durationMs;     // 停留时长(ms)，非 stay 为 0
public String sessionId;   // 会话ID
public String eventTime;   // 事件时间
```

### 5.3 翻译官 `TrackEventParser.java`

```java
public TrackEvent map(String json) {
    if (json == null || json.trim().isEmpty()) return null;
    try { return MAPPER.readValue(json, TrackEvent.class); }  // JSON -> TrackEvent
    catch (Exception e) { return null; }                       // 解析失败返回 null，下游丢弃
}
```

### 5.4 核心：`ProfileProcessFunction.java`（实时画像，共 151 行）

这是**“实时特征计算”真正落地的地方**。它是一个 Flink 的 `KeyedProcessFunction`，按 `userId` 分组（`StreamJob` 里 `keyBy(event.userId)`），每个用户一份“小本本”（状态），来一条埋点就更新。

**状态声明（第 28 行）**：每个用户一份累加器

```java
private transient ValueState<ProfileAcc> accState;
```

**初始化状态（第 30–34 行）**

```java
accState = getRuntimeContext().getState(
        new ValueStateDescriptor<>("profile-acc", ProfileAcc.class));
```

**每来一条埋点就累加并输出最新画像（第 36–67 行）**

```java
ProfileAcc acc = accState.value();
if (acc == null) acc = new ProfileAcc();

acc.total++;                          // 总事件 +1
switch (type) {
    case "click"    -> acc.click++;   // 点击
    case "like"     -> acc.like++;    // 点赞
    case "favorite" -> acc.favorite++; // 收藏
    case "share"    -> acc.share++;    // 分享
    case "stay"     -> { acc.stayCnt++; acc.staySumMs += 截断后的时长; } // 停留
    default -> { }                     // pageview/impression 只算总量
}
if (event.targetType != null) acc.targetCount.merge(event.targetType, 1L, Long::sum); // 对象类型计数
if (event.page != null)       acc.pageCount.merge(event.page, 1L, Long::sum);         // 页面计数

accState.update(acc);                  // 保存状态
out.collect(toRow(event.userId, acc)); // 输出最新画像，交给 Sink 落库
```

**把累加器算成一行画像 `toRow()`（第 69–85 行）**：算平均停留、最常对象类型、最常页面、活跃度、兴趣标签。

**活跃度分级 `judgeLevel()`（第 88–96 行）**

```java
total >= 50 → "高活跃"；total >= 15 → "中活跃"；否则 → "低活跃"
```

**兴趣标签 `buildTags()`（第 98–127 行）**

```java
like >= 5      → "互动型"
favorite >= 3  → "内容沉淀型"
share >= 2     → "传播型"
平均停留 >= 30秒 → "深度浏览"；< 5秒 → "浅层浏览"
最常对象是 repair/order → "报修高频"；是 knowledge → "知识库常客"
都没有 → "普通"
```

**累加器本体 `ProfileAcc`（第 137–150 行）**：一堆计数器 + 两个 `Map`（记对象类型/页面出现次数）。它是 Flink 的状态，作业重启可恢复。

> **关键概念：State（状态）**。普通计算是“来一条算一条就忘掉”，但画像要“记得之前累计了多少”，所以要靠 Flink 的 `ValueState` 把每个用户的累加器存住。这就是 Flink 比普通 SQL 强的地方。

### 5.5 落库 `MysqlProfileSink.java`

```java
// 幂等 upsert：user_profile 在 user_id 上有唯一键 uk_profile_user
"INSERT INTO user_profile(user_id, event_total, click_cnt, ...) VALUES(?, ?, ?, ...) "
+ "ON DUPLICATE KEY UPDATE event_total = VALUES(event_total), ... , snapshot_time = NOW()"
```

`open()`（继承 `RichSinkFunction`）加载 MySQL 驱动、建连接；`invoke()` 每来一条画像就执行一次 SQL；写失败先重连再写一次，仍失败只 warn（不拖垮作业）。**每个用户只会有一行，来一条埋点就刷新这行画像和 `snapshot_time`。**

### 5.6 演示假数据 `TrackGeneratorSource.java`

不开 Kafka 时，由它每秒造一条随机埋点（随机用户、随机行为、随机页面、随机停留时长），用来自测 Flink 画像逻辑。

---

## 第 6 章：落库表 user_profile 与 track_event

建表脚本：`docs/sql/track-profile.sql`（共 85 行）。

### `track_event`（第 15–30 行）—— 埋点明细，只追加不修改

```sql
CREATE TABLE `track_event` (
  `user_id`     BIGINT      NOT NULL,  -- 用户ID（服务端写入）
  `event_type`  VARCHAR(20) NOT NULL,  -- pageview/click/like/favorite/share/stay...
  `target_type` VARCHAR(20),           -- page/order/knowledge/repair
  `target_id`   BIGINT,
  `page`        VARCHAR(100),
  `duration_ms` INT         NOT NULL DEFAULT 0,  -- 停留时长(ms)
  `session_id`  VARCHAR(64),
  `event_time`  DATETIME    NOT NULL,  -- 服务端时间
  ...
);
```

### `user_profile`（第 35–55 行）—— 用户画像，每个用户一行（Flink 写这里）

```sql
CREATE TABLE `user_profile` (
  `user_id`       BIGINT NOT NULL,
  `event_total`   BIGINT NOT NULL DEFAULT 0,  -- 总事件数
  `click_cnt`     BIGINT NOT NULL DEFAULT 0,  -- 点击
  `like_cnt`      BIGINT NOT NULL DEFAULT 0,  -- 点赞
  `favorite_cnt`  BIGINT NOT NULL DEFAULT 0,  -- 收藏
  `share_cnt`     BIGINT NOT NULL DEFAULT 0,  -- 分享
  `stay_cnt`      BIGINT NOT NULL DEFAULT 0,  -- 停留样本数
  `stay_total_ms` BIGINT NOT NULL DEFAULT 0,  -- 停留总时长
  `avg_stay_ms`   BIGINT NOT NULL DEFAULT 0,  -- 平均停留
  `hot_target_type` VARCHAR(20),              -- 最常交互对象
  `hot_page`      VARCHAR(100),               -- 最常访问页面
  `active_level`  VARCHAR(10) NOT NULL DEFAULT '低活跃',  -- 活跃度
  `interest_tags` VARCHAR(200),               -- 兴趣标签
  `snapshot_time` DATETIME,                   -- 本次快照时间
  ...
  UNIQUE KEY `uk_profile_user` (`user_id`)    -- 第54行：一个用户只有一行（upsert 的前提）
);
```

第 60–85 行还会插入一个 `menu:profile` 菜单（「我的画像」页 `/profile`）。

> 你最初的疑问：**要建这两张表**（就是 `track-profile.sql` 的定义）。老师说的“不用建两个新表”是指**别为 Flink 另外再建一套**，直接复用这两张即可。

---

## 第 7 章：怎么跑起来、怎么验证

### 7.1 一键启动（真实链路）

新建的脚本 `stream-job/start-real-stream.ps1` / `.bat` 会依次：① 起 Kafka 容器 → ② 等几秒后**自动建两个 topic** → ③ 打包（没 jar 时）→ ④ 以 `--source=kafka` 后台启动 Flink。

```powershell
cd stream-job
.\start-real-stream.ps1
```

停止：`.\stop-real-stream.ps1`（停 Flink + 停 Kafka）。

### 7.2 再启动后端 + 前端

- 后端直接启动即可（`app.stream.enabled` 默认 `true`，端口 **8081**）。
- 前端启动后登录，正常点赞/收藏/分享、翻页面、停留。

### 7.3 验证链路通没通

**方式一：看前端**
- `/profile` 我的画像：点击/点赞/收藏/分享次数、平均停留、活跃度、兴趣标签会实时变化。

**方式二：查数据库**

```sql
SELECT user_id,event_total,click_cnt,like_cnt,favorite_cnt,share_cnt,
       avg_stay_ms,active_level,interest_tags,snapshot_time
FROM user_profile ORDER BY snapshot_time DESC;
```

如果 `snapshot_time` 跟你刚操作的时刻基本一致，就说明“埋点 → Kafka → Flink → 落库”整条链路通了。

### 7.4 本地演示模式（不装 Kafka 也能看 Flink）

```powershell
cd stream-job
mvn -q -DskipTests package
java -jar target\stream-job-0.0.1-SNAPSHOT.jar --source=generator
```

`generator` 模式用 `TrackGeneratorSource` 造假埋点，直接看 Flink 算画像。

---

## 第 8 章：踩过的坑

| 现象 | 原因 | 解决 |
|---|---|---|
| 双击脚本报 `docker 无法识别` | Docker 装了但没进 PATH | 脚本开头自动把 `C:\Program Files\Docker\Docker\resources\bin` 加进 PATH |
| 拉镜像报 `denied` / `502` | `daemon.json` 里第三方镜像加速器大量失效 | 换成实测可用的源（如 `docker.1panel.live`、`dockerproxy.net`），删坏源，重启 Docker |
| Flink 报 `NoClassDefFoundError: RecordEmitter` | 缺 `flink-connector-base`（Kafka 模式才用） | `pom.xml` 显式加 `flink-connector-base` 依赖，重新打包 |
| Flink 报 `UnknownTopicOrPartitionException` | topic 还没建，Flink 启动先查元数据就失败 | 启动脚本里自动建 `campus-track-event`、`campus-order-event` |
| `user_profile` 写不进去 | 没执行 `track-profile.sql`，表不存在 | 执行 `docs/sql/track-profile.sql` |

---

## 第 9 章：术语小词典

| 术语 | 大白话 |
|---|---|
| 埋点 | 在用户行为发生时“偷偷记一笔” |
| session | 一次访问会话，用 sessionId 串起同一次访问 |
| Kafka | 传送带 / 信箱式的消息队列 |
| topic | Kafka 里的“频道”，埋点走 `campus-track-event` |
| partition | topic 的分区；key 相同的消息进同一分区 |
| producer / consumer | 生产者（后端发）/ 消费者（Flink 读） |
| Flink | 边来边算的流计算框架 |
| Source | 数据来源（这里是 Kafka） |
| Sink | 数据出口（这里是 MySQL） |
| map | 把一种数据转成另一种（翻译） |
| keyBy | 按字段分组，保证同一组去同一条支线 |
| State / ValueState | Flink 帮每个 key 记的“小本本”（累加器） |
| 窗口 / Window | 把数据流切成一段段的“桶”（画像这条线没用到窗口） |
| upsert | 有就更新、没有就插入 |
| 用户画像 | 根据行为给用户打的统计/标签（活跃度、兴趣等） |
| 实时特征 | 实时算出来的、描述用户的数值/标签 |

---

## 第 10 章：答辩问答话术

**Q：埋点是怎么采集的？**
A：前端 `track.js` 在点击/点赞/收藏/分享/浏览/停留时，把事件 POST 到后端 `/api/track`；userId 由后端从登录态取，前端不传，防止伪造。停留时长用“进入时间戳→离开差值”计算，避免后台标签页定时器降频失真。

**Q：埋点数据怎么到 Flink 的？为什么用 Kafka？**
A：后端 `TrackServiceImpl.report()` 把明细写进 `track_event` 表，同时 `StreamEventPublisher.publishTrack()` 把事件发到 Kafka 的 `campus-track-event`。因为后端和 Flink 是两个独立程序，Kafka 充当“信箱”实现解耦、缓冲、不丢消息。key 用 userId 保证同一用户进同一分区。

**Q：Flink 怎么算画像的？**
A：Flink 从 Kafka 读埋点，`TrackEventParser` 转成对象，`keyBy(userId)` 分组，`ProfileProcessFunction` 用 `ValueState` 按用户累加点击/点赞/收藏/分享/停留，每条埋点都输出最新画像，`MysqlProfileSink` 以 upsert 写进 `user_profile`。

**Q：为什么画像用 Flink 而不是普通定时任务？**
A：定时任务有延迟、要扫全表；Flink 是数据来一条算一条，画像实时更新，而且靠状态记住了每个用户的累计，不用反复查库。这正好把“问题 2 的实时特征计算”落到“问题 3 的流计算”上。

**Q：停掉 Kafka / Flink 会影响系统吗？**
A：不会。后端发 Kafka 失败只记 warn 不抛异常；Flink 只写结果表不碰业务表；明细入库失败也不影响页面。整条埋点链路是旁路、非侵入的。

**Q：`user_profile` 为什么每个用户只有一行？**
A：表上有唯一键 `uk_profile_user(user_id)`，Sink 用 `ON DUPLICATE KEY UPDATE` 做 upsert，所以同一个用户始终只更新同一行并刷新 `snapshot_time`。

---

*文档重写于 2026-12-08 · 聚焦：埋点采集 → Kafka → Flink 实时画像 → 落库*
