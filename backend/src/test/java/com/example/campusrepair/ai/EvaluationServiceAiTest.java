package com.example.campusrepair.ai;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.EvaluationRequest;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.entity.OrderEvaluation;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.enums.OrderStatus;
import com.example.campusrepair.mq.EvaluationEventOutbox;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.repository.NotificationRepository;
import com.example.campusrepair.repository.OrderEvaluationRepository;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.security.LoginPrincipal;
import com.example.campusrepair.service.impl.EvaluationServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AI 测试（IntelliJ IDEA TestSpark 工作流生成后人工筛选、修正）：
 * 覆盖评价服务中「待评价筛选、我的评价、知识候选、Kafka Outbox 异步分支」。
 */
@ExtendWith(MockitoExtension.class)
class EvaluationServiceAiTest {

    @Mock
    private RepairOrderRepository repairOrderRepository;
    @Mock
    private OrderEvaluationRepository evaluationRepository;
    @Mock
    private NotificationRepository notificationRepository;
    @Mock
    private KnowledgeBaseRepository knowledgeBaseRepository;
    @Mock
    private EvaluationEventOutbox evaluationEventOutbox;

    @AfterEach
    void clearAuth() {
        AuthContext.clear();
    }

    @Test
    void pendingOrdersShouldReturnOnlyCompletedAndUnevaluatedOrdersOfCurrentStudent() {
        loginStudent(9L);
        RepairOrder completed = order(1L, OrderStatus.COMPLETED, 9L, 8L);
        RepairOrder processing = order(2L, OrderStatus.PROCESSING, 9L, 8L);
        RepairOrder evaluated = order(3L, OrderStatus.COMPLETED, 9L, 8L);
        when(repairOrderRepository.findByStudentIdAndIsDeletedFalseOrderByGmtCreateDesc(9L))
                .thenReturn(List.of(completed, processing, evaluated));
        when(evaluationRepository.existsByOrderId(1L)).thenReturn(false);
        when(evaluationRepository.existsByOrderId(3L)).thenReturn(true);

        List<RepairOrder> result = service().pendingOrders();

        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).getId());
    }

    @Test
    void myEvaluationsShouldDelegateToRepositoryByCurrentStudent() {
        loginStudent(9L);
        OrderEvaluation evaluation = new OrderEvaluation();
        evaluation.setOrderId(5L);
        when(evaluationRepository.findByStudentIdOrderByGmtCreateDescIdDesc(9L))
                .thenReturn(List.of(evaluation));

        List<OrderEvaluation> result = service().myEvaluations();

        assertEquals(1, result.size());
        assertEquals(5L, result.get(0).getOrderId());
    }

    @Test
    void myKnowledgeCandidatesShouldDelegateToRepositoryByCurrentStudent() {
        loginStudent(9L);
        KnowledgeBase candidate = new KnowledgeBase();
        candidate.setSourceOrderId(6L);
        candidate.setReviewStatus("PENDING");
        when(knowledgeBaseRepository.findOrderCandidatesByStudent(9L))
                .thenReturn(List.of(candidate));

        List<KnowledgeBase> result = service().myKnowledgeCandidates();

        assertEquals(1, result.size());
        assertEquals("PENDING", result.get(0).getReviewStatus());
    }

    @Test
    void submitWithMqOutboxEnabledShouldNotSynchronouslyWriteNotificationAndCandidate() {
        loginStudent(9L);
        RepairOrder order = order(20L, OrderStatus.COMPLETED, 9L, 8L);
        order.setTitle("空调不制冷");
        order.setResult("清洗滤网后恢复正常");
        when(repairOrderRepository.findByIdForUpdate(20L)).thenReturn(Optional.of(order));
        when(evaluationRepository.existsByOrderId(20L)).thenReturn(false);
        when(evaluationRepository.save(any(OrderEvaluation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(evaluationEventOutbox.isAvailable()).thenReturn(true);
        when(evaluationEventOutbox.enqueue(any(RepairOrder.class), any(OrderEvaluation.class), any()))
                .thenReturn(true);

        EvaluationServiceImpl service = service();
        ReflectionTestUtils.setField(service, "evaluationMqEnabled", true);
        ReflectionTestUtils.setField(service, "evaluationEventOutbox", evaluationEventOutbox);

        OrderEvaluation saved = service.submit(request(20L, 5, "很满意"));

        assertEquals(5, saved.getScore());
        verify(evaluationEventOutbox).enqueue(any(RepairOrder.class), any(OrderEvaluation.class), any());
        verify(notificationRepository, never()).save(any(Notification.class));
        verify(knowledgeBaseRepository, never()).save(any(KnowledgeBase.class));
    }

    @Test
    void submitWithoutWorkerShouldNotCreateNotification() {
        loginStudent(9L);
        RepairOrder order = order(21L, OrderStatus.COMPLETED, 9L, null);
        order.setResult("已处理");
        when(repairOrderRepository.findByIdForUpdate(21L)).thenReturn(Optional.of(order));
        when(evaluationRepository.existsByOrderId(21L)).thenReturn(false);
        when(evaluationRepository.save(any(OrderEvaluation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(knowledgeBaseRepository.save(any(KnowledgeBase.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        service().submit(request(21L, 4, "不错"));

        verify(notificationRepository, never()).save(any(Notification.class));
        ArgumentCaptor<KnowledgeBase> captor = ArgumentCaptor.forClass(KnowledgeBase.class);
        verify(knowledgeBaseRepository).save(captor.capture());
        assertEquals("PENDING", captor.getValue().getReviewStatus());
        assertEquals("ORDER", captor.getValue().getSource());
    }

    private EvaluationServiceImpl service() {
        return new EvaluationServiceImpl(repairOrderRepository, evaluationRepository,
                notificationRepository, knowledgeBaseRepository);
    }

    private void loginStudent(Long userId) {
        AuthContext.set(new LoginPrincipal(userId, "student", "sid-test",
                Set.of("STUDENT"), Set.of("order:evaluate", "order:read")));
    }

    private RepairOrder order(Long id, OrderStatus status, Long studentId, Long workerId) {
        RepairOrder order = new RepairOrder();
        order.setId(id);
        order.setOrderNo("RO-AI-" + id);
        order.setStatus(status.name());
        order.setStudentId(studentId);
        order.setWorkerId(workerId);
        order.setIsDeleted(false);
        return order;
    }

    private EvaluationRequest request(Long orderId, int score, String comment) {
        EvaluationRequest request = new EvaluationRequest();
        request.setOrderId(orderId);
        request.setScore(score);
        request.setComment(comment);
        return request;
    }
}
