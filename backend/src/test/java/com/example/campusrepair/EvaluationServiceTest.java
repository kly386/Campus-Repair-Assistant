package com.example.campusrepair;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.EvaluationRequest;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.entity.OrderEvaluation;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.enums.OrderStatus;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.repository.NotificationRepository;
import com.example.campusrepair.repository.OrderEvaluationRepository;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.repository.KnowledgeBaseRepository;
import com.example.campusrepair.security.LoginPrincipal;
import com.example.campusrepair.service.impl.EvaluationServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EvaluationServiceTest {

    @Mock
    private RepairOrderRepository repairOrderRepository;
    @Mock
    private OrderEvaluationRepository evaluationRepository;
    @Mock
    private NotificationRepository notificationRepository;
    @Mock
    private KnowledgeBaseRepository knowledgeBaseRepository;

    @AfterEach
    void clearContext() {
        AuthContext.clear();
    }

    @Test
    void studentShouldEvaluateCompletedOrderAndNotifyWorker() {
        loginStudent(9L);
        RepairOrder order = order(20L, OrderStatus.COMPLETED.name(), 9L, 8L);
        when(repairOrderRepository.findByIdForUpdate(20L)).thenReturn(Optional.of(order));
        when(evaluationRepository.existsByOrderId(20L)).thenReturn(false);
        when(evaluationRepository.save(any(OrderEvaluation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        EvaluationServiceImpl service = service();

        OrderEvaluation saved = service.submit(request(20L, 5, "  维修很及时  "));

        assertEquals(9L, saved.getStudentId());
        assertEquals(8L, saved.getWorkerId());
        assertEquals(5, saved.getScore());
        assertEquals("维修很及时", saved.getComment());

        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository).save(captor.capture());
        assertEquals(8L, captor.getValue().getUserId());
        assertEquals("EVALUATION", captor.getValue().getType());
    }

    @Test
    void shouldRejectEvaluationBeforeOrderCompleted() {
        loginStudent(9L);
        RepairOrder order = order(21L, OrderStatus.PROCESSING.name(), 9L, 8L);
        when(repairOrderRepository.findByIdForUpdate(21L)).thenReturn(Optional.of(order));
        EvaluationServiceImpl service = service();

        assertThrows(AuthException.class, () -> service.submit(request(21L, 5, null)));
        verify(evaluationRepository, never()).save(any(OrderEvaluation.class));
        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    void shouldRejectDuplicateEvaluation() {
        loginStudent(9L);
        RepairOrder order = order(22L, OrderStatus.COMPLETED.name(), 9L, 8L);
        when(repairOrderRepository.findByIdForUpdate(22L)).thenReturn(Optional.of(order));
        when(evaluationRepository.existsByOrderId(22L)).thenReturn(true);
        EvaluationServiceImpl service = service();

        assertThrows(AuthException.class, () -> service.submit(request(22L, 4, "重复")));
        verify(evaluationRepository, never()).save(any(OrderEvaluation.class));
    }

    @Test
    void shouldRejectEvaluatingOthersOrder() {
        loginStudent(7L);
        RepairOrder order = order(23L, OrderStatus.COMPLETED.name(), 9L, 8L);
        when(repairOrderRepository.findByIdForUpdate(23L)).thenReturn(Optional.of(order));
        EvaluationServiceImpl service = service();

        assertThrows(AuthException.class, () -> service.submit(request(23L, 5, null)));
        verify(evaluationRepository, never()).save(any(OrderEvaluation.class));
    }

    @Test
    void shouldCreatePendingKnowledgeCandidateWhenScoreHighAndResultPresent() {
        loginStudent(9L);
        RepairOrder order = order(24L, OrderStatus.COMPLETED.name(), 9L, 8L);
        order.setTitle("宿舍风扇不转");
        order.setDescription("风扇通电后完全不转");
        order.setResult("更换风扇电容后恢复正常");
        when(repairOrderRepository.findByIdForUpdate(24L)).thenReturn(Optional.of(order));
        when(evaluationRepository.existsByOrderId(24L)).thenReturn(false);
        when(evaluationRepository.save(any(OrderEvaluation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(knowledgeBaseRepository.existsBySourceOrderId(24L)).thenReturn(false);
        when(knowledgeBaseRepository.save(any(KnowledgeBase.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        EvaluationServiceImpl service = service();

        service.submit(request(24L, 5, "修得很好"));

        ArgumentCaptor<KnowledgeBase> captor = ArgumentCaptor.forClass(KnowledgeBase.class);
        verify(knowledgeBaseRepository).save(captor.capture());
        KnowledgeBase candidate = captor.getValue();
        assertEquals("ORDER", candidate.getSource());
        assertEquals(24L, candidate.getSourceOrderId());
        assertEquals("PENDING", candidate.getReviewStatus());
        assertEquals("PENDING", candidate.getIndexStatus());
        assertEquals(0, candidate.getHelpful());
        assertEquals("宿舍风扇不转", candidate.getTitle());
        assertEquals("风扇通电后完全不转", candidate.getQuestion());
        assertEquals("更换风扇电容后恢复正常", candidate.getAnswer());
    }

    @Test
    void shouldSkipKnowledgeCandidateWhenScoreBelowThreshold() {
        loginStudent(9L);
        RepairOrder order = order(25L, OrderStatus.COMPLETED.name(), 9L, 8L);
        order.setResult("更换风扇电容后恢复正常");
        when(repairOrderRepository.findByIdForUpdate(25L)).thenReturn(Optional.of(order));
        when(evaluationRepository.existsByOrderId(25L)).thenReturn(false);
        when(evaluationRepository.save(any(OrderEvaluation.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        EvaluationServiceImpl service = service();

        service.submit(request(25L, 3, "一般"));

        verify(knowledgeBaseRepository, never()).save(any(KnowledgeBase.class));
    }

    private EvaluationServiceImpl service() {
        return new EvaluationServiceImpl(repairOrderRepository, evaluationRepository,
                notificationRepository, knowledgeBaseRepository);
    }

    private void loginStudent(Long userId) {
        AuthContext.set(new LoginPrincipal(userId, "student", "sid-student",
                Set.of("STUDENT"), Set.of("order:evaluate")));
    }

    private RepairOrder order(Long id, String status, Long studentId, Long workerId) {
        RepairOrder order = new RepairOrder();
        order.setId(id);
        order.setOrderNo("RO-EVAL-" + id);
        order.setStatus(status);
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
