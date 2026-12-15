# Campus Repair Assistant 性能测试报告（LoadRunner）

| 项目 | 内容 |
|---|---|
| 报告名称 | Campus Repair Assistant 接口性能基线测试报告 |
| 报告版本 | V1.0 |
| 报告日期 | 2026-12-15 |
| 测试人员 | 伍梦圆 |
| 测试对象 | 校园报修助手后端接口（RAG 状态查询、分类查询、工单列表、AI 诊断会话） |
| 测试工具 | LoadRunner（VuGen / Controller / Analysis） |
| 测试结论 | **通过**：10/30/50 并发梯度下 4 个业务事务全部通过，失败 0、错误 0，通过率 100% |

---

## 1. 测试概述

### 1.1 测试目的
1. 验证系统在 10/30/50 用户并发梯度下的接口可用性与响应时间基线。
2. 观察核心查询/诊断接口在持续 5 分钟压力下的吞吐、错误率与长尾响应情况。
3. 为后续性能优化与容量评估提供可复现的脚本、场景与结果基线。

### 1.2 测试对象（本次测的是什么）
本次选取与“智能报修/知识库诊断/工单管理”相关的 4 个真实 HTTP 接口做接口级并发测试（非页面 UI 点击脚本）：

| 事务 | 方法 | 接口 | 说明 | 校验点 |
|---|---|---|---|---|
| T01_chroma_status | GET | `/api/knowledge/admin/rag/status` | 查询 RAG/Chroma 向量库状态（管理端接口） | 响应包含 `code":200` |
| T02_categories | GET | `/api/categories` | 查询报修分类列表（报修页基础数据） | 响应包含 `code":200` |
| T03_orders_my | GET | `/api/orders/my` | 查询当前用户工单列表（工单管理页数据） | 响应包含 `orderNo` |
| T04_diagnosis | POST | `/api/knowledge/session` | 发起 AI 诊断会话（智能报修/知识库诊断核心链路） | 响应包含 `sessionId` |

说明：`/api/knowledge/admin/rag/sync-chroma` 为重建/同步操作，不纳入并发压测范围。

### 1.3 测试范围
- 纳入：上述 4 个接口的并发执行、事务响应时间、吞吐/点击率、事务通过率、错误数。
- 不纳入：前端页面渲染性能、WebSocket 实时推送压测、文件上传/导出压测、数据库/Redis/Chroma 单组件专项压测、破坏性同步接口。

### 1.4 测试结论
10U/30U/50U 三个梯度场景均执行完成，所有事务 Pass，Fail=0，Error=0。平均响应时间随并发上升而增加（50U 平均 50~74ms），但仍在毫秒级；50U 存在 2.1~5.7s 长尾（Max），未造成事务失败，建议后续结合服务器资源监控定位抖动来源。

---

## 2. 测试环境

| 项目 | 配置 |
|---|---|
| 操作系统 | Windows 11（本机） |
| 后端服务 | `http://127.0.0.1:8081`（Spring Boot，local 配置） |
| 数据库 | MySQL 主从：`127.0.0.1:13306/13307`（`campus_repair`） |
| 向量库 | Chroma `http://127.0.0.1:8001`（collection: `campus_knowledge`） |
| 压测工具 | LoadRunner VuGen / Controller / Analysis |
| 脚本协议 | Web HTTP/HTML |
| 鉴权方式 | 预生成管理员 JWT（`Authorization: Bearer <ADMIN_JWT_TOKEN>`）+ 固定指纹 `X-Client-Fingerprint: loadrunner-sync` |
| 结果来源 | `D:\Campus-Repair-Assistant-LoadRunner` Analysis 摘要 / `核心结果解读.txt` |

> 说明：JWT、数据库密码、`.env` 等敏感信息不入库；脚本中 token 已脱敏为 `<ADMIN_JWT_TOKEN>`。

---

## 3. 测试策略与方法

- 脚本方式：VuGen Web HTTP/HTML，4 个接口按顺序放在 `Action` 中，每个接口使用 `lr_start_transaction/lr_end_transaction` 单独计时。
- 鉴权处理：登录接口有图形验证码，不适合直接压测登录流程；本次使用预生成管理员 token + 与会话绑定的固定设备指纹，保证鉴权链路有效且不引入验证码噪声。
- 检查点：通过 `web_reg_find` 校验关键响应字段（`code`/`orderNo`/`sessionId`），避免“HTTP 200 但业务失败”被误计为成功。
- 思考时间/节奏：关闭 Think Time；设置 Pacing 为迭代结束后随机间隔 1~3 秒，避免无间隔 hammer。
- 场景模型：手动场景（Manual Scenario），按并发梯度分别执行 10U/30U/50U。
- 结果口径：以 Controller/Analysis 导出的 Summary 为准；仓库仅保存报告、脚本源码、场景文件，不保存原始结果库/日志。

---

## 4. 场景配置

| 场景 | 并发用户数 | Start | Duration | Stop | Think Time | Pacing |
|---|---:|---|---|---|---|---|
| 10U | 10 | 2 users / 30s | 5 min | 2 users / 10s | Ignore | 迭代结束后 1~3s |
| 30U | 30 | 5 users / 30s | 5 min | 5 users / 10s | Ignore | 迭代结束后 1~3s |
| 50U | 50 | 10 users / 30s | 5 min | 10 users / 10s | Ignore | 迭代结束后 1~3s |

---

## 5. 测试执行结果

### 5.1 总体指标

| 指标 | 10U | 30U | 50U |
|---|---:|---:|---:|
| Maximum Running Vusers | 10 | 30 | 50 |
| Duration | 7m43s | 8m23s | 7m44s |
| Total Throughput (Bytes) | 45,442,312 | 142,535,150 | 216,745,813 |
| Average Throughput (Bytes/s) | 97,936.02 | 282,807.84 | 466,120.03 |
| Total Hits | 7,148 | 22,420 | 34,092 |
| Average Hits/s | 15.405 | 44.484 | 73.316 |
| Total Passed Transactions | 8,955 | 28,085 | 42,715 |
| Total Failed Transactions | 0 | 0 | 0 |
| Total Errors | 0 | 0 | 0 |

### 5.2 事务响应时间（秒）

| 事务 | 10U Avg | 10U 90% | 30U Avg | 30U 90% | 50U Avg | 50U 90% | 50U Max | 50U Std.Dev |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| T01_chroma_status | 0.025 | 0.030 | 0.029 | 0.031 | 0.050 | 0.054 | 2.854 | 0.137 |
| T02_categories | 0.026 | 0.033 | 0.033 | 0.036 | 0.053 | 0.061 | 2.217 | 0.095 |
| T03_orders_my | 0.027 | 0.034 | 0.035 | 0.037 | 0.053 | 0.063 | 2.117 | 0.071 |
| T04_diagnosis | 0.029 | 0.053 | 0.050 | 0.053 | 0.074 | 0.092 | 2.817 | 0.081 |
| Action_Transaction | 0.118 | 0.145 | 0.146 | 0.157 | 0.229 | 0.267 | 5.669 | 0.361 |

### 5.3 事务通过情况

| 场景 | 每事务 Pass | 每事务 Fail | 每事务 Stop |
|---|---:|---:|---:|
| 10U | 1,787 | 0 | 0 |
| 30U | 5,605 | 0 | 0 |
| 50U | 8,523 | 0 | 0 |

（4 个业务事务 + Action_Transaction/vuser_init/vuser_end 事务均为 Pass）

---

## 6. 结果分析

- **稳定性**：三档并发下事务失败数与错误数均为 0，说明被测接口在该负载下未出现功能性失败或 HTTP/脚本校验错误。
- **响应时间**：平均响应时间随并发增长（T04 诊断接口 0.029s → 0.050s → 0.074s），但 50U 90% 仍 ≤ 0.092s，整体处于可接受范围。
- **吞吐能力**：Hits/s 从 15.405 增长到 73.316，吞吐随并发近似线性增长，未出现明显崩塌。
- **长尾**：50U 最大响应时间达到 2.1~5.7s（Std.Deviation 也明显高于 10U/30U），说明存在偶发抖动；因未失败，当前判定为性能风险观察项而非阻塞缺陷。

---

## 7. 限制与说明

1. 本次为接口级基线测试，不代表真实用户端到端页面体验。
2. 使用预生成管理员 token + 固定设备指纹，绕过了验证码登录流程；鉴权有效性依赖该会话未过期（401 时需重生成 token 并更新会话 jti）。
3. 未纳入写入类高风险接口（如同步 Chroma、批量导入/删除）和文件上传接口。
4. 未同步采集 CPU/内存/JVM/DB/Chroma 资源监控，50U 长尾原因需后续结合监控定位。
5. 原始 LoadRunner 结果（`.lrr/.lra/.mdb/.eve/log`、Analysis HTML）体积大且含本地路径，不入库；仓库仅保留可复现资产（脚本/场景/报告）。

---

## 8. 复现方式

1. 启动后端（8081）、MySQL（13306/13307）、Chroma（8001）。
2. 在本地准备有效管理员 JWT，并替换 `script/Campus-Repair-Assistant-HTTP/vuser_init.c` 中的 `<ADMIN_JWT_TOKEN>`（仅本地替换，不提交）。
3. 用 VuGen 打开 `script/Campus-Repair-Assistant-HTTP/Campus-Repair-Assistant-HTTP.usr`，确认 Run-time Settings（Pacing/Log/Think Time）。
4. 用 Controller 打开 `scenarios/` 下对应 `.lrs` 场景执行 10U/30U/50U。
5. 用 Analysis 打开结果目录生成 Summary，对照本报告字段记录。

---

## 9. 资产清单

| 资产 | 路径 | 说明 |
|---|---|---|
| 性能测试报告 | `docs/performance-loadrunner/LoadRunner性能测试报告.md` | 本报告 |
| 目录说明 | `docs/performance-loadrunner/README.md` | 目录用途与脱敏说明 |
| VuGen 脚本 | `docs/performance-loadrunner/script/Campus-Repair-Assistant-HTTP/` | `Action.c`/`vuser_init.c`/`vuser_end.c`/cfg/usr |
| Controller 场景 | `docs/performance-loadrunner/scenarios/` | 10U/30U/50U `.lrs` |
