package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.EvaluationRequest;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.entity.OrderEvaluation;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.enums.OrderStatus;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.repository.NotificationRepository;
import com.example.campusrepair.repository.OrderEvaluationRepository;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.service.EvaluationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 服务评价实现。
 *
 * <p>只有已完成工单的学生本人可以评价，一单一评；提交后向维修师傅推送站内通知。
 * 行锁保证并发重复提交被串行拦截，数据库唯一键 uk_order_id 作为最终兜底。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvaluationServiceImpl implements EvaluationService {

    private static final String ROLE_ADMIN = "ADMIN";
    private static final String ROLE_STUDENT = "STUDENT";
    private static final String NOTIFICATION_TYPE = "EVALUATION";

    private final RepairOrderRepository repairOrderRepository;
    private final OrderEvaluationRepository evaluationRepository;
    private final NotificationRepository notificationRepository;

    @Override
    @Transactional
    public OrderEvaluation submit(EvaluationRequest request) {
        Long userId = requireUserId();
        RepairOrder order = repairOrderRepository.findByIdForUpdate(request.getOrderId())
                .orElseThrow(() -> AuthException.badRequest("工单不存在或已删除"));

        if (!OrderStatus.COMPLETED.name().equals(order.getStatus())) {
            throw AuthException.badRequest("工单完成后才能评价",
                    ErrorCode.EVALUATION_ORDER_NOT_COMPLETED, "ORDER");
        }
        Set<String> roles = AuthContext.roles();
        boolean admin = roles.contains(ROLE_ADMIN);
        boolean ownerStudent = roles.contains(ROLE_STUDENT) && userId.equals(order.getStudentId());
        if (!admin && !ownerStudent) {
            throw AuthException.forbidden("只能评价自己的工单",
                    ErrorCode.EVALUATION_ACCESS_DENIED, "ORDER");
        }
        if (evaluationRepository.existsByOrderId(order.getId())) {
            throw AuthException.of(HttpStatus.CONFLICT, "该工单已评价，不能重复评价",
                    ErrorCode.EVALUATION_ALREADY_EXISTS, "ORDER", false, null);
        }

        LocalDateTime now = LocalDateTime.now();
        OrderEvaluation evaluation = new OrderEvaluation();
        evaluation.setOrderId(order.getId());
        evaluation.setStudentId(order.getStudentId());
        evaluation.setWorkerId(order.getWorkerId());
        evaluation.setScore(request.getScore());
        evaluation.setComment(StringUtils.hasText(request.getComment())
                ? request.getComment().trim() : null);
        evaluation.setGmtCreate(now);
        evaluation.setGmtModified(now);
        OrderEvaluation saved = evaluationRepository.save(evaluation);

        notifyWorker(order, saved, now);
        log.info("工单 {} 收到评价，score={}, studentId={}", order.getId(), saved.getScore(), userId);
        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public OrderEvaluation findByOrder(Long orderId) {
        RepairOrder order = repairOrderRepository.findById(orderId)
                .filter(item -> !Boolean.TRUE.equals(item.getIsDeleted()))
                .orElseThrow(() -> AuthException.badRequest("工单不存在或已删除"));
        requireParticipant(order);
        return evaluationRepository.findByOrderId(orderId).orElse(null);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderEvaluation> myEvaluations() {
        Long userId = requireUserId();
        return evaluationRepository.findByStudentIdOrderByGmtCreateDescIdDesc(userId);
    }

    private void notifyWorker(RepairOrder order, OrderEvaluation evaluation, LocalDateTime now) {
        if (order.getWorkerId() == null) {
            return;
        }
        StringBuilder content = new StringBuilder("工单 ")
                .append(order.getOrderNo())
                .append(" 获得 ")
                .append(evaluation.getScore())
                .append(" 星评价");
        if (StringUtils.hasText(evaluation.getComment())) {
            content.append("：").append(evaluation.getComment());
        }
        Notification notification = new Notification();
        notification.setUserId(order.getWorkerId());
        notification.setOrderId(order.getId());
        notification.setType(NOTIFICATION_TYPE);
        notification.setTitle("收到学生评价");
        notification.setContent(truncate(content.toString(), 500));
        notification.setIsRead(false);
        notification.setGmtCreate(now);
        notification.setGmtModified(now);
        notificationRepository.save(notification);
    }

    private void requireParticipant(RepairOrder order) {
        Long userId = requireUserId();
        Set<String> roles = AuthContext.roles();
        if (roles.contains(ROLE_ADMIN)
                || userId.equals(order.getStudentId())
                || userId.equals(order.getWorkerId())) {
            return;
        }
        throw AuthException.forbidden("无权查看该工单评价",
                ErrorCode.EVALUATION_ACCESS_DENIED, "ORDER");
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
