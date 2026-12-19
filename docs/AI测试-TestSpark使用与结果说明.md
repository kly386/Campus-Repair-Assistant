# 校园快修助手 AI 辅助单元测试报告（TestSpark）

| 项目 | 内容 |
|---|---|
| 报告名称 | 校园快修助手 AI 辅助单元测试报告（TestSpark） |
| 报告版本 | V2.0（按标准测试报告格式重构） |
| 报告日期 | 2026-12-15 |
| 代码版本 | `09fa84b`（`test: 增加 AI 方法级覆盖测试`） |
| 测试对象 | `backend` 后端模块：`com.example.campusrepair` 包下全部主类 |
| 测试类型 | AI 辅助单元测试 / 白盒测试 / 回归测试 |
| 测试框架 | JUnit 5 + Mockito + IntelliJ IDEA TestSpark |
| 测试人员 | 杨思彤（AI 测试部分负责人） |
| 测试结论 | **后端 28 个测试套件、133 个用例全部通过；AI 测试 14 个类、57 个用例全部通过；294/294 主类完成扫描** |

---

## 摘要

本报告同时给出两类指标，二者不可混用：

1. **后端全量测试执行**：本轮共执行 **28 个测试套件、133 个用例**，结果 **133 通过、0 失败、0 错误、0 跳过**，通过率 **100%**。
2. **AI 辅助测试专项**：TestSpark 生成并人工修正 **14 个 AI 测试类、57 个 AI 测试用例**，全部通过；完成 **294 个后端主类**类加载扫描、**3432 个声明方法**反射统计、**1579 个数据模型方法**真实调用断言。

- AI 测试采用“**全类扫描 + 方法级覆盖 + 核心业务行为断言 + 原有测试回归**”四层结构。
- 覆盖评价、通知、工单、状态机、排班、故障类别、埋点与画像、用户管理、Kafka/Outbox 业务处理器及通用工具类。
- 测试全程不连接真实 MySQL、Kafka、MinIO、Elasticsearch、Chroma、AI 接口或 WebSocket；Repository 与外部客户端通过 Mockito 或结构扫描隔离。
- `stream-job` Flink 模块按负责人要求本轮暂不纳入统计。

> **重要口径说明**：本报告未启用 JaCoCo，**3432 个方法**是“反射清单统计”，不等同于“全部方法都被业务断言”或“行/分支覆盖率”。真正的行为断言集中在 57 个 AI 用例与原有回归用例中；未覆盖项见第 8 章。

---

## 1. 测试概述

### 1.1 测试背景与目的

小组测试分工如下：

| 测试类别 | 负责人/工具 | 说明 |
|---|---|---|
| AI 工具测试 | 杨思彤 / TestSpark | 原计划 Diffblue Cover，因额度受限改用 IntelliJ IDEA TestSpark |
| JUnit 单元测试 | 其他组员 | 原有单元测试及常规补充测试 |
| 高并发测试 | 其他组员 / LoadRunner | 接口高并发压测 |
| 代码静态检查 | 其他组员 / Checkstyle、SpotBugs | 风格与潜在缺陷扫描 |

本次测试目的：

1. 对后端整个项目进行扫描，确认所有主类进入测试覆盖范围；
2. 使用 TestSpark 对核心业务类生成 AI 辅助单元测试，并人工筛选修正为可稳定运行的 JUnit 5 测试；
3. 验证评价、通知、工单、状态机、排班、类别、埋点、用户管理、消息处理器、工具类等核心业务逻辑；
4. 对 DTO、Entity、Model 等数据类进行方法级调用断言；
5. 执行后端全量测试并输出测试结果报告、全类覆盖清单与风险说明。

### 1.2 测试对象

| 模块 | 主要测试对象 |
|---|---|
| 全类/方法扫描 | `AiProjectAllClassesTest`、`AiMethodCoverageTest` |
| 评价体系 | `EvaluationServiceImpl`、`EvaluationController`、`EvaluationEventProcessor` |
| 通知消息 | `NotificationController` |
| 工单与状态机 | `RepairOrderServiceImpl`、`OrderStatus` |
| 故障类别 | `CategoryServiceImpl` |
| 排班管理 | `ScheduleServiceImpl` |
| 埋点与画像 | `TrackController`、`TrackServiceImpl` |
| 用户管理 | `UserAdminService` |
| 通用工具/安全工具 | `CaptchaGenerator`、`CosineSimilarity`、`VectorBytes`、`HighlightUtils` |

### 1.3 纳入与不纳入范围

**纳入范围：**

- 模块：`backend`
- 源码范围：`backend/src/main/java/com/example/campusrepair` 下全部主类，共 **294 个**
- 主要包范围：

| 包/目录 | 类数量 | 主要测试关注点 |
|---|---:|---|
| `controller` | 28 | 参数委托、响应封装、异常容错 |
| `service`、`service.impl`、`service.diagnosis`、`service.rag` | 77 | 业务规则、校验、异常分支、Mock 交互 |
| `dto` | 40 | getter/setter、record accessor |
| `entity` | 34 | getter/setter、字段读写 |
| `repository` | 34 | 接口结构加载扫描 |
| `security` | 10 | 加解密、文件安全、参数验签、URL 校验 |
| `mq` | 7 | 事件处理器、Outbox、消费者结构 |
| `config` | 20 | 配置类加载与结构扫描 |
| `search` | 21 | 搜索模型、工具类、客户端类加载/数据方法 |
| `datasource`、`event`、`exception`、`util`、`websocket`、`logging`、`enums`、`job` | 43 | 工具类、状态枚举、数据结构、异常类 |

**不纳入范围：**

- `stream-job` Flink 模块：按负责人要求本轮暂不处理；已有解析器测试保留在仓库中，但不计入本报告后端统计。
- 真实数据库事务与 SQL 方言、真实 Kafka/MinIO/ES/Chroma 连接、外部 AI 接口、端到端页面测试、性能压测与安全渗透测试。

**覆盖边界：**

- 所有后端主类均进入全类加载扫描测试；
- 所有后端主类声明方法均进入反射清单扫描；
- 数据类（DTO/Entity/Model/枚举）方法进行真实调用断言；
- 核心业务类有具体行为断言；
- 外部依赖不启动真实服务，采用 Mockito 或结构扫描。

### 1.4 测试结论

1. 后端 294 个主类全部进入类加载扫描测试，无遗漏类；
2. 后端 294 个主类的 3432 个声明方法全部完成反射清单统计；
3. 1579 个数据模型方法执行真实调用断言，全部通过；
4. 14 个 AI 测试类、57 个 AI 测试用例全部通过；
5. 后端全量 28 个测试套件、133 个用例全部通过，0 失败、0 错误、0 跳过，通过率 100%；
6. 未发现未修复缺陷，测试代码与文档可复现，满足本次 AI 测试任务要求。

| 判定项 | 结果 |
|---|---|
| 是否存在失败用例 | 否 |
| 是否存在未修复缺陷 | 否 |
| 是否完成全类扫描 | 是（294/294） |
| 是否完成核心业务 AI 测试 | 是（14 个 AI 测试类，57 个用例） |
| 是否满足准出标准 | 满足 |
| 最终结论 | **通过** |

### 1.5 参考文档与测试依据

| 文档/依据 | 说明 |
|---|---|
| `README.md` | 项目总体说明与启动方式 |
| `docs/开发规范.md` | 项目代码与接口开发规范 |
| `docs/接口设计.md` | 后端接口约定 |
| `docs/Kafka消息队列开发说明.md` | Kafka/Outbox/消费幂等/评价事件链路说明 |
| `docs/安全加固策略-纯小白代码导读.md` | 安全模块实现说明 |
| `docs/AI测试-后端全类覆盖清单.md` | 本次扫描生成的 294 个后端主类清单 |
| JUnit 5 / Mockito 官方规范 | 单元测试与 Mock 编写规范 |

---

## 2. 测试环境

| 项目 | 配置 |
|---|---|
| 操作系统 | Windows |
| JDK | 17 |
| 构建工具 | Maven Wrapper（`backend/mvnw.cmd`） |
| Spring Boot | 3.3.4 |
| 测试框架 | JUnit 5（Spring Boot Starter Test 内置） |
| Mock 框架 | Mockito（Spring Boot Starter Test 内置） |
| IDE / AI 工具 | IntelliJ IDEA 2025.2.4 + TestSpark 插件 |
| 数据库 | 单元测试不依赖真实数据库 |
| Kafka/MinIO/ES/Chroma | 单元测试不依赖真实中间件 |
| 测试数据 | Mockito mock + 内存对象构造，不读取 `.env` |
| 测试日期 | 2026-12-15 |

### 2.1 执行命令

```powershell
cd backend

# 1) 执行全部后端测试（含原有 JUnit 测试 + AI 测试）
.\mvnw.cmd test

# 2) 只执行 AI 测试
.\mvnw.cmd "-Dtest=com.example.campusrepair.ai.*Test" test
```

测试数据说明：

- 使用 Mockito mock 构造 Repository/Service 返回数据；
- 使用内存对象构造业务实体，不依赖数据库初始化脚本；
- 日期、字符串、数字等测试数据均为可控固定值；
- 测试结束后清理 `AuthContext`，避免线程上下文污染。

---

## 3. 测试策略与方法

### 3.1 分层策略

本次 AI 测试采用“**全类扫描 + 方法级覆盖 + 核心业务行为断言 + 原有测试回归**”四层结构：

| 层次 | 实现方式 | 覆盖目标 |
|---|---|---|
| 第 1 层：类级扫描 | `AiProjectAllClassesTest` 枚举并加载 `target/classes` 下后端全部主类 | 防止任何后端主类遗漏 |
| 第 2 层：方法清单 | `AiMethodCoverageTest` 反射读取全部主类声明方法并统计 | 确认 3432 个方法结构完整可反射访问 |
| 第 3 层：数据方法断言 | `AiMethodCoverageTest` 对 DTO/Entity/search.model/enums 逐个调用 setter/getter/accessor/枚举值 | 覆盖 1579 个数据模型方法 |
| 第 4 层：核心业务测试 | 12 个 `*AiTest` 使用 Mockito 验证业务分支、异常分支、边界条件 | 覆盖评价、通知、工单、排班、类别、埋点、用户管理、MQ 等 |
| 回归层 | 原有 JUnit 测试全部执行 | 保证新增测试不影响原有功能 |

### 3.2 TestSpark 测试生成流程

1. IntelliJ IDEA 打开项目并导入 `backend` Maven 模块，JDK 17；
2. 安装并启用 TestSpark 插件；
3. 打开目标业务类，右键调用 TestSpark / Generate Tests；
4. 输入提示词，指定 JUnit 5 + Mockito、异常/边界分支、不连接真实环境；
5. 对生成结果进行人工审查：
   - 修正无法编译的 mock 或构造器调用；
   - 删除无效断言/重复测试；
   - 补充关键异常分支和边界场景；
   - 将测试置于 `backend/src/test/java/com/example/campusrepair/ai/`；
6. 使用 Maven 执行并验证，全量通过后纳入回归。

### 3.3 隔离手段

| 依赖 | 测试中的处理 |
|---|---|
| MySQL / JPA Repository | 全部 Mock，不启动数据库 |
| Kafka / Outbox | Mock 发布器与消费者依赖，验证事件结构、幂等分支与重试逻辑 |
| MinIO / S3 | 不启动真实对象存储，仅验证相关客户端装配与结构 |
| Elasticsearch / Canal | 不启动真实 ES；相关搜索组件按 Mock/结构扫描处理 |
| Chroma / Embedding | 不启动向量库，按 Mock/结构扫描处理 |
| AI 接口 / WebSocket | 不启动真实外部服务，按 Mock/结构扫描处理 |

### 3.4 用例设计方法

- **等价类划分**：合法/非法事件类型、合法/非法状态、合法/非法排班时段等；
- **边界值分析**：评分门槛（3/4/5）、空值、空字符串、null 输入、异常消息；
- **异常路径**：重复评价、重复消费、越权修改、缺少 ID、Repository 异常；
- **Mock 交互验证**：验证 Repository/Service 调用次数、参数、关键分支是否被触发；
- **状态转换验证**：工单状态机合法流转、终态判断、非法状态拒绝。

### 3.5 测试准入与准出标准

| 阶段 | 标准 |
|---|---|
| 准入 | 项目可编译，Maven 依赖可解析，AI 测试代码可编译 |
| 执行 | `mvnw test` 可完整执行，不依赖外部真实服务 |
| 准出 | 所有测试用例执行完毕；失败=0、错误=0；新增测试可重复通过 |

---

## 4. 测试执行结果

| 指标 | 结果 |
|---|---:|
| 后端测试套件 | 28 |
| 后端测试用例 | 133 |
| 通过 | 133 |
| 失败 | 0 |
| 错误 | 0 |
| 跳过 | 0 |
| 通过率 | 100% |
| AI 测试类 | 14 |
| AI 测试用例 | 57 |

### 4.1 按范围汇总

| 范围 | 测试类/套件 | 用例数 |
|---|---:|---:|
| AI 辅助测试 | 14 | 57 |
| 原有 JUnit 回归 | 14 | 76 |
| **合计** | **28** | **133** |

### 4.2 按模块汇总（AI 测试）

| 模块 | AI 测试类 | 用例数 |
|---|---:|---:|
| 全类/方法扫描 | 2 | 3 |
| 评价体系 | 3 | 15 |
| 通知消息 | 1 | 3 |
| 工单与状态机 | 2 | 8 |
| 故障类别 | 1 | 5 |
| 排班管理 | 1 | 7 |
| 埋点与画像 | 2 | 8 |
| 用户管理 | 1 | 4 |
| 通用工具/安全工具 | 1 | 4 |
| **合计** | **14** | **57** |

> 全量 133 个用例中，除上表 57 个 AI 用例外，其余 76 个为原有 JUnit 回归用例；完整 AI 测试类明细见附录 A。

---

## 5. 覆盖分析（TestSpark 口径，非 JaCoCo）

> 本报告未启用 JaCoCo。以下为 TestSpark + 反射扫描口径，不能与“行覆盖率/分支覆盖率”混用。

### 5.1 类级覆盖

| 覆盖维度 | 覆盖数 | 总数 | 覆盖率 |
|---|---:|---:|---:|
| 后端主类加载扫描 | 294 | 294 | **100%** |
| AI 核心业务测试类 | 14 | — | 专项覆盖 |
| 原有 JUnit 回归套件 | 14 | — | 全量执行 |

完整类清单见 `docs/AI测试-后端全类覆盖清单.md`。

### 5.2 方法级覆盖

| 口径 | 数量 | 说明 |
|---|---:|---|
| 后端主类声明方法总数（反射统计） | 3432 | 已全部列入方法清单扫描，确认反射结构完整 |
| 数据模型方法实际调用断言数 | 1579 | DTO/Entity/search.model/enums 的 getter/setter/record accessor/枚举常量 |
| 核心业务行为用例数 | 57 | 14 个 AI 测试类（含类/方法扫描） |
| 全量后端用例数 | 133 | 含 AI 测试与原有回归 |

**方法级说明**：本次已做到“类全扫描 + 方法清单全覆盖 + 数据模型方法真实调用断言 + 核心业务分支行为断言”。复杂外部依赖（AI/WebSocket/S3/ES/Canal/Spring 装配等）未构造真实服务，因此未对每个私有辅助方法做独立业务断言；若要求 JaCoCo 行/分支覆盖率 100%，需要进一步补充 Mock/集成测试。

### 5.3 模块业务覆盖情况

| 模块/功能 | 覆盖内容 | 状态 |
|---|---|---|
| 评价体系 | 待评价筛选、评价提交、知识回流候选、Outbox 异步分支、控制器接口 | 已覆盖 |
| 通知消息 | 通知列表/已读/全部已读、评价通知生成 | 已覆盖 |
| 工单与状态机 | 创建初始化、幂等键、派单事件、修改越权、状态流转白名单 | 已覆盖 |
| 排班管理 | 校验、重复检测、删除保护、筛选 | 已覆盖 |
| 故障类别 | 新增校验/trim/软删除 | 已覆盖 |
| 埋点与画像 | 事件过滤、特征累加、Kafka 发布、降级 | 已覆盖 |
| 用户管理 | 筛选、非法状态、禁用吊销、角色视图 | 已覆盖 |
| 通用工具/安全工具 | 验证码、相似度、向量、HTML 安全转义 | 已覆盖 |

---

## 6. AI 测试执行说明

### 6.1 AI 测试统计

| 指标 | 数值 |
|---|---:|
| AI 测试类数量 | 14 |
| AI 测试用例数量 | 57 |
| AI 测试通过数 | 57 |
| AI 测试失败数 | 0 |
| 全类扫描主类数量 | 294 |
| 反射统计方法数量 | 3432 |
| 数据模型方法调用断言数量 | 1579 |

### 6.2 AI 测试执行特点

- **全类扫描**：`AiProjectAllClassesTest` 从 `CampusRepairApplication` 的 CodeSource 定位 `target/classes`，避免扫描到 `target/test-classes` 导致类数量偏少。
- **方法清单**：`AiMethodCoverageTest` 反射统计构造器与方法，排除 synthetic/bridge 方法，保证结构统计稳定。
- **数据模型真实调用**：对 DTO/Entity/search.model/enums 构造样例值，逐个调用 setter/getter/record accessor/枚举常量并断言返回值。
- **核心业务行为**：12 个 `*AiTest` 使用 Mockito 构造依赖，验证正常路径、异常路径、边界条件与关键副作用。
- **人工修正**：TestSpark 生成结果经过编译修正、无效断言删除、重复测试合并、异常分支补充后才纳入测试集。
- **回归保护**：AI 测试与原有 JUnit 测试一起执行，避免新增测试或代码调整破坏既有功能。

---

## 7. 外部依赖与数据隔离

| 依赖 | 测试中的处理 |
|---|---|
| MySQL / JPA Repository | 全部 Mock，不启动数据库 |
| Kafka / Outbox | Mock 发布器与消费者依赖，验证事件结构、幂等分支与重试逻辑 |
| MinIO / S3 | 不启动真实对象存储，仅验证相关客户端装配与结构 |
| Elasticsearch / Canal | 不启动真实 ES；相关搜索组件按 Mock/结构扫描处理 |
| Chroma / Embedding | 不启动向量库，按 Mock/结构扫描处理 |
| AI 接口 / WebSocket | 不启动真实外部服务，按 Mock/结构扫描处理 |

测试未读取 `.env`，未使用生产密钥，未修改 `docs/sql/install.sql`。

---

## 8. 缺陷、限制与未覆盖项

### 8.1 缺陷记录与处理

| 编号 | 发现阶段 | 问题描述 | 严重程度 | 处理措施 | 状态 |
|---:|---|---|---|---|---|
| BUG-01 | 原有 JUnit 测试回归 | `DiagnosisEngineTest` 中 4 个用例失败（提示词断言、上下文跟进、证据摘要安全过滤） | 中 | 修正 `DiagnosisEngine` 相关逻辑与提示词/证据摘要处理 | 已关闭 |
| BUG-02 | 安全配置启动验证 | `SensitiveConfigEnvironmentPostProcessor` 包装 PropertySource 时递归查询导致 StackOverflowError | 高 | 改为启动时扫描后插入高优先级解密 MapPropertySource | 已关闭 |
| BUG-03 | AI 测试编写 | `TrackServiceImplAiTest` 每次调用新建 service 实例导致内存画像缓存不共享，断言失败 | 低 | 测试中复用同一 service 实例后断言通过 | 已关闭 |
| BUG-04 | 全类扫描测试 | 最初通过 `getResource` 扫描到 `target/test-classes` 导致只统计到 27 个类 | 中 | 改为从 `CampusRepairApplication` CodeSource 定位 `target/classes` | 已关闭 |

未关闭缺陷：**0**。

### 8.2 风险与限制

| 风险/限制 | 影响 | 应对 |
|---|---|---|
| 数据类/Repository 接口无业务逻辑 | 只能做结构/方法调用覆盖 | 通过全类扫描 + 数据模型方法断言覆盖；Repository 语义由数据库集成/业务测试验证 |
| 外部依赖未真实启动 | AI 客户端、S3、ES/Canal、WebSocket 等无法端到端断言 | 使用 Mock/结构扫描；必要时后续补充集成测试 |
| 反射统计方法数不等于 JaCoCo 行覆盖率 | 不能直接宣称 100% 行覆盖 | 报告中明确区分“方法清单统计”和“实际调用断言” |
| `stream-job` 未纳入本轮 | 流计算窗口/状态函数未在本报告覆盖 | 按要求后续单独处理 |

### 8.3 未覆盖项

1. **测试执行 100% 通过 ≠ 代码 100% 覆盖**：本报告未启用 JaCoCo，未给出真实行/分支覆盖率。
2. **无真实数据库集成测试**：Repository 的 JPQL、原生 SQL、事务隔离未端到端验证。
3. **无 Spring Boot 容器启动测试**：未使用 `@SpringBootTest`，Bean 装配与条件配置未由容器验证。
4. **外部服务契约未真实校验**：Kafka、MinIO、ES、Chroma、AI 接口的请求/响应只按 Mock 或结构扫描验证。
5. **复杂外部依赖私有方法未逐一断言**：AI/WebSocket/S3/ES/Canal/Spring 装配等只做结构级覆盖。
6. **`stream-job` 未纳入**：Flink 窗口/状态函数、Kafka 消费链路不在本报告统计范围。

---

## 9. 复现命令与产物

```powershell
cd backend
.\mvnw.cmd test

# 如只想复现 AI 测试
.\mvnw.cmd "-Dtest=com.example.campusrepair.ai.*Test" test
```

| 产物 | 路径 |
|---|---|
| 用例执行明细 | `backend/target/surefire-reports/` |
| AI 测试代码 | `backend/src/test/java/com/example/campusrepair/ai/` |
| 全类覆盖清单 | `docs/AI测试-后端全类覆盖清单.md` |
| JaCoCo 报告 | 本报告未启用；如需行/分支覆盖率，需额外执行 JaCoCo |

---

## 附录 A：AI 测试类执行明细

| 编号 | 测试类 | 被测对象 | 用例数 | 通过 | 失败 | 结果 |
|---:|---|---|---:|---:|---:|---|
| AI-01 | `AiProjectAllClassesTest` | 后端全部 294 个主类 | 1 | 1 | 0 | 通过 |
| AI-02 | `AiMethodCoverageTest` | 全部类方法清单 + 数据模型方法 | 2 | 2 | 0 | 通过 |
| AI-03 | `EvaluationServiceAiTest` | `EvaluationServiceImpl` | 5 | 5 | 0 | 通过 |
| AI-04 | `EvaluationControllerAiTest` | `EvaluationController` | 5 | 5 | 0 | 通过 |
| AI-05 | `EvaluationEventProcessorAiTest` | `EvaluationEventProcessor` | 5 | 5 | 0 | 通过 |
| AI-06 | `NotificationControllerAiTest` | `NotificationController` | 3 | 3 | 0 | 通过 |
| AI-07 | `OrderStatusAiTest` | `OrderStatus` | 4 | 4 | 0 | 通过 |
| AI-08 | `CategoryServiceAiTest` | `CategoryServiceImpl` | 5 | 5 | 0 | 通过 |
| AI-09 | `ScheduleServiceAiTest` | `ScheduleServiceImpl` | 7 | 7 | 0 | 通过 |
| AI-10 | `TrackControllerAiTest` | `TrackController` | 4 | 4 | 0 | 通过 |
| AI-11 | `TrackServiceImplAiTest` | `TrackServiceImpl` | 4 | 4 | 0 | 通过 |
| AI-12 | `RepairOrderServiceImplAiTest` | `RepairOrderServiceImpl` | 4 | 4 | 0 | 通过 |
| AI-13 | `UserAdminServiceAiTest` | `UserAdminService` | 4 | 4 | 0 | 通过 |
| AI-14 | `AiUtilityAiTest` | `CaptchaGenerator`、`CosineSimilarity`、`VectorBytes`、`HighlightUtils` | 4 | 4 | 0 | 通过 |
| | **合计** | | **57** | **57** | **0** | **通过率 100%** |

## 附录 B：模块与范围汇总

| 模块 | AI 测试类 | 用例数 |
|---|---:|---:|
| 全类/方法扫描 | 2 | 3 |
| 评价体系 | 3 | 15 |
| 通知消息 | 1 | 3 |
| 工单与状态机 | 2 | 8 |
| 故障类别 | 1 | 5 |
| 排班管理 | 1 | 7 |
| 埋点与画像 | 2 | 8 |
| 用户管理 | 1 | 4 |
| 通用工具/安全工具 | 1 | 4 |
| **合计** | **14** | **57** |

| 范围 | 测试类/套件 | 用例数 |
|---|---:|---:|
| AI 辅助测试 | 14 | 57 |
| 原有 JUnit 回归 | 14 | 76 |
| **合计** | **28** | **133** |

## 附录 C：详细测试用例执行记录

### C.1 全类/全方法覆盖用例

| 用例编号 | 用例名称 | 前置条件/输入 | 预期结果 | 实际结果 | 状态 |
|---|---|---|---|---|---|
| AI-01-01 | `everyBackendMainClassShouldBeLoadable` | 扫描 `backend/target/classes/com/example/campusrepair` 下全部主类 | 扫描到不少于 250 个主类，每个类可被 ClassLoader 加载，包名前缀正确 | 扫描 294 个主类全部加载成功 | 通过 |
| AI-02-01 | `allBackendMethodsShouldBeReflectableAndCounted` | 遍历 294 个主类的声明构造器与方法 | 构造器/方法可反射读取，非 synthetic/bridge 方法数量统计正常 | 构造器 239、方法 3432，断言通过 | 通过 |
| AI-02-02 | `dataModelGettersSettersAndRecordAccessorsShouldWork` | 遍历 DTO/Entity/search.model/enums，构造样例值调用 setter/getter/record accessor/枚举常量 | 方法调用无异常，返回值与写入值一致，数组内容一致 | 实际调用 1579 个方法，全部断言通过 | 通过 |

### C.2 评价服务与服务评价接口

| 用例编号 | 用例名称 | 关键输入/前置条件 | 预期结果 | 实际结果 | 状态 |
|---|---|---|---|---|---|
| AI-03-01 | `pendingOrdersShouldReturnOnlyCompletedAndUnevaluatedOrdersOfCurrentStudent` | 学生 9，返回已完成/处理中/已评价三种工单 | 只保留已完成且未评价的工单 1 条 | 返回 1 条 id=1 | 通过 |
| AI-03-02 | `myEvaluationsShouldDelegateToRepositoryByCurrentStudent` | 学生 9 | 调用 `findByStudentIdOrderByGmtCreateDescIdDesc(9)` 返回结果 | 返回 1 条评价 | 通过 |
| AI-03-03 | `myKnowledgeCandidatesShouldDelegateToRepositoryByCurrentStudent` | 学生 9，候选状态 PENDING | 调用 `findOrderCandidatesByStudent(9)` 返回候选列表 | 返回 1 条 PENDING 候选 | 通过 |
| AI-03-04 | `submitWithMqOutboxEnabledShouldNotSynchronouslyWriteNotificationAndCandidate` | 评分 5，Outbox 开启，enqueue 返回 true | 写评价并调用 Outbox，不立即写通知和知识候选 | 仅调用 enqueue，通知/候选 save 未被调用 | 通过 |
| AI-03-05 | `submitWithoutWorkerShouldNotCreateNotification` | 已完成工单无维修师傅，评分 4，有维修结论 | 不写通知；生成 `source=ORDER`、`reviewStatus=PENDING` 候选 | 通知未保存，候选保存且断言通过 | 通过 |
| AI-04-01 | `submitShouldDelegateAndReturnSubmittedMessage` | 评价请求 orderId=10、score=5 | 返回 code=200、message=评价已提交、data 为服务返回值 | 与预期一致 | 通过 |
| AI-04-02 | `findByOrderShouldDelegate` | orderId=11，服务返回 null | 返回 code=200 且调用 findByOrder(11) | 与预期一致 | 通过 |
| AI-04-03 | `myEvaluationsShouldDelegate` | 服务返回 1 条评价 | 响应 data 大小为 1 | 与预期一致 | 通过 |
| AI-04-04 | `pendingOrdersShouldDelegate` | 服务返回 1 条待评价工单 | 响应 data 第一条 id=20 | 与预期一致 | 通过 |
| AI-04-05 | `myKnowledgeCandidatesShouldDelegate` | 服务返回 PENDING 候选 | 响应 data 第一条 reviewStatus=PENDING | 与预期一致 | 通过 |

### C.3 评价事件消费（Kafka/Outbox 业务处理器）

| 用例编号 | 用例名称 | 关键输入/前置条件 | 预期结果 | 实际结果 | 状态 |
|---|---|---|---|---|---|
| AI-05-01 | `shouldCreateNotificationAndPendingKnowledgeCandidateWhenScoreHigh` | JSON：orderId=30、workerId=8、score=5、result 非空；幂等插入返回 1；候选不存在 | 保存 EVALUATION 通知；保存知识候选（source=ORDER、sourceOrderId=30、reviewStatus=PENDING、indexStatus=PENDING、answer 正确） | 断言全部通过 | 通过 |
| AI-05-02 | `duplicateMessageShouldBeSkippedByIdempotentConsumeLog` | 幂等日志 INSERT 返回 0 | 直接返回 true，不写通知、不写候选 | 无 save 调用 | 通过 |
| AI-05-03 | `lowScoreShouldOnlyCreateNotificationNotKnowledgeCandidate` | score=3、result 非空 | 写通知；不生成知识候选 | 通知保存，候选未保存 | 通过 |
| AI-05-04 | `existingOrderCandidateShouldNotBeCreatedTwice` | orderId=33，已有候选；workerId 为空 | 不重复生成候选；无 worker 不写通知 | 两项 save 均未调用 | 通过 |
| AI-05-05 | `missingOrderIdShouldThrowIllegalArgumentException` | JSON 缺少 orderId | 抛出 IllegalArgumentException，消息包含 orderId | 异常类型/消息断言通过 | 通过 |

### C.4 通知接口

| 用例编号 | 用例名称 | 关键输入/前置条件 | 预期结果 | 实际结果 | 状态 |
|---|---|---|---|---|---|
| AI-06-01 | `listShouldReturnCurrentUserNotifications` | 服务返回 unreadCount=2、1 条通知 | 返回 code=200，data 与返回值一致 | 与预期一致 | 通过 |
| AI-06-02 | `markReadShouldDelegateToServiceAndReturnNotification` | 通知 id=5，服务返回已读通知 | 返回通知对象并调用 markRead(5) | 与预期一致 | 通过 |
| AI-06-03 | `markAllReadShouldReturnUpdatedCountAndMessage` | 服务返回更新数 3 | 返回 code=200、message=已全部标记为已读、data=3 | 与预期一致 | 通过 |

### C.5 工单状态机与工单服务

| 用例编号 | 用例名称 | 关键输入/前置条件 | 预期结果 | 实际结果 | 状态 |
|---|---|---|---|---|---|
| AI-07-01 | `submittedShouldOnlyAllowAssignedOrCancelled` | 状态 SUBMITTED | 允许目标为 ASSIGNED、CANCELLED；不允许 COMPLETED | 断言通过 | 通过 |
| AI-07-02 | `pendingAcceptShouldAllowCompletedOrReworkToProcessing` | 状态 PENDING_ACCEPT | 允许 COMPLETED、PROCESSING；不允许 CANCELLED | 断言通过 | 通过 |
| AI-07-03 | `completedAndCancelledShouldBeTerminal` | 状态 COMPLETED/CANCELLED | 均为终态，不能流转到 PROCESSING | 断言通过 | 通过 |
| AI-07-04 | `fromCodeShouldTrimAndIgnoreCaseAndRejectUnknown` | 输入 `" assigned "`、`UNKNOWN`、`null` | 正确解析 ASSIGNED；非法输入抛 IllegalArgumentException | 断言通过 | 通过 |
| AI-12-01 | `createOrderShouldInitializeDefaultsAndPublishSubmittedEvent` | 学生 9 创建工单，紧急度 high，Repo save 后 id=50 | 状态 SUBMITTED、studentId=9、紧急度 HIGH、自动订单号与幂等键；发送 ORDER_SUBMITTED 消息并发布流事件 | 断言全部通过 | 通过 |
| AI-12-02 | `createOrderShouldKeepProvidedOrderNoAndIdempotencyKeyAndFallbackInvalidEmergency` | 手工提供 orderNo/idempotencyKey，紧急度 URGENT | 保留手填值；非法紧急度降级为 LOW | 断言通过 | 通过 |
| AI-12-03 | `updateOrderShouldRejectStudentEditingOthersOrder` | 学生 7 修改学生 9 的工单 8 | 抛出 AuthException（越权） | 断言通过 | 通过 |
| AI-12-04 | `updateOrderShouldRejectMissingOrderOrMissingId` | 无 id；或 id=99 不存在 | 抛出 IllegalArgumentException | 断言通过 | 通过 |

### C.6 故障类别管理

| 用例编号 | 用例名称 | 关键输入/前置条件 | 预期结果 | 实际结果 | 状态 |
|---|---|---|---|---|---|
| AI-08-01 | `createShouldTrimFieldsAndNormalizeSelfFixFlag` | name/code/description 带空格，isSelfFix=1 | 名称/编码/描述 trim；isSelfFix 保持 1；返回 id=10 视图 | 断言通过 | 通过 |
| AI-08-02 | `createShouldRejectDuplicateName` | 已存在同名“水电维修” | 抛 IllegalArgumentException，提示类别名称已存在 | 断言通过 | 通过 |
| AI-08-03 | `createShouldRejectDuplicateCode` | 已存在同编码 DUP | 抛 IllegalArgumentException | 断言通过 | 通过 |
| AI-08-04 | `createShouldRejectBlankName` | 名称为空白 | 抛 IllegalArgumentException | 断言通过 | 通过 |
| AI-08-05 | `deleteShouldBeSoftDelete` | 类别 id=3，isDeleted=0 | 保存后 isDeleted=1（软删除） | 断言通过 | 通过 |

### C.7 排班管理

| 用例编号 | 用例名称 | 关键输入/前置条件 | 预期结果 | 实际结果 | 状态 |
|---|---|---|---|---|---|
| AI-09-01 | `createShouldUppercaseSlotAndStatusAndReturnView` | morning/free 小写输入；师傅角色 WORKER | 保存后时段 MORNING、状态 FREE，视图含师傅姓名 | 断言通过 | 通过 |
| AI-09-02 | `createShouldRejectDuplicateSlot` | 同师傅同日同时段已有排班 | 抛 IllegalArgumentException | 断言通过 | 通过 |
| AI-09-03 | `createShouldRejectNonWorkerAccount` | 所选账号角色 STUDENT | 抛 IllegalArgumentException，提示所选账号不是维修师傅 | 断言通过 | 通过 |
| AI-09-04 | `createShouldRejectInvalidTimeSlot` | 时段 NIGHT | 抛 IllegalArgumentException | 断言通过 | 通过 |
| AI-09-05 | `deleteShouldRejectScheduleWithOrders` | 排班 curOrders=2 | 抛异常，提示已接 2 单不能删除 | 断言通过 | 通过 |
| AI-09-06 | `deleteShouldRemoveScheduleWhenNoOrders` | 排班 curOrders=0 | 调用 repository.delete(schedule) | 断言通过 | 通过 |
| AI-09-07 | `listShouldFilterByStatus` | 两条排班 FREE/REST，筛选 status=free | 只返回 FREE 的 1 条 | 断言通过 | 通过 |

### C.8 埋点与用户画像

| 用例编号 | 用例名称 | 关键输入/前置条件 | 预期结果 | 实际结果 | 状态 |
|---|---|---|---|---|---|
| AI-10-01 | `trackShouldUseAuthContextUserIdAndIgnoreServiceFailure` | 登录用户 9，TrackService.report 抛异常 | 仍返回 code=200、message=ok，且以 userId=9 调用 service | 断言通过 | 通过 |
| AI-10-02 | `meShouldDelegateToTrackProfile` | 登录用户 9，profile 返回 userId=9 | 响应 data.userId=9 | 断言通过 | 通过 |
| AI-10-03 | `myEventsShouldMapKnownFields` | 1 条 stay 事件，duration=3000 | 返回 map 中 eventType=stay、durationMs=3000、eventTime 正确 | 断言通过 | 通过 |
| AI-10-04 | `graphAndRecommendShouldDelegateWithArguments` | 登录用户 9，days=7、limit=3 | 正确调用交互图/推荐服务并返回数据 | 断言通过 | 通过 |
| AI-11-01 | `reportShouldAccumulateClickFeatureAndPublishKafkaEvent` | 上报 click/order/5/session s-1，eventId=e-1 | 内存画像 eventTotal=1、clickCnt=1、realtime=true；Kafka publishTrack 参数正确 | 断言通过 | 通过 |
| AI-11-02 | `reportShouldIgnoreUnknownEventTypeAndNullInput` | eventType=hack；userId/request 为 null | 不写库、不发 Kafka | 断言通过 | 通过 |
| AI-11-03 | `profileShouldFallbackToEmptyViewWhenSnapshotMissing` | 内存无缓存且数据库无快照 | 返回空画像，eventTotal=0、activeLevel=低活跃 | 断言通过 | 通过 |
| AI-11-04 | `recentEventsShouldReturnEmptyListWhenRepositoryFails` | repository 抛异常 | 捕获异常返回空列表 | 断言通过 | 通过 |

### C.9 用户管理

| 用例编号 | 用例名称 | 关键输入/前置条件 | 预期结果 | 实际结果 | 状态 |
|---|---|---|---|---|---|
| AI-13-01 | `usersShouldFilterByKeywordRoleAndStatus` | 两名用户，keyword=张、role=STUDENT、status=ACTIVE | 只返回学生张三 1 条 | 断言通过 | 通过 |
| AI-13-02 | `updateShouldRejectInvalidStatus` | status=DELETED | 抛 AuthException，且不保存用户 | 断言通过 | 通过 |
| AI-13-03 | `updateShouldRevokeSessionsWhenDisablingUser` | status=disabled、phone/email 更新 | 保存状态 DISABLED；调用 revokeAll(1, USER_DISABLED)；记录审计 | 断言通过 | 通过 |
| AI-13-04 | `updateShouldIncludeRoleInfoInView` | 用户关联角色 2（学生） | 视图 roleIds=[2]、roleNames=[学生] | 断言通过 | 通过 |

### C.10 工具类

| 用例编号 | 用例名称 | 关键输入/前置条件 | 预期结果 | 实际结果 | 状态 |
|---|---|---|---|---|---|
| AI-14-01 | `captchaGeneratorShouldProduceFourCharsAndPngDataUri` | 调用随机码和图片生成 | 4 位合法字符；返回 `data:image/png;base64,` 且内容长度正常 | 断言通过 | 通过 |
| AI-14-02 | `cosineSimilarityShouldHandleNormalEmptyAndInvalidVectors` | 同向向量、正交向量、零向量、维度不一致、null | 分别返回 1、0、0、0、0 | 断言通过 | 通过 |
| AI-14-03 | `vectorBytesShouldRoundTripFloatArray` | 浮点数组序列化/反序列化；空输入 | 往返误差 < 0.0001；null 和非法字节返回 null | 断言通过 | 通过 |
| AI-14-04 | `highlightUtilsShouldEscapeHtmlBeforeAddingMarkTags` | 含 `__HL_S__/__HL_E__` 与 `<script>` 的片段 | 保留 `<mark>` 标签；`<script>` 被转义；null 返回空串 | 断言通过 | 通过 |

## 附录 D：测试代码位置、文档与记录摘要

### D.1 测试代码位置

```text
backend/src/test/java/com/example/campusrepair/ai/
  AiProjectAllClassesTest.java
  AiMethodCoverageTest.java
  AiUtilityAiTest.java
  CategoryServiceAiTest.java
  EvaluationControllerAiTest.java
  EvaluationEventProcessorAiTest.java
  EvaluationServiceAiTest.java
  NotificationControllerAiTest.java
  OrderStatusAiTest.java
  RepairOrderServiceImplAiTest.java
  ScheduleServiceAiTest.java
  TrackControllerAiTest.java
  TrackServiceImplAiTest.java
  UserAdminServiceAiTest.java
```

### D.2 相关文档

- `docs/AI测试-后端全类覆盖清单.md`
- `docs/开发规范.md`
- `docs/Kafka消息队列开发说明.md`
- `docs/安全加固策略-纯小白代码导读.md`

### D.3 测试记录摘要

```text
[AI-METHOD-COVERAGE] classes=294 constructors=239 methods=3432
[AI-METHOD-COVERAGE] dataModelMethods=1579
TEST_SUMMARY total=133 failures=0 errors=0 skipped=0 suites=28
AI_TEST_SUMMARY aiClasses=14 aiCases=57 aiFailures=0
```
