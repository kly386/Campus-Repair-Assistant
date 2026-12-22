package com.example.campusrepair.service.impl;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.EvaluationRequest;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.entity.OrderEvaluation;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.enums.OrderStatus;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.mq.EvaluationEventOutbox;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.NotificationRepository;
import com.example.campusrepair.repository.OrderEvaluationRepository;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.service.EvaluationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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

    /** 知识回流候选的门槛：评分达到该值且维修结论非空时才生成候选。 */
    private static final int KNOWLEDGE_FEEDBACK_MIN_SCORE = 4;

    private final RepairOrderRepository repairOrderRepository;
    private final OrderEvaluationRepository evaluationRepository;
    private final NotificationRepository notificationRepository;
    private final KnowledgeBaseRepository knowledgeBaseRepository;

    /**
     * 可选注入：单元测试直接 new 时保持 null / false，走同步分支；
     * Spring 运行时由配置开启 Kafka 事件链路。
     */
    @Autowired(required = false)
    private EvaluationEventOutbox evaluationEventOutbox;

    @Value("${app.mq.evaluation.enabled:false}")
    private boolean evaluationMqEnabled;

    @Override
    @Transactional
    // 1. 业务提交与 Outbox 同事务
    public OrderEvaluation submit(EvaluationRequest request) {
        //1.获取当前登录用户
        Long userId = requireUserId();
        //2.锁定工单
        RepairOrder order = repairOrderRepository.findByIdForUpdate(request.getOrderId())
                .orElseThrow(() -> AuthException.badRequest("工单不存在或已删除"));
        //3.判断是否完成
        if (!OrderStatus.COMPLETED.name().equals(order.getStatus())) {
            throw AuthException.badRequest("工单完成后才能评价",
                    ErrorCode.EVALUATION_ORDER_NOT_COMPLETED, "ORDER");
        }
        Set<String> roles = AuthContext.roles();
        //4.判断评价权限 只有已完成工单的学生本人/管理员可评价
        boolean admin = roles.contains(ROLE_ADMIN);
        boolean ownerStudent = roles.contains(ROLE_STUDENT) && userId.equals(order.getStudentId());
        if (!admin && !ownerStudent) {
            throw AuthException.forbidden("只能评价自己的工单",
                    ErrorCode.EVALUATION_ACCESS_DENIED, "ORDER");
        }
        //5.防止重复评级
        if (evaluationRepository.existsByOrderId(order.getId())) {
            throw AuthException.of(HttpStatus.CONFLICT, "该工单已评价，不能重复评价",
                    ErrorCode.EVALUATION_ALREADY_EXISTS, "ORDER", false, null);
        }

        LocalDateTime now = LocalDateTime.now();
        //创建评价
        OrderEvaluation evaluation = new OrderEvaluation();
        evaluation.setOrderId(order.getId());
        evaluation.setStudentId(order.getStudentId());
        evaluation.setWorkerId(order.getWorkerId());
        evaluation.setScore(request.getScore());
        evaluation.setComment(StringUtils.hasText(request.getComment())
                ? request.getComment().trim() : null);
        evaluation.setGmtCreate(now);
        evaluation.setGmtModified(now);//保存评价记录
        OrderEvaluation saved = evaluationRepository.save(evaluation);

        boolean queued = false;
        //写outbox
        if (evaluationMqEnabled && evaluationEventOutbox != null && evaluationEventOutbox.isAvailable()) {
            queued = evaluationEventOutbox.enqueue(order, saved, now);
        }
        if (queued) {
            log.info("工单 {} 评价事件已入 Outbox，等待 Kafka 异步通知/知识回流", order.getId());
        } else {
            // Kafka MQ 未开启或 Outbox 不可用时保持原有同步行为，避免影响既有功能
            notifyWorker(order, saved, now);
            createKnowledgeCandidate(order, saved, now);
        }
        log.info("工单 {} 收到评价，score={}, studentId={}", order.getId(), saved.getScore(), userId);
        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    //查询工单评价
    public OrderEvaluation findByOrder(Long orderId) {
        RepairOrder order = repairOrderRepository.findById(orderId)
                .filter(item -> !Boolean.TRUE.equals(item.getIsDeleted()))
                .orElseThrow(() -> AuthException.badRequest("工单不存在或已删除"));
        requireParticipant(order);
        return evaluationRepository.findByOrderId(orderId).orElse(null);
    }

    @Override
    @Transactional(readOnly = true)
    //查询我的评价
    public List<OrderEvaluation> myEvaluations() {
        Long userId = requireUserId();
        return evaluationRepository.findByStudentIdOrderByGmtCreateDescIdDesc(userId);
    }

    @Override
    @Transactional(readOnly = true)
    //查询待评价
    public List<RepairOrder> pendingOrders() {
        Long userId = requireUserId();
        return repairOrderRepository.findByStudentIdAndIsDeletedFalseOrderByGmtCreateDesc(userId).stream()
                .filter(order -> OrderStatus.COMPLETED.name().equals(order.getStatus()))
                .filter(order -> !evaluationRepository.existsByOrderId(order.getId()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    //我的知识贡献度
    public List<KnowledgeBase> myKnowledgeCandidates() {
        Long userId = requireUserId();
        return knowledgeBaseRepository.findOrderCandidatesByStudent(userId);
    }

    /**
     * 评价达标后生成「知识候选」，只写 review_status=PENDING 的候选，不直接进入知识库。
     *
     * <p>规则与文档一致：评分 ≥ 4 且维修结论非空才回流；同一工单最多生成一条候选。
     * 审核（PENDING → APPROVED）由管理端知识审核页负责，本方法不做任何自动通过。</p>
     */
    private void createKnowledgeCandidate(RepairOrder order, OrderEvaluation evaluation, LocalDateTime now) {
        if (evaluation.getScore() == null || evaluation.getScore() < KNOWLEDGE_FEEDBACK_MIN_SCORE) {
            return;
        }
        if (!StringUtils.hasText(order.getResult())) {
            return;
        }
        try {
            if (knowledgeBaseRepository.existsBySourceOrderId(order.getId())) {
                return;
            }
            KnowledgeBase candidate = new KnowledgeBase();
            candidate.setTitle(truncate(resolveTitle(order), 100));
            candidate.setKeyword(truncate(resolveKeyword(order), 100));
            candidate.setQuestion(truncate(resolveQuestion(order), 255));
            candidate.setAnswer(order.getResult().trim());
            candidate.setCategoryId(order.getCategoryId());
            candidate.setSource("ORDER");
            candidate.setSourceOrderId(order.getId());
            candidate.setHelpful(0);
            candidate.setReviewStatus("PENDING");
            candidate.setIsDeleted(false);
            candidate.setContentVersion(1);
            candidate.setIndexStatus("PENDING");
            candidate.setGmtCreate(now);
            candidate.setGmtModified(now);
            KnowledgeBase saved = knowledgeBaseRepository.save(candidate);
            log.info("工单 {} 评价达标，生成知识候选 id={}，等待管理端审核", order.getId(), saved.getId());
        } catch (Exception e) {
            // 知识回流属于评价的旁路增强，失败不能影响评价本身
            log.warn("工单 {} 生成知识候选失败（不影响评价）: {}", order.getId(), e.getMessage());
        }
    }

    private String resolveTitle(RepairOrder order) {
        if (StringUtils.hasText(order.getTitle())) {
            return order.getTitle().trim();
        }
        return "工单 " + (StringUtils.hasText(order.getOrderNo()) ? order.getOrderNo() : order.getId()) + " 维修经验";
    }

    private String resolveKeyword(RepairOrder order) {
        if (StringUtils.hasText(order.getTitle())) {
            return order.getTitle().trim();
        }
        return "历史工单维修经验";
    }

    private String resolveQuestion(RepairOrder order) {
        if (StringUtils.hasText(order.getDescription())) {
            return order.getDescription().trim();
        }
        return resolveTitle(order);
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
