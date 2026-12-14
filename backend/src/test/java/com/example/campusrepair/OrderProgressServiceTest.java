package com.example.campusrepair;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.OrderProgressResponse;
import com.example.campusrepair.dto.OrderStatusTransitionRequest;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.entity.OrderStatusLog;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.enums.OrderStatus;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.repository.NotificationRepository;
import com.example.campusrepair.repository.OrderStatusLogRepository;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.mq.StreamEventPublisher;
import com.example.campusrepair.security.LoginPrincipal;
import com.example.campusrepair.service.impl.OrderProgressServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderProgressServiceTest {

    @Mock
    private RepairOrderRepository repairOrderRepository;
    @Mock
    private OrderStatusLogRepository statusLogRepository;
    @Mock
    private NotificationRepository notificationRepository;
    @Mock
    private StreamEventPublisher streamEventPublisher;

    @AfterEach
    void clearContext() {
        AuthContext.clear();
    }

    @Test
    void recordAssignmentShouldWriteTimelineAndNotifyParticipants() {
        AuthContext.set(new LoginPrincipal(99L, "admin", "sid-admin",
                Set.of("ADMIN"), Set.of("*:*")));
        RepairOrder order = order(10L, OrderStatus.ASSIGNED.name(), 8L, 9L, 2);
        when(repairOrderRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(order));
        when(statusLogRepository.findByOrderIdAndRequestKey(10L, "assignment:1"))
                .thenReturn(Optional.empty());
        OrderProgressServiceImpl service = service();

        service.recordAssignment(10L, 8L, "专长匹配", "assignment:1");

        ArgumentCaptor<OrderStatusLog> logCaptor = ArgumentCaptor.forClass(OrderStatusLog.class);
        verify(statusLogRepository).save(logCaptor.capture());
        assertEquals(OrderStatus.SUBMITTED.name(), logCaptor.getValue().getFromStatus());
        assertEquals(OrderStatus.ASSIGNED.name(), logCaptor.getValue().getToStatus());
        assertEquals("assignment:1", logCaptor.getValue().getRequestKey());

        ArgumentCaptor<Notification> notificationCaptor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository, times(2)).save(notificationCaptor.capture());
        List<Long> recipients = notificationCaptor.getAllValues().stream().map(Notification::getUserId).toList();
        assertEquals(Set.of(8L, 9L), Set.copyOf(recipients));
    }

    @Test
    void workerShouldBeAllowedToCancelOwnAssignedOrder() {
        AuthContext.set(new LoginPrincipal(8L, "worker", "sid-worker",
                Set.of("WORKER"), Set.of("order:progress")));
        RepairOrder order = order(11L, OrderStatus.ASSIGNED.name(), 8L, 9L, 3);
        when(repairOrderRepository.findByIdForUpdate(11L)).thenReturn(Optional.of(order));
        when(statusLogRepository.findByOrderIdAndRequestKey(11L, "worker-cancel"))
                .thenReturn(Optional.empty());
        OrderProgressServiceImpl service = service();
        OrderStatusTransitionRequest request = transitionRequest(
                OrderStatus.CANCELLED.name(), "worker-cancel", 3);

        service.transition(11L, request);

        assertEquals(OrderStatus.CANCELLED.name(), order.getStatus());
        assertEquals(4, order.getVersion());
        assertNotNull(order.getGmtModified());
        verify(statusLogRepository).save(any(OrderStatusLog.class));
        verify(notificationRepository, times(2)).save(any(Notification.class));
    }

    @Test
    void duplicateRequestKeyShouldBeIdempotent() {
        AuthContext.set(new LoginPrincipal(9L, "student", "sid-student",
                Set.of("STUDENT"), Set.of("order:progress")));
        RepairOrder order = order(12L, OrderStatus.ASSIGNED.name(), 8L, 9L, 3);
        OrderStatusLog existing = new OrderStatusLog();
        existing.setOrderId(12L);
        existing.setToStatus(OrderStatus.ASSIGNED.name());
        existing.setRequestKey("replay");
        when(repairOrderRepository.findByIdForUpdate(12L)).thenReturn(Optional.of(order));
        when(statusLogRepository.findByOrderIdAndRequestKey(12L, "replay"))
                .thenReturn(Optional.of(existing));
        OrderProgressServiceImpl service = service();

        RepairOrder result = service.transition(12L,
                transitionRequest(OrderStatus.ASSIGNED.name(), "replay", 3));

        assertEquals(order, result);
        verify(statusLogRepository, never()).save(any(OrderStatusLog.class));
        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    void staleVersionShouldBeRejected() {
        AuthContext.set(new LoginPrincipal(9L, "student", "sid-student",
                Set.of("STUDENT"), Set.of("order:progress")));
        RepairOrder order = order(13L, OrderStatus.ASSIGNED.name(), 8L, 9L, 3);
        when(repairOrderRepository.findByIdForUpdate(13L)).thenReturn(Optional.of(order));
        when(statusLogRepository.findByOrderIdAndRequestKey(13L, "stale"))
                .thenReturn(Optional.empty());
        OrderProgressServiceImpl service = service();

        AuthException error = assertThrows(AuthException.class, () -> service.transition(13L,
                transitionRequest(OrderStatus.ON_THE_WAY.name(), "stale", 2)));

        assertEquals(ErrorCode.ORDER_VERSION_CONFLICT, error.getErrorCode());
        verify(statusLogRepository, never()).save(any(OrderStatusLog.class));
    }

    @Test
    void illegalTransitionShouldBeRejected() {
        AuthContext.set(new LoginPrincipal(9L, "student", "sid-student",
                Set.of("STUDENT"), Set.of("order:progress")));
        RepairOrder order = order(14L, OrderStatus.SUBMITTED.name(), null, 9L, 1);
        when(repairOrderRepository.findByIdForUpdate(14L)).thenReturn(Optional.of(order));
        when(statusLogRepository.findByOrderIdAndRequestKey(14L, "illegal"))
                .thenReturn(Optional.empty());
        OrderProgressServiceImpl service = service();

        AuthException error = assertThrows(AuthException.class, () -> service.transition(14L,
                transitionRequest(OrderStatus.PROCESSING.name(), "illegal", 1)));

        assertEquals(ErrorCode.ORDER_STATE_INVALID, error.getErrorCode());
        verify(statusLogRepository, never()).save(any(OrderStatusLog.class));
    }

    @Test
    void markReadShouldRejectOtherUsersNotification() {
        AuthContext.set(new LoginPrincipal(9L, "student", "sid-student",
                Set.of("STUDENT"), Set.of("order:read")));
        Notification notification = new Notification();
        notification.setId(5L);
        notification.setUserId(8L);
        notification.setIsRead(false);
        when(notificationRepository.findById(5L)).thenReturn(Optional.of(notification));
        OrderProgressServiceImpl service = service();

        AuthException error = assertThrows(AuthException.class, () -> service.markRead(5L));

        assertEquals(ErrorCode.ORDER_ACCESS_DENIED, error.getErrorCode());
        verify(notificationRepository, never()).save(any(Notification.class));
    }

    @Test
    void studentShouldCompletePendingAcceptOrder() {
        AuthContext.set(new LoginPrincipal(9L, "student", "sid-student",
                Set.of("STUDENT"), Set.of("order:progress")));
        RepairOrder order = order(40L, OrderStatus.PENDING_ACCEPT.name(), 8L, 9L, 4);
        when(repairOrderRepository.findByIdForUpdate(40L)).thenReturn(Optional.of(order));
        when(statusLogRepository.findByOrderIdAndRequestKey(40L, "accept"))
                .thenReturn(Optional.empty());
        OrderProgressServiceImpl service = service();

        service.transition(40L, transitionRequest(OrderStatus.COMPLETED.name(), "accept", 4));

        assertEquals(OrderStatus.COMPLETED.name(), order.getStatus());
        assertEquals(5, order.getVersion());
        assertNotNull(order.getFinishTime());
        verify(statusLogRepository).save(any(OrderStatusLog.class));
        verify(notificationRepository, times(2)).save(any(Notification.class));
    }

    @Test
    void studentShouldReworkPendingAcceptOrder() {
        AuthContext.set(new LoginPrincipal(9L, "student", "sid-student",
                Set.of("STUDENT"), Set.of("order:progress")));
        RepairOrder order = order(41L, OrderStatus.PENDING_ACCEPT.name(), 8L, 9L, 4);
        when(repairOrderRepository.findByIdForUpdate(41L)).thenReturn(Optional.of(order));
        when(statusLogRepository.findByOrderIdAndRequestKey(41L, "rework"))
                .thenReturn(Optional.empty());
        OrderProgressServiceImpl service = service();

        service.transition(41L, transitionRequest(OrderStatus.PROCESSING.name(), "rework", 4));

        assertEquals(OrderStatus.PROCESSING.name(), order.getStatus());
        assertEquals(5, order.getVersion());
        verify(statusLogRepository).save(any(OrderStatusLog.class));
    }

    @Test
    void workerCompleteShouldRequireResult() {
        AuthContext.set(new LoginPrincipal(8L, "worker", "sid-worker",
                Set.of("WORKER"), Set.of("order:progress")));
        RepairOrder order = order(42L, OrderStatus.PROCESSING.name(), 8L, 9L, 2);
        when(repairOrderRepository.findByIdForUpdate(42L)).thenReturn(Optional.of(order));
        when(statusLogRepository.findByOrderIdAndRequestKey(42L, "complete"))
                .thenReturn(Optional.empty());
        OrderProgressServiceImpl service = service();

        AuthException error = assertThrows(AuthException.class, () -> service.transition(42L,
                transitionRequest(OrderStatus.PENDING_ACCEPT.name(), "complete", 2)));

        assertEquals(ErrorCode.ORDER_RESULT_REQUIRED, error.getErrorCode());
        verify(statusLogRepository, never()).save(any(OrderStatusLog.class));
    }

    @Test
    void progressShouldIncludeCreationNodeAndAllowedTargets() {
        AuthContext.set(new LoginPrincipal(8L, "worker", "sid-worker",
                Set.of("WORKER"), Set.of("order:read", "order:progress")));
        RepairOrder order = order(30L, OrderStatus.ASSIGNED.name(), 8L, 9L, 2);
        when(repairOrderRepository.findById(30L)).thenReturn(Optional.of(order));
        when(statusLogRepository.findByOrderIdOrderByGmtCreateAscIdAsc(30L)).thenReturn(List.of());
        OrderProgressServiceImpl service = service();

        OrderProgressResponse response = service.progress(30L);

        assertEquals(1, response.timeline().size());
        assertNull(response.timeline().get(0).getFromStatus());
        assertEquals(OrderStatus.SUBMITTED.name(), response.timeline().get(0).getToStatus());
        assertEquals(Set.of(OrderStatus.ON_THE_WAY.name(), OrderStatus.CANCELLED.name(),
                OrderStatus.RESCHEDULED.name()), Set.copyOf(response.allowedNextStatuses()));
    }

    @Test
    void progressShouldNotDuplicatePersistedCreationNode() {
        AuthContext.set(new LoginPrincipal(8L, "worker", "sid-worker",
                Set.of("WORKER"), Set.of("order:read")));
        RepairOrder order = order(31L, OrderStatus.ASSIGNED.name(), 8L, 9L, 2);
        OrderStatusLog creation = new OrderStatusLog();
        creation.setOrderId(31L);
        creation.setToStatus(OrderStatus.SUBMITTED.name());
        OrderStatusLog assigned = new OrderStatusLog();
        assigned.setOrderId(31L);
        assigned.setFromStatus(OrderStatus.SUBMITTED.name());
        assigned.setToStatus(OrderStatus.ASSIGNED.name());
        when(repairOrderRepository.findById(31L)).thenReturn(Optional.of(order));
        when(statusLogRepository.findByOrderIdOrderByGmtCreateAscIdAsc(31L))
                .thenReturn(List.of(creation, assigned));
        OrderProgressServiceImpl service = service();

        OrderProgressResponse response = service.progress(31L);

        assertEquals(2, response.timeline().size());
        assertEquals(creation, response.timeline().get(0));
    }

    @Test
    void progressShouldRejectNonParticipant() {
        AuthContext.set(new LoginPrincipal(7L, "student", "sid-other",
                Set.of("STUDENT"), Set.of("order:read")));
        RepairOrder order = order(32L, OrderStatus.ASSIGNED.name(), 8L, 9L, 2);
        when(repairOrderRepository.findById(32L)).thenReturn(Optional.of(order));
        OrderProgressServiceImpl service = service();

        AuthException error = assertThrows(AuthException.class, () -> service.progress(32L));

        assertEquals(ErrorCode.ORDER_ACCESS_DENIED, error.getErrorCode());
    }

    @Test
    void markAllReadShouldOnlyUpdateCurrentUser() {
        AuthContext.set(new LoginPrincipal(9L, "student", "sid-student",
                Set.of("STUDENT"), Set.of("order:read")));
        when(notificationRepository.markAllRead(eq(9L), any(LocalDateTime.class))).thenReturn(3);
        OrderProgressServiceImpl service = service();

        int updated = service.markAllRead();

        assertEquals(3, updated);
        verify(notificationRepository).markAllRead(eq(9L), any(LocalDateTime.class));
    }

    private OrderProgressServiceImpl service() {
        return new OrderProgressServiceImpl(repairOrderRepository, statusLogRepository,
                notificationRepository, streamEventPublisher);
    }

    private RepairOrder order(Long id, String status, Long workerId, Long studentId, int version) {
        RepairOrder order = new RepairOrder();
        order.setId(id);
        order.setOrderNo("RO-TEST-" + id);
        order.setStatus(status);
        order.setWorkerId(workerId);
        order.setStudentId(studentId);
        order.setVersion(version);
        order.setIsDeleted(false);
        return order;
    }

    private OrderStatusTransitionRequest transitionRequest(String target, String key, int version) {
        OrderStatusTransitionRequest request = new OrderStatusTransitionRequest();
        request.setTargetStatus(target);
        request.setIdempotencyKey(key);
        request.setExpectedVersion(version);
        request.setRemark("测试取消");
        return request;
    }
}