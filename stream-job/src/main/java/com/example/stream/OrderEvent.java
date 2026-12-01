package com.example.stream;

import java.io.Serializable;

/**
 * 工单领域事件（Flink 输入 POJO）。
 * 字段与后端 StreamEventPublisher 发布的 JSON 一一对应。
 */
public class OrderEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    public String eventId;
    public String eventType;
    public Long orderId;
    public String fromStatus;
    public String toStatus;
    public String building;
    public Long categoryId;
    public String categoryName;
    public String emergencyLevel;
    public Long workerId;
    public Long studentId;
    public String eventTime;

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
