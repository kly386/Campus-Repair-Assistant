package com.example.stream;

import java.io.Serializable;

/**
 * 工单领域事件（Flink 输入 POJO）。
 * 字段与后端 StreamEventPublisher 发布的 JSON 一一对应。
 * 定义了一个"数据模板"，规定一条事件包含哪些字段：
 */
public class OrderEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    public String eventId;        // 事件编号
    public String eventType;      // 事件类型
    public Long orderId;          // 工单编号
    public String fromStatus;     // 原状态
    public String toStatus;       // 新状态
    public String building;       // 楼栋
    public Long categoryId;       // 类别编号
    public String categoryName;   // 类别名称
    public Long workerId;         // 维修工
    public Long studentId;        // 学生
    public String eventTime;      // 事件发生时间

    public OrderEvent() {
    }

    public String buildingDim() {
        return building == null || building.isEmpty() ? "未知楼栋" : building;
    }

    public String categoryDim() {
        if (categoryName != null && !categoryName.isEmpty()) {
            return categoryName;
        }
        return categoryId == null ? "未知类别" : "类别" + categoryId;
    }

    public String statusDim() {
        return toStatus == null || toStatus.isEmpty() ? "UNKNOWN" : toStatus;
    }
}
