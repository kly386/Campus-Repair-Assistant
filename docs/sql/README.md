# SQL 脚本使用说明（整合版）

本目录原来有 20 个分散的 `.sql` 文件，执行顺序和依赖关系容易出错。现在已整合为
**6 个职责清晰、可重复执行的脚本**，新同学只需要按顺序跑其中 4 个（演示数据可选）。

当前数据库共 **29 张表 / 289 个字段**，完整字段清单见 [`docs/数据库表结构.md`](../数据库表结构.md)。

---

## 1. 脚本清单

| 顺序 | 文件 | 作用 | 是否必须 | 可重复执行 |
|---|---|---|---|---|
| 1 | `00-schema.sql` | 创建 / 升级 29 张表；旧库自动补缺失字段和索引 | 必须 | 是 |
| 2 | `01-base.sql` | 3 个角色、43 条权限、角色授权、3 个可登录账号、5 个故障类别、4 条系统配置 | 必须 | 是 |
| 3 | `03-knowledge.sql` | 100 条 APPROVED 自助诊断知识（RAG 语料） | 自助诊断 / RAG 必须 | 是 |
| 4 | `02-demo.sql` | 5 个演示用户、18 条工单、10 条评价、排班、专长 | 演示 / 大屏可选 | 是 |
| — | `install.sql` | 一键按 `00 → 01 → 03 → 02 → 99` 执行 | 可选 | 是 |
| — | `99-verify.sql` | 安装结果自检（表数、权限数、种子数等） | 可选 | 是 |

> 推荐顺序：**00 → 01 → 03 → 02**。
> 只做自助诊断 / RAG 联调时，执行 **00 → 01 → 03** 即可。

---

## 2. 三种运行方式

### 方式 A：本地 MySQL（3306，Windows 推荐）

在仓库根目录打开 **cmd**（不要在 Windows PowerShell 里直接用 `<`，它不支持输入重定向）：

```bat
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\install.sql
```

只想执行必须的模块：

```bat
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\00-schema.sql
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\01-base.sql
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\03-knowledge.sql
```

### 方式 B：集群主库（docker 容器 `mysql-master`，宿主机 13306）

在仓库根目录逐条执行（`docker exec -i` 从宿主机读取文件，不需要把文件拷进容器）：

```bat
docker exec -i mysql-master mysql --default-character-set=utf8mb4 -uroot -pChangeMe_123 < docs\sql\00-schema.sql
docker exec -i mysql-master mysql --default-character-set=utf8mb4 -uroot -pChangeMe_123 < docs\sql\01-base.sql
docker exec -i mysql-master mysql --default-character-set=utf8mb4 -uroot -pChangeMe_123 < docs\sql\03-knowledge.sql
docker exec -i mysql-master mysql --default-character-set=utf8mb4 -uroot -pChangeMe_123 < docs\sql\02-demo.sql
```

> 把 `ChangeMe_123` 换成你实际的 root 密码。
> 主库执行完会自动复制到从库；如需在从库立即验证，可连 13307。

### 方式 C：图形客户端（Navicat / DataGrip / MySQL Workbench）

按 `00 → 01 → 03 → 02` 的顺序分别打开文件执行即可。
`install.sql` 使用的是 MySQL 客户端的 `SOURCE` 命令，图形客户端里通常不可用，请直接逐个文件执行。

---

## 3. 全新容器首次启动后要做什么

根目录 `docker-compose.yml` 和 `deploy/docker/docker-compose.yml` 目前只把
`docs/sql/init.sql` 挂到 MySQL 的初始化目录，因此容器首次启动后只有 17 张基础表，
**还缺 RBAC、诊断、埋点、流计算等 12 张表**。

首次启动、容器 healthy 后，再执行：

```bat
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\00-schema.sql
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\01-base.sql
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\03-knowledge.sql
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\02-demo.sql
```

`00-schema.sql` 会保留 `init.sql` 已建好的表，只补缺失部分，不会删数据。

---

## 4. 演示账号

| 账号 | 密码 | 角色 | 说明 |
|---|---|---|---|
| `admin` | `admin123` | ADMIN | 管理员 |
| `student` | `student123` | STUDENT | 学生 |
| `worker` | `worker123` | WORKER | 维修师傅 |
| `demo_worker1` / `demo_worker2` | `worker123` | WORKER | 演示师傅（张师傅 / 李师傅） |
| `demo_stu1` / `demo_stu2` / `demo_stu3` | `student123` | STUDENT | 演示学生 |

> 所有密码均为 BCrypt 哈希写入，可直接登录。
> **仅用于开发、演示环境，生产环境必须删除或改密。**

---

## 5. 旧文件去向（哪些还需要执行）

| 旧文件 | 已整合到 | 建议 |
|---|---|---|
| `init.sql` | `00-schema.sql`（表结构）、`01-base.sql`（类别 / 配置） | 容器入口仍会用到，可保留；新流程不再单独执行 |
| `auth-rbac.sql` | `00-schema.sql`（RBAC 表 + user 扩展列 / 索引） | 退役 |
| `auth-seed.sql` | `01-base.sql`（角色 / 权限 / 账号 / 授权） | 退役 |
| `diagnosis-setup.sql` | `00-schema.sql`（4 张表）、`03-knowledge.sql`（100 条知识） | 退役 |
| `diagnosis-patch.sql` | `00-schema.sql`（旧库补列 / 索引） | 退役 |
| `dispatch-patch.sql` | `01-base.sql`（权限）、`02-demo.sql`（排班 / 专长） | 退役 |
| `evaluation-patch.sql` | `00-schema.sql`（评价表）、`01-base.sql`（权限） | 退役 |
| `file-object-patch.sql` | `00-schema.sql`（file_object） | 退役 |
| `knowledge-patch.sql` | `01-base.sql`（知识管理菜单 / 权限） | 退役 |
| `knowledge-review-menu.sql` | `01-base.sql`（审核按钮 / 授权） | 退役 |
| `progress-tracking-patch.sql` | `00-schema.sql`（request_key 等）、`01-base.sql`（权限） | 退役 |
| `repair-order-contact-patch.sql` | `00-schema.sql`（联系电话字段） | 退役 |
| `schedule-patch.sql` | `01-base.sql`（排班权限） | 退役 |
| `search-module.sql` | `01-base.sql`（搜索菜单 / 运维权限） | 退役（ES 代码仍保留） |
| `stream-dashboard.sql` | `00-schema.sql`（流计算表）、`01-base.sql`（菜单） | 退役 |
| `student-no-patch.sql` | `00-schema.sql`（student_no + 唯一索引） | 退役 |
| `track-profile.sql` | `00-schema.sql`（埋点 / 画像表）、`01-base.sql`（菜单） | 退役 |
| `user-admin-patch.sql` | `01-base.sql`（用户管理权限） | 退役 |
| `ai-usage.sql` | `00-schema.sql`（ai_usage_log） | 退役 |
| `dashboard-demo.sql` | `02-demo.sql` | 退役 |
| `deploy/docker/master/01-users.sql`、`slave/01-users.sql` | 未整合 | **保留**，负责创建主从账号，与业务表无关 |

旧文件暂时全部保留，避免影响其他组员的历史操作；确认新脚本可用后再考虑清理。

---

## 6. 已知注意事项

1. **不要在生产库执行 `02-demo.sql`**：会写入演示账号和演示工单。
2. **执行顺序敏感**：项目没有 Flyway / schema_version，必须按 `00 → 01 → 03 → 02`。
3. **演示工单日期不会自动刷新**：`02-demo.sql` 用 `INSERT IGNORE` 去重，第一次执行后
   再跑不会更新日期。需要重新生成时，先删除演示工单（见下方），再执行脚本。
4. **知识种子的 `category_id` 为 1~5**：依赖 `01-base.sql` 在空库中按顺序插入 5 个类别。
   如果旧库的类别 id 已被改动，请先核对 `repair_category` 再导入 `03-knowledge.sql`。
5. **`*:*` 只覆盖接口权限**：管理员菜单仍需显式授权；这是为了不把「接单工作台」
   展示给管理员，与当前运行库行为一致。
6. **中文乱码**：无论本机还是容器，都要带 `--default-character-set=utf8mb4`。
   Windows PowerShell 不要用 `Get-Content | mysql`，改用 `cmd /c "mysql ... < 文件"`。
7. **旧库升级安全**：`00-schema.sql` 只做 `CREATE TABLE IF NOT EXISTS` 和按
   `information_schema` 判断的补列 / 补索引，不会删表、删列或改已有数据。

需要重新生成演示工单时（仅开发库）：

```sql
DELETE oe FROM order_evaluation oe
JOIN repair_order ro ON ro.id = oe.order_id
WHERE ro.idempotency_key LIKE 'demo-idem-%';

DELETE FROM repair_order WHERE idempotency_key LIKE 'demo-idem-%';
```

---

## 7. 自检

```bat
mysql --default-character-set=utf8mb4 -uroot -p < docs\sql\99-verify.sql
```

全新库完整执行后，`cnt` 应与 `expect` 一致：

```text
tables        29
permissions   43
role:ADMIN    33
role:STUDENT  13
role:WORKER   12
knowledge     100
demo_orders   18
...
```
