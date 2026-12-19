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

    /**
     * 改约成功后登记 RESCHEDULED 事件：时间线依次出现「原状态 → 已改约 → 最终状态」，
     * 并向学生和师傅发送改约通知。最终状态由调用方先落库（有师傅 ASSIGNED / 无师傅 SUBMITTED）。
     *
     * @param orderId    工单ID
     * @param fromStatus 改约前状态
     * @param toStatus   改约后最终状态
     * @param remark     改约说明
     * @param requestKey 幂等键
     */
    void recordReschedule(Long orderId, String fromStatus, String toStatus,
                          String remark, String requestKey);

    /** 当前用户最近 50 条通知和未读数。 */
    NotificationSummary myNotifications();

    /** 将当前用户的一条通知标记为已读。 */
    Notification markRead(Long notificationId);

    /** 将当前用户全部未读通知标记为已读，返回更新条数。 */
    int markAllRead();
}