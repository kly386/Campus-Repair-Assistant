package com.example.campusrepair.dto;

import com.example.campusrepair.entity.OrderStatusLog;
import com.example.campusrepair.entity.RepairOrder;

import java.util.List;

/** 工单当前状态、可流转状态和完整进度时间线。 */
public record OrderProgressResponse(RepairOrder order,
                                    List<String> allowedNextStatuses,
                                    List<OrderStatusLog> timeline) {
}