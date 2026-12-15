# 服务评价接口

> 模块负责人：杨思彤  
> 对应职责：服务评价（一单一评、师傅通知）  
> 基础路径：`/api`  
> 认证：请求头 `Authorization: Bearer <accessToken>`，并携带客户端指纹请求头 `X-Client-Fingerprint`。

## 1. 业务规则

- 只有状态为 `COMPLETED` 的工单可以评价。
- 仅工单报修学生本人或管理员可提交评价；一单一评，重复提交返回 `409 EVALUATION_ALREADY_EXISTS`。
- 评分范围 `1~5`，评价内容可空，最大 `500` 字符。
- 提交成功后向该工单的维修师傅写入一条 `EVALUATION` 站内通知；无师傅的工单不发送。
- 评价查询仅工单参与方（学生、师傅）或管理员可见，越权返回 `403 EVALUATION_ACCESS_DENIED`。
- **知识回流**：评分 `>= 4` 且工单维修结论（`repair_order.result`）非空时，系统自动生成一条知识候选
  （`knowledge_base.source=ORDER`、`reviewStatus=PENDING`、`indexStatus=PENDING`），同一工单只生成一次。
  候选只进入管理员的「知识审核」队列，**审核通过后才会入库/建索引**；普通学生无需也不会直接写入知识库。

## 2. 提交评价

`POST /api/evaluations`

请求：

```json
{
  "orderId": 13,
  "score": 5,
  "comment": "维修很及时，问题已解决"
}
```

字段说明：

| 字段 | 必填 | 说明 |
|------|:----:|------|
| orderId | 是 | 待评价工单 ID |
| score | 是 | 评分，1~5 的整数 |
| comment | 否 | 评价内容，最大 500 字符 |

响应：

```json
{
  "code": 200,
  "message": "评价已提交",
  "data": {
    "id": 1,
    "orderId": 13,
    "studentId": 14,
    "workerId": 8,
    "score": 5,
    "comment": "维修很及时，问题已解决",
    "gmtCreate": "2026-11-17T16:47:29",
    "gmtModified": "2026-11-17T16:47:29"
  }
}
```

错误码：

| 场景 | HTTP | errorCode |
|------|:----:|-----------|
| 工单未完成 | 400 | `EVALUATION_ORDER_NOT_COMPLETED` |
| 重复评价 | 409 | `EVALUATION_ALREADY_EXISTS` |
| 评价他人工单 | 403 | `EVALUATION_ACCESS_DENIED` |
| 参数校验失败 | 400 | `VALIDATION_ERROR` |

## 3. 查询工单评价

`GET /api/evaluations/order/{orderId}`

- 未评价时 `data` 为 `null`。
- 仅工单参与方或管理员可查询。

## 4. 我的评价

`GET /api/evaluations/my`

- 返回当前登录学生提交的评价，按评价时间倒序。

## 5. 待评价工单

`GET /api/evaluations/pending`

- 返回当前学生名下的 `COMPLETED` 工单中尚未评价的记录，按创建时间倒序。
- 返回体 `data` 为 `RepairOrder` 列表（含 `id/orderNo/title/result/finishTime` 等），供前端「服务评价」页直接展示。

## 6. 我的知识贡献

`GET /api/evaluations/candidates`

- 返回由本人已评价工单回流生成的 `knowledge_base` 候选，按生成时间倒序。
- 关键字段：`title`、`question`、`answer`、`sourceOrderId`、`reviewStatus`（`PENDING/APPROVED/REJECTED/OFFLINE`）。
- 该接口只读；审核与入库由知识审核模块完成。

## 7. 数据库影响

- `order_evaluation`：保存评价记录，`uk_order_id` 唯一键保证一单一评。
- `permission` 新增 `order:evaluate`，仅 `STUDENT` 角色默认授权；管理员通过 `*:*` 超级权限访问。
- `notification`：评价成功后为维修师傅写入 `type=EVALUATION` 的站内通知。
- `knowledge_base`：评分达标时写入 `source=ORDER` 的知识候选（`existsBySourceOrderId` 去重）。
