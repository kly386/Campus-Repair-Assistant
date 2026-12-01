# 进度跟踪与站内通知接口

> 模块负责人：杨思彤  
> 对应职责：工单状态机、进度跟踪、站内通知  
> 基础路径：`/api`  
> 认证：请求头 `Authorization: Bearer <accessToken>`，并携带客户端指纹请求头 `X-Client-Fingerprint`。

## 1. 状态机

```text
SUBMITTED → ASSIGNED → ON_THE_WAY → PROCESSING → PENDING_ACCEPT → COMPLETED
                                                        └→ PROCESSING（返修）
ASSIGNED → RESCHEDULED → ASSIGNED / SUBMITTED
活动状态 → CANCELLED（终态）
```

- `COMPLETED`、`CANCELLED` 为终态，不允许继续流转。
- 自动派单成功的 `SUBMITTED → ASSIGNED` 也写入同一状态日志，并递增工单版本，避免派单绕过进度跟踪。
- 状态写接口统一要求 `order:progress` 权限；后端每次请求实时计算权限，不依赖前端隐藏按钮。
- 学生只能查看自己的工单并执行取消、改约、验收/返修；师傅只能操作派给自己的工单；管理员拥有全量操作权限。

## 2. 查询我的工单

`GET /api/orders/my`

返回当前用户可见、未删除的工单数组。学生按报修人过滤，师傅按接单师傅过滤，管理员返回全部。

## 3. 查询工单进度

`GET /api/orders/{id}/progress`

响应：

```json
{
  "order": {
    "id": 13,
    "orderNo": "RO20261113001",
    "status": "PENDING_ACCEPT",
    "version": 4,
    "result": "更换床架连接螺丝并加固"
  },
  "allowedNextStatuses": ["COMPLETED", "PROCESSING"],
  "timeline": [
    {
      "id": 1,
      "orderId": 13,
      "fromStatus": "ASSIGNED",
      "toStatus": "ON_THE_WAY",
      "operatorId": 13,
      "remark": null,
      "requestKey": "progress-w1",
      "gmtCreate": "2026-11-17T16:47:17"
    }
  ]
}
```

- `allowedNextStatuses` 已结合当前角色和工单归属计算，只返回当前用户可执行的下一步。
- `timeline` 按变更时间和日志 ID 升序返回。
- 若旧数据缺少创建日志，返回结果会在时间线首部补充创建节点：`fromStatus=null`、`toStatus=SUBMITTED`、`remark=创建工单`，保证链路完整。
- 非本人工单返回 `403 ORDER_ACCESS_DENIED`。

## 4. 执行状态流转

`PUT /api/orders/{id}/status`

请求：

```json
{
  "targetStatus": "COMPLETED",
  "idempotencyKey": "bc0e9a2a99c24d2a8d25f5a11d9e7e40",
  "expectedVersion": 4,
  "remark": "学生验收通过",
  "result": "更换床架连接螺丝并加固"
}
```

字段说明：

| 字段 | 必填 | 说明 |
|------|:----:|------|
| targetStatus | 是 | 目标状态，取值见状态机 |
| idempotencyKey | 是 | 最大 64 字符；同一工单重复提交相同键只生效一次 |
| expectedVersion | 是 | 工单当前版本号，用于乐观并发校验 |
| result | 提交待验收时必填 | 维修结论，最大 500 字符 |
| remark | 否 | 操作备注，最大 200 字符 |

处理规则：

1. 使用数据库行锁锁定工单，顺序执行状态机、归属和版本校验。
2. 同一幂等键对应同一目标状态时直接返回当前工单，不重复写日志和通知。
3. 同一幂等键被用于不同目标状态时返回 `409 ORDER_IDEMPOTENCY_CONFLICT`。
4. 非法状态流转返回 `409 ORDER_STATE_INVALID`。
5. 版本号落后返回 `409 ORDER_VERSION_CONFLICT`，前端应刷新工单后重试。
6. 师傅进入 `PENDING_ACCEPT` 前未填写维修结论，返回 `400 ORDER_RESULT_REQUIRED`。

## 5. 站内通知

### 查询通知

`GET /api/notifications`

响应：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "unreadCount": 2,
    "items": [
      {
        "id": 9,
        "userId": 14,
        "orderId": 13,
        "type": "ORDER_STATUS",
        "title": "工单状态更新：已完成",
        "content": "工单 RO20261113001 已从「待验收」变更为「已完成」",
        "isRead": false,
        "gmtCreate": "2026-11-17T16:47:29"
      }
    ]
  }
}
```

每次状态成功流转，向该工单的学生和师傅分别创建通知。相同用户不会收到重复通知。

### 标记已读

`PUT /api/notifications/{id}/read`

仅通知接收者本人可操作；越权返回 `403 ORDER_ACCESS_DENIED`。重复标记已读是幂等操作。

### 全部标记已读

`PUT /api/notifications/read-all`

将当前用户全部未读通知标记为已读，返回本次更新条数；无未读通知时返回 `0`，可重复调用。

## 6. 师傅工作台兼容接口

```text
POST /api/worker/my/orders/{id}/accept   ASSIGNED → ON_THE_WAY
POST /api/worker/my/orders/{id}/start    ON_THE_WAY → PROCESSING
POST /api/worker/my/orders/{id}/complete PROCESSING → PENDING_ACCEPT
```

三个接口都必须提交 `expectedVersion`，内部统一委托状态机服务处理，不允许绕过状态日志和权限检查。

## 7. 数据库影响

- `order_status_log.request_key`：状态流转幂等键。
- `uk_order_request(order_id, request_key)`：同一工单的幂等键唯一。
- `permission` 新增 `order:progress`；`STUDENT`、`WORKER` 角色已授权，`ADMIN` 通过 `*:*` 超级权限访问。
- `notification` 保存站内通知，`is_read` 表示已读状态。