# stream-job —— 校园快修实时流计算作业（Flink）

独立的 Apache Flink 流计算作业，**不属于 backend 构建**，与主系统旁路解耦。
结果写入 `stream_window_stat` / `stream_timeout_alert`，由后端 `/api/stream/overview` 只读展示。

## 1. 处理拓扑

```
Source(generator | kafka)
  └─> map: JSON -> OrderEvent
       ├─> windowAll(滚动窗口) -> TOTAL/BUILDING/CATEGORY/STATUS -> stream_window_stat
       └─> keyBy(orderId) + ValueState + Timer -> 超时预警   -> stream_timeout_alert
```

## 2. 前置

1. 执行 SQL：`docs/sql/stream-dashboard.sql`（建结果表 + 菜单）。
2. MySQL 可连接（默认 `localhost:3306/campus_repair`，账号 `root/root`，可用参数覆盖）。
3. JDK 17 + Maven 3.9。

## 3. 运行

### 3.1 演示模式（无需 Kafka，推荐）

先打包一次，再运行（作业会常驻，Ctrl+C 停止）：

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
| `--kafka-topic` | `campus-order-event` | 主题 |
| `--kafka-group` | `campus-stream-job` | 消费组 |
| `--jdbc-url` | `jdbc:mysql://localhost:3306/campus_repair?...` | 结果库 |
| `--jdbc-user` / `--jdbc-password` | `root` / `root` | 数据库账号 |

也可用环境变量：`STREAM_SOURCE`、`KAFKA_BOOTSTRAP`、`KAFKA_TOPIC`、`JDBC_URL`、`DB_USERNAME`、`DB_PASSWORD`。

## 5. 集群提交（可选）

本地 `java -jar` 用的是 shade 打包的 fat jar（已包含 compile 范围的 Flink 依赖）。若要提交到独立 Flink 集群：

1. 将 `pom.xml` 中 `flink-streaming-java`、`flink-clients` 作用域改为 `provided`；
2. 用 `maven-shade-plugin` 打出含 Kafka 连接器/MySQL 驱动的作业 jar（不能包含 Flink 核心）；
3. `flink run -c com.example.stream.StreamJob target/stream-job.jar --source=kafka ...`。

## 6. 与主系统的关系

- 停掉本作业：只是结果表不再更新，前端显示「未启动」空态，**不影响**报修/派单/认证。
- 后端未开 `STREAM_ENABLED`：不向 Kafka 发事件，主流程零影响。
