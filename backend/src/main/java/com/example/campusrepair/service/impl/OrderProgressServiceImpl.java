package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.NotificationSummary;
import com.example.campusrepair.dto.OrderProgressResponse;
import com.example.campusrepair.dto.OrderStatusTransitionRequest;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.entity.OrderStatusLog;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.enums.OrderStatus;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.mq.StreamEventPublisher;
import com.example.campusrepair.repository.NotificationRepository;
import com.example.campusrepair.repository.OrderStatusLogRepository;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.service.OrderProgressService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 状态机与进度跟踪实现。
 *1. **工单进度**：状态流转、派单、改约、状态时间线。
 * 2. **通知读取**：通知列表与未读数、单条已读、全部已读。
 * <p>状态变更使用数据库行锁串行执行，并通过 expectedVersion 和 requestKey 双重防护，
 * 保证非法流转被拒绝、重复请求不产生重复日志、并发更新不会覆盖。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderProgressServiceImpl implements OrderProgressService {

    private static final String ROLE_ADMIN = "ADMIN";
    private static final String ROLE_STUDENT = "STUDENT";
    private static final String ROLE_WORKER = "WORKER";
    private static final String NOTIFICATION_TYPE = "ORDER_STATUS";

    private final RepairOrderRepository repairOrderRepository;
    private final OrderStatusLogRepository statusLogRepository;
    private final NotificationRepository notificationRepository;
    private final StreamEventPublisher streamEventPublisher;//状态流事件

    @Override
    @Transactional(readOnly = true)
    //查询我的工单
    public List<RepairOrder> myOrders() {
        Long userId = requireUserId();
        Set<String> roles = AuthContext.roles();
        //管理员可查看所有未删除工单
        if (roles.contains(ROLE_ADMIN)) {
            return repairOrderRepository.findByIsDeletedFalseOrderByGmtCreateDesc();
        }
        //维修师傅查询分配给自己的工单
        if (roles.contains(ROLE_WORKER)) {
            return repairOrderRepository.findByWorkerId(userId).stream()
                    .filter(order -> !Boolean.TRUE.equals(order.getIsDeleted()))
                    .toList();
        }
        return repairOrderRepository.findByStudentIdAndIsDeletedFalseOrderByGmtCreateDesc(userId);
    }

    @Override
    @Transactional(readOnly = true)
    //穿工单进度
    public OrderProgressResponse progress(Long orderId) {
        RepairOrder order = requireVisibleOrder(orderId);
        OrderStatus current = OrderStatus.fromCode(order.getStatus());
        return new OrderProgressResponse(order, allowedTargets(order, current),
                buildTimeline(order));
    }

    /**组装工单时间线
     * 读取完整时间线，并在缺少创建日志的旧数据上补一个创建节点，
     * 保证前端始终能看到「创建工单 → 当前状态」的完整链路。
     */
    private List<OrderStatusLog> buildTimeline(RepairOrder order) {
        List<OrderStatusLog> timeline = new ArrayList<>(
                statusLogRepository.findByOrderIdOrderByGmtCreateAscIdAsc(order.getId()));
        boolean hasCreationNode = !timeline.isEmpty() && timeline.get(0).getFromStatus() == null;
        if (!hasCreationNode) {
            timeline.add(0, creationLog(order));
        }
        return timeline;
    }
    //构造 “创建工单” 的临时时间线节点。
    private OrderStatusLog creationLog(RepairOrder order) {
        OrderStatusLog log = new OrderStatusLog();
        log.setOrderId(order.getId());
        log.setFromStatus(null);
        log.setToStatus(OrderStatus.SUBMITTED.name());
        log.setOperatorId(order.getStudentId());
        log.setRemark("创建工单");
        log.setGmtCreate(order.getGmtCreate());
        return log;
    }

    @Override
    @Transactional
    //状态变更的核心方法
    public RepairOrder transition(Long orderId, OrderStatusTransitionRequest request) {
        Long operatorId = requireUserId();
        RepairOrder order = repairOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> AuthException.badRequest("工单不存在或已删除"));
        requireVisible(order);

        String requestKey = request.getIdempotencyKey().trim();
        OrderStatusLog existingLog = statusLogRepository
                .findByOrderIdAndRequestKey(orderId, requestKey).orElse(null);
        if (existingLog != null) {
            if (existingLog.getToStatus().equalsIgnoreCase(request.getTargetStatus())) {
                return order;
            }
            throw AuthException.of(HttpStatus.CONFLICT, "幂等键已用于其他状态变更",
                    ErrorCode.ORDER_IDEMPOTENCY_CONFLICT, "ORDER", false, null);
        }

        OrderStatus current = OrderStatus.fromCode(order.getStatus());
        OrderStatus target = OrderStatus.fromCode(request.getTargetStatus());
        if (current == target) {
            return order;
        }
        int currentVersion = order.getVersion() == null ? 0 : order.getVersion();
        if (request.getExpectedVersion() == null || request.getExpectedVersion() != currentVersion) {
            throw AuthException.of(HttpStatus.CONFLICT,
                    "工单已被其他操作更新，请刷新后重试",
                    ErrorCode.ORDER_VERSION_CONFLICT, "ORDER", true, null);
        }
        if (!current.canTransitionTo(target)) {
            throw AuthException.of(HttpStatus.CONFLICT,
                    "不允许从「" + current.getLabel() + "」流转到「" + target.getLabel() + "」",
                    ErrorCode.ORDER_STATE_INVALID, "ORDER", false, null);
        }
        if (!canOperate(order, current, target)) {
            throw AuthException.forbidden("无权执行该工单状态变更",
                    ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
        }
        if (target == OrderStatus.PENDING_ACCEPT && !StringUtils.hasText(request.getResult())) {
            throw AuthException.badRequest("提交待验收前必须填写维修结论",
                    ErrorCode.ORDER_RESULT_REQUIRED, "ORDER");
        }

        LocalDateTime now = LocalDateTime.now();
        order.setStatus(target.name());
        order.setVersion(currentVersion + 1);
        order.setGmtModified(now);
        if (target == OrderStatus.PENDING_ACCEPT) {
            order.setResult(request.getResult().trim());
        }
        if (target == OrderStatus.COMPLETED) {
            order.setFinishTime(now);
        }
        repairOrderRepository.save(order);

        OrderStatusLog statusLog = new OrderStatusLog();
        statusLog.setOrderId(orderId);
        statusLog.setFromStatus(current.name());
        statusLog.setToStatus(target.name());
        statusLog.setOperatorId(operatorId);
        statusLog.setRemark(request.getRemark());
        statusLog.setRequestKey(requestKey);
        statusLog.setGmtCreate(now);
        statusLog.setGmtModified(now);
        statusLogRepository.save(statusLog);

        // 流计算旁路：发布状态流转事件（默认关闭，失败不影响业务）
        streamEventPublisher.publishTransition(order, current.name(), target.name());

        notifyParticipants(order, current, target, now);
        log.info("工单状态流转成功，orderId={}, from={}, to={}, operatorId={}",
                orderId, current, target, operatorId);
        return order;
    }

    @Override
    @Transactional
    //登记派单
    public void recordAssignment(Long orderId, Long workerId, String reason, String requestKey) {
        if (workerId == null || !StringUtils.hasText(requestKey)) {
            throw AuthException.badRequest("派单成功但缺少师傅或幂等键");
        }
        RepairOrder order = repairOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> AuthException.badRequest("工单不存在或已删除"));
        if (!OrderStatus.ASSIGNED.name().equals(order.getStatus()) || !workerId.equals(order.getWorkerId())) {
            throw AuthException.badRequest("派单结果与工单状态不一致");
        }
        String normalizedKey = requestKey.trim();
        if (statusLogRepository.findByOrderIdAndRequestKey(orderId, normalizedKey).isPresent()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        OrderStatusLog statusLog = new OrderStatusLog();
        //记录SUBMITTED → ASSIGNED
        statusLog.setOrderId(orderId);
        statusLog.setFromStatus(OrderStatus.SUBMITTED.name());
        statusLog.setToStatus(OrderStatus.ASSIGNED.name());
        statusLog.setOperatorId(AuthContext.userId());
        statusLog.setRemark(truncate(reason, 200));
        statusLog.setRequestKey(normalizedKey);
        statusLog.setGmtCreate(now);
        statusLog.setGmtModified(now);
        statusLogRepository.save(statusLog);
        //给学生和师傅产生派单通知
        notifyParticipants(order, OrderStatus.SUBMITTED, OrderStatus.ASSIGNED, now);
    }

    @Override
    @Transactional
    //登记改约
    public void recordReschedule(Long orderId, String fromStatus, String toStatus,
                                 String remark, String requestKey) {
        if (!StringUtils.hasText(fromStatus) || !StringUtils.hasText(toStatus)
                || !StringUtils.hasText(requestKey)) {
            throw AuthException.badRequest("改约日志缺少状态或幂等键");
        }
        RepairOrder order = repairOrderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> AuthException.badRequest("工单不存在或已删除"));
        if (!toStatus.equals(order.getStatus())) {
            throw AuthException.badRequest("改约日志与工单最终状态不一致");
        }
        String normalizedKey = requestKey.trim();
        if (statusLogRepository.findByOrderIdAndRequestKey(orderId, normalizedKey).isPresent()) {
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        OrderStatus from = OrderStatus.fromCode(fromStatus);
        // 同一次改约写入两段事件：原状态 → 已改约 → 最终状态（ASSIGNED/SUBMITTED）。
        // 这样时间线能明确看到“改约”本身，同时工单仍停留在可继续处理的状态。
        if (from != OrderStatus.RESCHEDULED) {
            saveStatusLog(orderId, from.name(), OrderStatus.RESCHEDULED.name(),
                    truncate(remark, 200), normalizedKey + ":1", now);
        }
        saveStatusLog(orderId, OrderStatus.RESCHEDULED.name(), toStatus,
                OrderStatus.ASSIGNED.name().equals(toStatus)
                        ? "改约后保留原师傅，继续等待接单"
                        : "改约后重新进入待派池",
                normalizedKey + ":2", now);
        notifyParticipants(order, from, OrderStatus.RESCHEDULED, now);
        log.info("工单改约日志已登记，orderId={}, from={}, to={}, operatorId={}",
                orderId, fromStatus, toStatus, AuthContext.userId());
    }

    private void saveStatusLog(Long orderId, String fromStatus, String toStatus,
                               String remark, String requestKey, LocalDateTime now) {
        OrderStatusLog statusLog = new OrderStatusLog();
        statusLog.setOrderId(orderId);
        statusLog.setFromStatus(fromStatus);
        statusLog.setToStatus(toStatus);
        statusLog.setOperatorId(AuthContext.userId());
        statusLog.setRemark(remark);
        statusLog.setRequestKey(requestKey);
        statusLog.setGmtCreate(now);
        statusLog.setGmtModified(now);
        statusLogRepository.save(statusLog);
    }

    @Override
    @Transactional(readOnly = true)
    //读取通知
    public NotificationSummary myNotifications() {
        Long userId = requireUserId();
        List<Notification> items = notificationRepository.findTop50ByUserIdOrderByGmtCreateDescIdDesc(userId);
        long unread = notificationRepository.countByUserIdAndIsReadFalse(userId);
        return new NotificationSummary(unread, items);
    }

    @Override
    @Transactional
    //单条已读
    public Notification markRead(Long notificationId) {
        Long userId = requireUserId();
        Notification notification = notificationRepository.findById(notificationId)
                .orElseThrow(() -> AuthException.badRequest("通知不存在"));
        if (!userId.equals(notification.getUserId())) {
            throw AuthException.forbidden("无权操作该通知",
                    ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
        }
        if (!Boolean.TRUE.equals(notification.getIsRead())) {
            notification.setIsRead(true);
            notification.setGmtModified(LocalDateTime.now());
            notificationRepository.save(notification);
        }
        return notification;
    }

    @Override
    @Transactional
    //全部已读
    public int markAllRead() {
        Long userId = requireUserId();
        return notificationRepository.markAllRead(userId, LocalDateTime.now());
    }

    private List<String> allowedTargets(RepairOrder order, OrderStatus current) {
        List<String> result = new ArrayList<>();
        for (OrderStatus target : current.allowedTargets()) {
            if (canOperate(order, current, target)) {
                result.add(target.name());
            }
        }
        return result;
    }
    //角色操作权限
    private boolean canOperate(RepairOrder order, OrderStatus from, OrderStatus to) {
        Long userId = requireUserId();
        Set<String> roles = AuthContext.roles();
        if (roles.contains(ROLE_ADMIN)) {
            return true;
        }
        if (roles.contains(ROLE_WORKER) && userId.equals(order.getWorkerId())) {
            return to == OrderStatus.CANCELLED
                    || (from == OrderStatus.ASSIGNED
                    && (to == OrderStatus.ON_THE_WAY || to == OrderStatus.RESCHEDULED))
                    || (from == OrderStatus.ON_THE_WAY && to == OrderStatus.PROCESSING)
                    || (from == OrderStatus.PROCESSING && to == OrderStatus.PENDING_ACCEPT);
        }
        if (roles.contains(ROLE_STUDENT) && userId.equals(order.getStudentId())) {
            return to == OrderStatus.CANCELLED
                    || (from == OrderStatus.PENDING_ACCEPT
                    && (to == OrderStatus.COMPLETED || to == OrderStatus.PROCESSING))
                    || (from == OrderStatus.ASSIGNED && to == OrderStatus.RESCHEDULED);
        }
        return false;
    }
   //查询并检验工单可见性
    private RepairOrder requireVisibleOrder(Long orderId) {
        RepairOrder order = repairOrderRepository.findById(orderId)
                .filter(item -> !Boolean.TRUE.equals(item.getIsDeleted()))
                .orElseThrow(() -> AuthException.badRequest("工单不存在或已删除"));
        requireVisible(order);
        return order;
    }
    //获取当前用户
    private void requireVisible(RepairOrder order) {
        Long userId = requireUserId();
        Set<String> roles = AuthContext.roles();
        if (roles.contains(ROLE_ADMIN)) {
            return;
        }
        if (roles.contains(ROLE_STUDENT) && userId.equals(order.getStudentId())) {
            return;
        }
        if (roles.contains(ROLE_WORKER) && userId.equals(order.getWorkerId())) {
            return;
        }
        throw AuthException.forbidden("无权查看该工单",
                ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
    }
    //产生状态通知
    private void notifyParticipants(RepairOrder order, OrderStatus from, OrderStatus to, LocalDateTime now) {
        Set<Long> recipients = new LinkedHashSet<>();
        if (order.getStudentId() != null) {
            recipients.add(order.getStudentId());
        }
        if (order.getWorkerId() != null) {
            recipients.add(order.getWorkerId());
        }
        String title = "工单状态更新：" + to.getLabel();
        String content = truncate("工单 " + order.getOrderNo() + " 已从「" + from.getLabel()
                + "」变更为「" + to.getLabel() + "」", 500);
        for (Long recipient : recipients) {
            Notification notification = new Notification();
            notification.setUserId(recipient);
            notification.setOrderId(order.getId());
            notification.setType(NOTIFICATION_TYPE);
            notification.setTitle(title);
            notification.setContent(content);
            notification.setIsRead(false);
            notification.setGmtCreate(now);
            notification.setGmtModified(now);
            notificationRepository.save(notification);
        }
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    private Long requireUserId() {
        Long userId = AuthContext.userId();
        if (userId == null) {
            throw AuthException.unauthorized("未登录或会话已失效");
        }
        return userId;
    }
}