# 调度 Agent：人工派单、改约与可配置权重说明

> 负责人：开璐瑶（调度 Agent）
> 适用范围：管理员人工兜底派单、学生/师傅/管理员改约、派单审计、超时改派、评分权重配置
> 最后核对：2026-12-14（P0 主库/从库/ES + P1 权重接口/自动派单/单元测试均已复核）

## 1. 解决的问题

| 现象 | 根因 | 修复方式 |
|------|------|----------|
| 派单/接单时报 500，日志含 `Unknown column 'osl1_0.request_key' in 'field list'` | `order_status_log` 缺少幂等键列，固定写法 `request_key` 没有落库 | 通过进度模块 SQL 补丁补列；日志写入统一走 `OrderProgressService` |
| 工单状态不合法时返回 500「服务器开小差了」 | `IllegalStateException` 落到全局兜底异常处理 | 业务分支统一抛 `AuthException.badRequest(..., ErrorCode.ORDER_STATE_INVALID)`，返回 400 + 明确原因 |
| 自动派单无候选时管理员没有兜底入口 | 只有 `dispatch:auto`，没有人工指定师傅接口 | 新增 `dispatch:assign` 权限与人工派单接口，复用 `claimOrder` 原子 SQL 保证并发安全 |
| 学生/师傅改约调不通 | `dispatch:reschedule` 只授予 ADMIN | 权限补授 STUDENT/WORKER，并在 Service 层做数据范围校验 |
| 改约后时间线看不到“改约”动作 | 直接覆盖状态，不会写中间事件 | 写两段日志：`原状态 → RESCHEDULED → 最终状态`，最终状态仍为可处理的 ASSIGNED/SUBMITTED |

## 2. 接口与权限

| 方法 | 路径 | 权限 | 说明 |
|------|------|------|------|
| GET | `/api/dispatch/orders/{id}/candidates` | `dispatch:assign` | 列出在职师傅，标注时段可用性、专长是否匹配、当前负载 |
| POST | `/api/dispatch/orders/{id}/assign` | `dispatch:assign` | body：`{"workerId":5,"reason":"..."}`，管理员强制指派 |
| PUT | `/api/dispatch/orders/{id}/reschedule` | `dispatch:reschedule` | body：`{"appointmentTime":"2026-12-16T14:00:00"}`，按角色校验归属 |
| GET | `/api/dispatch/orders/{id}/assignments` | `dispatch:read` | 派单决策审计（含人工指定标记） |
| GET | `/api/dispatch/weights` | `dispatch:read` | 查看当前生效的四项评分权重，答辩现场可直接核对 |
| POST | `/api/dispatch/timeout/reassign/run?timeoutMinutes=30` | `dispatch:auto` | 手动触发一次超时改派，和定时任务共用 Service |

权限 SQL：`docs/sql/manual-assign-reschedule-patch.sql`（可重复执行）；规范种子已同步到 `docs/sql/01-base.sql`。
**管理员新增了 `dispatch:assign`，需要重新登录一次才能看到前端“指定师傅”按钮。**

## 3. 关键代码位置

| 位置 | 职责 |
|------|------|
| `backend/src/main/java/com/example/campusrepair/controller/DispatchController.java` | 6 个派单接口的路由、权限注解、时间格式解析（非法格式 400）、当前权重查询 |
| `backend/src/main/java/com/example/campusrepair/service/impl/DispatchServiceImpl.java` L194-L277 | `manualAssign`：状态校验、在职师傅校验、排班/饱和/±1 小时冲突校验、专长不匹配标记、原子抢单、审计 |
| 同文件 L281-L340 | `manualCandidates`：候选师傅可用性排序，不可派原因直接返回前端 |
| 同文件 L344-L435 | `reschedule`：归属校验、终态拦截、冲突/排班校验、负载迁移、版本号 +1、无师傅时重新自动派单 |
| 同文件 L448-L520 | `collectCandidates` / `score`：读取配置权重后评分，权重变化直接体现在分值和 `assignReason` |
| 同文件 L548-L565 | `requireRescheduleAccess`：ADMIN 不限；STUDENT 仅本人；WORKER 仅自己名下 |
| `backend/.../service/DispatchWeightService.java` | 从 `system_config` 读取四项权重，单项非法回退默认值，总和 >1 时按比例归一化 |
| `backend/.../entity/SystemConfig.java`、`repository/SystemConfigRepository.java` | `system_config` 实体与批量键查询 |
| `backend/.../service/impl/OrderProgressServiceImpl.java` L207-L241 | `recordReschedule`：写 `RESCHEDULED` 时间线 + 通知双方，按 `requestKey` 幂等 |
| `backend/.../repository/RepairOrderRepository.java` | `claimOrder` 条件 UPDATE、`findWorkerConflictsExcludingOrder` 自排除冲突查询 |
| `backend/.../repository/UserRepository.java` | `findByRoleAndIsDeleted`：候选师傅查询 |
| `backend/.../dto/ManualAssignRequest.java` | 请求体校验（workerId 必填、reason ≤ 200） |
| `frontend/src/views/Dispatch.vue` | 待派列表“指定师傅”按钮 + 候选弹窗 + 审计里的“人工指定”标签 |
| `frontend/src/views/Orders.vue` | 工单列表/进度抽屉“改约”入口，拦截 `RESCHEDULED` 中间态 |

## 4. 业务规则（答辩可直接按此讲）

1. **人工指定师傅**：只对 `SUBMITTED && workerId == null` 生效；师傅必须在职且状态 ACTIVE。
   排班存在、状态 FREE、未饱和、±1 小时无活单，四项全部通过才能指派。
   专长不匹配**允许强制指派**，但 `assignReason` 追加“管理员强制指派”，并在审计里用黄色标签区分。
   落库复用自动派单同一条 `claimOrder` 条件 UPDATE，双击/多端并抢只有一次成功。
2. **改约**：只允许 `SUBMITTED / ASSIGNED / RESCHEDULED`，`COMPLETED / CANCELLED / REJECTED` 直接 400。
   有师傅时：排除工单自身后做 ±1 小时冲突检测，目标时段必须有 FREE 排班且未饱和；同一事务内旧时段 -1、新时段 +1，保留原师傅并回到 ASSIGNED。
   无师傅时：改约后回到 SUBMITTED，并立即重试自动派单；派不出去就留在待派池等待人工兜底。
   每次改约 `version + 1`，避免前端拿旧版本号继续流转。
3. **权限边界**：接口层只认 `dispatch:reschedule`，Service 层再按角色 + 归属兜底，越权返回 403 `ORDER_ACCESS_DENIED`，不是 500。

## 5. P1：评分权重可配置（2026-12-14）

### 5.1 为什么改

原评分模型把 `专长 40 + 负载 30 + 就近 20 + 紧急 10` 写死在 Java 代码里，调整权重必须改代码、重新打包。P1 改为统一从 `system_config` 读取，管理员改完配置后**下一次自动派单立即生效**，无需重启。

| 配置键 | 默认值 | 含义 | 对应分值 |
|--------|--------|------|----------|
| `dispatch.weight.specialty` | `0.4` | 专长匹配 | 40 分 |
| `dispatch.weight.load` | `0.3` | 负载均衡 | 30 分 |
| `dispatch.weight.distance` | `0.2` | 区域就近 | 20 分 |
| `dispatch.weight.urgency` | `0.1` | 紧急加权 | 10 分 |

`config_value` 使用 0~1 占比。单项缺失或格式非法时回退该项默认值；四项总和超过 1 时按比例归一化，保证满分仍是 100。每次 `autoAssign` 只查一次配置，再传给候选集评分，避免按候选重复查库。

### 5.2 SQL 与接口

- 补丁：`docs/sql/dispatch-weight-config-patch.sql`（可重复执行，已应用到 `mysql-master` 和本地 3306）。
- 规范种子：`docs/sql/01-base.sql`、`docs/sql/init.sql` 已同步默认权重。
- 核对接口：`GET /api/dispatch/weights`（`dispatch:read`），返回当前四项占比，例如：
  `{"specialty":0.4,"load":0.3,"distance":0.2,"urgency":0.1}`。

应用补丁：

```powershell
Get-Content docs\sql\dispatch-weight-config-patch.sql -Raw -Encoding UTF8 |
  docker exec -i mysql-master mysql -ucampus -pChangeMe_123
```

### 5.3 单元测试

| 测试类 | 用例数 | 覆盖点 |
|--------|--------|--------|
| `backend/src/test/java/com/example/campusrepair/DispatchWeightServiceTest.java` | 3 | 正常读取配置、单项非法/缺失回退默认值、总和 >1 归一化 |
| `backend/src/test/java/com/example/campusrepair/DispatchServiceTest.java` | 6 | 配置权重评分、冲突导致无候选、专长不匹配强制指派、改约保留师傅并迁移负载、无师傅改约后重派、终态拒绝改约 |
| 全量 `mvn test` | 通过 | 既有订单进度/评价/短信/邮箱等测试无回归 |

### 5.4 真实接口验证（2026-12-14）

| 场景 | 结果 |
|------|------|
| 管理员登录后 `GET /api/dispatch/weights` | 200，返回 `0.4/0.3/0.2/0.1` |
| 默认权重下自动派单临时工单 | 200，得分 **90**，原因含“专长匹配+40、负载均衡+30、区域就近+15、紧急加权+5” |
| 改为 `0.1/0.2/0.6/0.1` 后再次自动派单 | 200，得分 **80**，原因变为“专长匹配+10、负载均衡+20、区域就近+45、紧急加权+5” |
| 验证后恢复默认权重 | 已恢复 `0.4/0.3/0.2/0.1` |
| 临时工单/派单记录/时间线/通知/排班负载 | 已全部清理；ES 全量重建后 124 条，临时工单文档已删除 |

> 结论：修改 `system_config` 后，下一次派单的 `assignScore` 和 `assignReason` 会立即变化，不需要重新打包或重启后端。

## 6. 本机验证记录（P0，2026-12-13）

| 场景 | 结果 |
|------|------|
| 管理员登录（新权限需重登）→ 候选列表 | 200，返回 3 位师傅，含可用/不可用原因与负载 |
| 管理员人工指派 #13 → 师傅 5 | 200；工单 `SUBMITTED → ASSIGNED`，排班 12-15 MORNING +1，审计记录含“人工指定” |
| 管理员改约 #13 到 12-16 14:00 | 200；保留师傅 5，日志 `ASSIGNED → RESCHEDULED → ASSIGNED`，负载从 12-15 MORNING 迁到 12-16 AFTERNOON |
| 已取消工单 #17 改约 | 400 `ORDER_STATE_INVALID`（不是 500） |
| 非法时间格式 / 过去时间 | 400 `VALIDATION_ERROR` |
| 无排班日期 / 目标时段饱和 / ±1 小时冲突 | 均 400 `ORDER_STATE_INVALID` |
| 学生 8 改学生 7 的工单 / 师傅 5 改别人工单 | 403 `ORDER_ACCESS_DENIED` |
| 学生 7 改自己的 #19（无师傅 → 重派） | 200，自动派给师傅 3，状态 ASSIGNED |
| 师傅 6 改自己名下的 #23 | 200，负载从 12-14 MORNING 迁到 12-15 MORNING |
| 手动触发超时改派（#23 派单时间回拨 60 分钟） | 200；释放 1 单、无可用候选时留回 SUBMITTED，日志有 WARN |
| 自动派单 #20 | 200，中选师傅 3，得分 85 |
| ES 双写 | `campus_search_v1` 中 ORDER:13/19/20/23 状态与 MySQL 一致；管理端全量重建 124 条成功 |
| 前端 `npm run build` / `npm run lint:check` | 均通过 |

验证后已把演示数据复位：6 张 SUBMITTED（#13、#19、#20、#21、#22、#24），#23 保持 ASSIGNED/师傅 6；12-14~12-16 排班全部 FREE 且负载归位；测试用会话已删除。

## 7. 答辩演示注意事项

- 后端在本机 8081，必须用环境变量启动，否则会连错 3306：
  `DB_USERNAME=campus`、`DB_PASSWORD=ChangeMe_123`、`DB_PORT=13306`、`DB_SLAVE_PORT=13307`。
- `app.dispatch.timeout-minutes` 默认 30，定时任务每分钟扫描一次。演示“已派单待接单”时，若担心 30 分钟后被自动改派，可用 `DISPATCH_TIMEOUT_MINUTES=240` 启动；演示超时改派时保持默认即可。
- 若直接改了主库演示数据但 ES 未同步，调用 `POST /api/search/admin/reindex` 全量重建一次（需 `search:manage`）。
