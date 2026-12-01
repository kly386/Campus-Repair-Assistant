package com.example.campusrepair.service;

import com.example.campusrepair.dto.NotificationSummary;
import com.example.campusrepair.dto.OrderProgressResponse;
import com.example.campusrepair.dto.OrderStatusTransitionRequest;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.entity.RepairOrder;

import java.util.List;

/** 工单进度跟踪与站内通知服务。 */
public interface OrderProgressService {

    /** 当前登录用户可见的工单列表。 */
    List<RepairOrder> myOrders();

    /** 查询工单进度、允许的下一步状态和完整日志。 */
    OrderProgressResponse progress(Long orderId);

    /** 执行状态流转，校验角色、归属、版本、幂等键和状态机白名单。 */
    RepairOrder transition(Long orderId, OrderStatusTransitionRequest request);

    /** 调度派单成功后登记 SUBMITTED → ASSIGNED，保证派单也进入统一日志和通知。 */
    void recordAssignment(Long orderId, Long workerId, String reason, String requestKey);

    /** 当前用户最近 50 条通知和未读数。 */
    NotificationSummary myNotifications();

    /** 将当前用户的一条通知标记为已读。 */
    Notification markRead(Long notificationId);

    /** 将当前用户全部未读通知标记为已读，返回更新条数。 */
    int markAllRead();
}