# SQL 脚本整理说明

> 整理日期：2026-12-13
> 范围：`docs/sql/` 下 20 个业务 SQL、`deploy/docker/*/01-users.sql`，以及当前运行库的真实结构。
> 目标：把零散、顺序敏感的脚本收敛成可直接执行的一套，并保证组员闵娟的自助诊断 / RAG 模块可以独立跑通。

---

## 1. 当前数据库真实状况

### 1.1 规模

| 项目 | 本地库 `campus-repair-mysql`（3306） | 集群主库 `mysql-master`（13306） |
|---|---|---|
| 表数量 | 29 | 29 |
| 字段数量 | 289 | 288 |
| 权限条数 | 43 | 41 |
| 知识库条数 | 5 | 100 |
| 诊断会话 | 0 | 75 |
| 系统配置 | 4 | 4 |
| 用户数 | 8 | 11 |
| 工单数 | 18 | 24 |

完整字段清单（每张表的字段、类型、默认值、索引、模块归属）见
[`docs/数据库表结构.md`](数据库表结构.md)，该文档由运行库 `information_schema` 直接生成。

### 1.2 模块分组（29 张表）

| 模块 | 表 |
|---|---|
| 用户与认证（10） | `user`、`role`、`permission`、`user_role`、`role_permission`、`auth_session`、`login_record`、`login_lock`、`auth_audit_log`、`repair_category` |
| 工单主流程（7） | `repair_order`、`repair_order_attachment`、`order_status_log`、`assignment`、`order_evaluation`、`notification`、`audit_log` |
| 知识与诊断（4） | `knowledge_base`、`knowledge_history`、`diagnosis_session`、`ai_usage_log` |
| 排班与文件（3） | `worker_specialty`、`worker_schedule`、`file_object` |
| 配置（1） | `system_config` |
| 画像与实时流（4） | `track_event`、`user_profile`、`stream_window_stat`、`stream_timeout_alert` |

> 注：`repair_category` 既是故障类别也是知识库分类，归在用户/基础数据侧。

### 1.3 两套库的结构差异（本次已确认）

| 差异 | 本地库 | 集群主库 | 影响 / 处理 |
|---|---|---|---|
| `order_status_log.request_key` | 已有 | **缺失** | 代码实体已映射该字段，进度写入会报“未知列”。`00-schema.sql` 会自动补列 + `uk_order_request` |
| `diagnosis_session.aborted` | `tinyint(1)` | `tinyint unsigned` | 仅显示宽度不同，功能一致，无需处理 |
| `order:progress`、`order:evaluate` 权限 | 已有 | **缺失** | 学生无法推进进度 / 评价。`01-base.sql` 会按 code 补齐 |
| 知识库 / 诊断会话数据 | 5 / 0 | 100 / 75 | 本地未跑过知识种子；执行 `03-knowledge.sql` 即可补齐 100 条 |

---

## 2. 整合结果

新增 6 个文件，全部保留原有 SQL 文件不动：

| 文件 | 行数 | 职责 |
|---|---|---|
| `docs/sql/00-schema.sql` | 669 | 29 张表完整 DDL + 旧库幂等补列 / 补索引 |
| `docs/sql/01-base.sql` | 234 | 角色、43 条权限、授权、3 个可登录账号、5 个类别、4 条配置 |
| `docs/sql/03-knowledge.sql` | 234 | 100 条 APPROVED 自助诊断知识 |
| `docs/sql/02-demo.sql` | 142 | 演示用户、18 条工单、10 条评价、排班、专长 |
| `docs/sql/install.sql` | 17 | 一键按 `00 → 01 → 03 → 02` 执行 |
| `docs/sql/99-verify.sql` | 48 | 安装结果自检 |

配套文档：

- [`docs/sql/README.md`](sql/README.md)：执行顺序、三种运行方式、演示账号、旧文件映射、常见坑。
- 本文件：现状盘点、差异、修正项与验证记录。

---

## 3. 旧脚本去向

| 旧文件 | 去向 | 建议 |
|---|---|---|
| `init.sql` | `00-schema` + `01-base` | 容器入口仍使用；新流程不再单独执行 |
| `auth-rbac.sql`、`auth-seed.sql` | `00-schema` + `01-base` | 退役 |
| `diagnosis-setup.sql` | `00-schema` + `03-knowledge` | 退役 |
| `dashboard-demo.sql` | `02-demo` | 退役 |
| `dispatch-patch.sql`、`schedule-patch.sql`、`user-admin-patch.sql` | `01-base` + `02-demo` | 退役 |
| `knowledge-patch.sql`、`knowledge-review-menu.sql`、`search-module.sql` | `01-base` | 退役 |
| `track-profile.sql`、`stream-dashboard.sql` | `00-schema` + `01-base` | 退役 |
| `diagnosis-patch.sql`、`evaluation-patch.sql`、`file-object-patch.sql`、`ai-usage.sql`、`progress-tracking-patch.sql`、`repair-order-contact-patch.sql`、`student-no-patch.sql` | `00-schema`（部分含 `01-base` 权限） | 退役 |
| `deploy/docker/master/01-users.sql`、`slave/01-users.sql` | 未整合 | **保留**，负责主从账号 |

旧文件暂不删除，确认新脚本可用后再清理，避免影响其他组员。

---

## 4. 本次修正的关键问题

1. **权限 id 冲突**
   `search-module.sql` 早期把 `search:manage` 写成 `id=41`，与 `dispatch-patch.sql` 的
   `dispatch:auto` 冲突。整合版全部按唯一 `code` upsert，不再写死权限 id。

2. **演示账号无法登录**
   `dashboard-demo.sql` 把密码写成明文 `demo123456`，而登录使用 BCrypt。
   整合版改为 `worker123` / `student123` 的 BCrypt 哈希，已用 `BCryptPasswordEncoder` 实测通过。

3. **演示排班 / 专长写死师傅 id**
   旧脚本写死 `worker_id = 3/5/6`，全新库中 demo 用户 id 会变成 4~8，排班错位。
   整合版全部按 `username` 动态取 id。

4. **重复建表 / 重复授权**
   `evaluation-patch`、`file-object-patch`、`ai-usage`、`diagnosis-setup` 与 `init.sql` 重复；
   `knowledge-patch` 与 `knowledge-review-menu` 都插 `menu:knowledge`；
   `search-module` 与 `auth-seed` 都插 `search:manage`。整合后每张表、每条权限只出现一次。

5. **管理员菜单边界**
   管理员显式拥有除 `menu:workbench`（接单工作台，师傅专属）之外的全部菜单；
   工单 / 附件等通用接口由 `*:*` 覆盖，与当前运行库一致。

6. **旧库升级**
   `00-schema.sql` 不删表、不删列、不改已有数据，只按 `information_schema` 判断补缺失字段和索引，
   可安全重复执行。

---

## 5. 验证记录

在临时库 `campus_repair_sqltest` 上完成：

| 验证项 | 结果 |
|---|---|
| 全新库执行 `00 → 01 → 03 → 02` | 通过，29 张表 |
| 从旧结构（`init.sql` 17 表）升级 | 通过，补齐到 29 张表 |
| 第二次重复执行 `01` / `02` | 通过，各项计数不增长 |
| 权限数量 | 43 |
| 角色授权 | ADMIN 33、STUDENT 13、WORKER 12 |
| 知识种子 | 100 条 APPROVED |
| 演示数据 | 5 用户 / 18 工单 / 10 评价 / 18 排班 / 6 专长 |
| 演示账号 BCrypt | `admin123`、`student123`、`worker123` 全部 `matches = true` |
| `order_status_log.request_key` | 自动补齐 |

执行 `99-verify.sql` 可复现以上计数。

---

## 6. 闵娟自助诊断 / RAG 最小执行集

只需：

```bat
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\00-schema.sql
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\01-base.sql
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\03-knowledge.sql
```

说明：

- `00-schema` 创建 `knowledge_base`、`knowledge_history`、`diagnosis_session`、`ai_usage_log` 等表。
- `01-base` 提供 `menu:diagnosis`、故障类别 1~5、系统配置，并创建可登录账号。
- `03-knowledge` 写入 100 条 APPROVED 知识，`embedding` 为 `NULL`，由后端运行时按
  `siliconflow.embedding.model`（默认 `BAAI/bge-m3`）重算。
- 需要演示工单 / 大屏数据时再执行 `02-demo.sql`。
- 后端当前 `server.port=8081`、`spring.jpa.hibernate.ddl-auto=none`，数据库名 `campus_repair`，
  以 `backend/src/main/resources/application.properties` 为准。

---

## 7. 后续建议

1. 确认新脚本可用后，将旧 SQL 移到 `docs/sql/archive/`，避免新同学误执行。
2. 后续表结构变更继续追加到 `00-schema.sql` 的“旧库补列”区，或引入 Flyway 做版本管理。
3. `deploy/docker` 的初始化入口目前只挂 `init.sql`，建议后续改为挂 `00-schema.sql`，
   或在新容器启动后固定执行一次整合脚本。
4. 生产环境不要保留演示账号和 `02-demo.sql` 数据。
