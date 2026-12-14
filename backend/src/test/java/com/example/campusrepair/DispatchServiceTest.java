package com.example.campusrepair;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.entity.Assignment;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.entity.User;
import com.example.campusrepair.entity.WorkerSchedule;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.repository.AssignmentRepository;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.repository.UserRepository;
import com.example.campusrepair.repository.WorkerScheduleRepository;
import com.example.campusrepair.repository.WorkerSpecialtyRepository;
import com.example.campusrepair.search.service.SearchSyncService;
import com.example.campusrepair.security.LoginPrincipal;
import com.example.campusrepair.service.DispatchWeightService;
import com.example.campusrepair.service.DispatchWeightService.DispatchWeights;
import com.example.campusrepair.service.OrderProgressService;
import com.example.campusrepair.service.impl.DispatchServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 调度 Agent 核心流程单测：权重评分、冲突候选、人工派单、改约与自动重派、终态拦截。
 */
@ExtendWith(MockitoExtension.class)
class DispatchServiceTest {

    @Mock
    private RepairOrderRepository repairOrderRepository;
    @Mock
    private WorkerScheduleRepository workerScheduleRepository;
    @Mock
    private WorkerSpecialtyRepository workerSpecialtyRepository;
    @Mock
    private AssignmentRepository assignmentRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private OrderProgressService orderProgressService;
    @Mock
    private SearchSyncService searchSyncService;
    @Mock
    private DispatchWeightService dispatchWeightService;

    @AfterEach
    void clearContext() {
        AuthContext.clear();
    }

    @Test
    void autoAssignShouldScoreWithConfiguredWeights() {
        LocalDateTime appointment = LocalDateTime.of(2026, 12, 20, 14, 0);
        RepairOrder order = order(100L, "SUBMITTED", null, 5L, "HIGH", appointment);
        WorkerSchedule schedule = schedule(11L, 7L, appointment.toLocalDate(), "AFTERNOON",
                "1栋,2栋", "FREE", 4, 2);

        when(repairOrderRepository.findById(100L)).thenReturn(Optional.of(order));
        // 配置比默认值更偏专长：50/20/20/10；排班剩余 50%，区域覆盖 1 栋，HIGH 全额再乘剩余率
        when(dispatchWeightService.current()).thenReturn(
                new DispatchWeights(decimal("0.5"), decimal("0.2"), decimal("0.2"), decimal("0.1")));
        when(workerScheduleRepository.findByWorkDate(appointment.toLocalDate()))
                .thenReturn(List.of(schedule));
        when(workerSpecialtyRepository.findWorkerIdByCategoryId(5L)).thenReturn(List.of(7L));
        when(repairOrderRepository.findWorkerConflicts(eq(7L), any(), any(), anyList()))
                .thenReturn(List.of());
        when(repairOrderRepository.claimOrder(eq(100L), eq(7L), any(), anyString())).thenReturn(1);
        when(assignmentRepository.save(any(Assignment.class))).thenAnswer(invocation -> {
            Assignment assignment = invocation.getArgument(0);
            assignment.setId(1L);
            return assignment;
        });
        when(workerScheduleRepository.incrementCurOrders(11L)).thenReturn(1);

        Assignment result = service().autoAssign(100L);

        assertEquals(7L, result.getWorkerId());
        assertEquals(new BigDecimal("85.00"), result.getAssignScore());
        assertTrue(result.getAssignReason().contains("专长匹配+50"));
        assertTrue(result.getAssignReason().contains("负载均衡+10"));
        assertTrue(result.getAssignReason().contains("区域就近+20"));
        assertTrue(result.getAssignReason().contains("紧急加权+5"));
        verify(orderProgressService).recordAssignment(eq(100L), eq(7L), anyString(),
                eq("assignment:1"));
        verify(searchSyncService).syncOrderAfterCommit(100L);
    }

    @Test
    void autoAssignShouldRejectWhenEveryCandidateHasConflict() {
        LocalDateTime appointment = LocalDateTime.of(2026, 12, 20, 14, 0);
        RepairOrder order = order(101L, "SUBMITTED", null, 5L, "MEDIUM", appointment);
        WorkerSchedule schedule = schedule(12L, 7L, appointment.toLocalDate(), "AFTERNOON",
                "1栋", "FREE", 4, 0);

        when(repairOrderRepository.findById(101L)).thenReturn(Optional.of(order));
        when(dispatchWeightService.current()).thenReturn(defaultWeights());
        when(workerScheduleRepository.findByWorkDate(appointment.toLocalDate()))
                .thenReturn(List.of(schedule));
        when(workerSpecialtyRepository.findWorkerIdByCategoryId(5L)).thenReturn(List.of(7L));
        when(repairOrderRepository.findWorkerConflicts(eq(7L), any(), any(), anyList()))
                .thenReturn(List.of(order(999L, "ASSIGNED", 7L, 5L, "MEDIUM",
                        appointment.minusMinutes(30))));

        AuthException error = assertThrows(AuthException.class, () -> service().autoAssign(101L));

        assertEquals(ErrorCode.ORDER_STATE_INVALID, error.getErrorCode());
        verify(repairOrderRepository, never()).claimOrder(any(), any(), any(), anyString());
        verify(assignmentRepository, never()).save(any(Assignment.class));
    }

    @Test
    void manualAssignShouldForceSpecialtyMismatchAndRecordAudit() {
        LocalDateTime appointment = LocalDateTime.of(2026, 12, 20, 14, 0);
        RepairOrder order = order(102L, "SUBMITTED", null, 5L, "LOW", appointment);
        User worker = worker(9L);
        WorkerSchedule schedule = schedule(20L, 9L, appointment.toLocalDate(), "AFTERNOON",
                null, "FREE", 4, 0);

        when(repairOrderRepository.findByIdForUpdate(102L)).thenReturn(Optional.of(order));
        when(userRepository.findByIdAndIsDeleted(9L, 0)).thenReturn(Optional.of(worker));
        when(workerScheduleRepository.findByWorkerIdAndWorkDateAndTimeSlot(
                9L, appointment.toLocalDate(), "AFTERNOON")).thenReturn(Optional.of(schedule));
        when(repairOrderRepository.findWorkerConflictsExcludingOrder(
                eq(9L), any(), any(), anyList(), eq(102L))).thenReturn(List.of());
        when(workerSpecialtyRepository.findByWorkerId(9L)).thenReturn(List.of());
        when(repairOrderRepository.claimOrder(eq(102L), eq(9L), any(), anyString())).thenReturn(1);
        when(workerScheduleRepository.incrementCurOrders(20L)).thenReturn(1);
        when(assignmentRepository.save(any(Assignment.class))).thenAnswer(invocation -> {
            Assignment assignment = invocation.getArgument(0);
            assignment.setId(2L);
            return assignment;
        });

        Assignment result = service().manualAssign(102L, 9L, "现场协调");

        assertEquals(9L, result.getWorkerId());
        assertTrue(result.getAssignReason().contains("人工指定: 现场协调"));
        assertTrue(result.getAssignReason().contains("专长不匹配，管理员强制指派"));
        verify(orderProgressService).recordAssignment(eq(102L), eq(9L), anyString(),
                eq("assignment:2"));
        verify(searchSyncService).syncOrderAfterCommit(102L);
    }

    @Test
    void rescheduleShouldKeepWorkerAndMigrateScheduleLoad() {
        AuthContext.set(new LoginPrincipal(1L, "admin", "sid-admin",
                Set.of("ADMIN"), Set.of("dispatch:reschedule")));
        LocalDateTime oldTime = LocalDateTime.now().plusDays(1).withHour(9).withMinute(0);
        LocalDateTime newTime = LocalDateTime.now().plusDays(2).withHour(14).withMinute(0);
        RepairOrder order = order(103L, "ASSIGNED", 7L, 5L, "HIGH", oldTime);
        order.setStudentId(8L);
        order.setVersion(2);
        WorkerSchedule oldSchedule = schedule(21L, 7L, oldTime.toLocalDate(), "MORNING",
                "1栋", "FREE", 4, 1);
        WorkerSchedule newSchedule = schedule(22L, 7L, newTime.toLocalDate(), "AFTERNOON",
                "1栋", "FREE", 4, 1);

        when(repairOrderRepository.findByIdForUpdate(103L)).thenReturn(Optional.of(order));
        when(repairOrderRepository.findWorkerConflictsExcludingOrder(
                eq(7L), any(), any(), anyList(), eq(103L))).thenReturn(List.of());
        when(workerScheduleRepository.findByWorkerIdAndWorkDateAndTimeSlot(
                7L, newTime.toLocalDate(), "AFTERNOON")).thenReturn(Optional.of(newSchedule));
        when(workerScheduleRepository.findByWorkerIdAndWorkDateAndTimeSlot(
                7L, oldTime.toLocalDate(), "MORNING")).thenReturn(Optional.of(oldSchedule));
        when(workerScheduleRepository.decrementCurOrders(21L)).thenReturn(1);
        when(workerScheduleRepository.incrementCurOrders(22L)).thenReturn(1);
        when(repairOrderRepository.save(order)).thenReturn(order);
        when(repairOrderRepository.findById(103L)).thenReturn(Optional.of(order));

        RepairOrder result = service().reschedule(103L, newTime);

        assertEquals(newTime, result.getAppointmentTime());
        assertEquals("ASSIGNED", result.getStatus());
        assertEquals(7L, result.getWorkerId());
        assertEquals(3, result.getVersion());
        verify(workerScheduleRepository).decrementCurOrders(21L);
        verify(workerScheduleRepository).incrementCurOrders(22L);
        verify(orderProgressService).recordReschedule(eq(103L), eq("ASSIGNED"), eq("ASSIGNED"),
                anyString(), anyString());
        verify(dispatchWeightService, never()).current();
    }

    @Test
    void rescheduleWithoutWorkerShouldReturnToPoolThenAutoAssignAgain() {
        AuthContext.set(new LoginPrincipal(8L, "student", "sid-student",
                Set.of("STUDENT"), Set.of("dispatch:reschedule")));
        LocalDateTime oldTime = LocalDateTime.now().plusDays(1).withHour(9).withMinute(0);
        LocalDateTime newTime = LocalDateTime.now().plusDays(2).withHour(14).withMinute(0);
        RepairOrder order = order(104L, "SUBMITTED", null, 5L, "MEDIUM", oldTime);
        order.setStudentId(8L);
        order.setVersion(1);
        WorkerSchedule newSchedule = schedule(30L, 7L, newTime.toLocalDate(), "AFTERNOON",
                "1栋", "FREE", 4, 0);

        when(repairOrderRepository.findByIdForUpdate(104L)).thenReturn(Optional.of(order));
        when(repairOrderRepository.save(order)).thenReturn(order);

        // 改约完成后立即走一次自动派单：命中师傅 7，模拟原子 SQL 同时更新了数据库里的工单
        when(repairOrderRepository.findById(104L)).thenReturn(Optional.of(order));
        when(dispatchWeightService.current()).thenReturn(defaultWeights());
        when(workerScheduleRepository.findByWorkDate(newTime.toLocalDate()))
                .thenReturn(List.of(newSchedule));
        when(workerSpecialtyRepository.findWorkerIdByCategoryId(5L)).thenReturn(List.of(7L));
        when(repairOrderRepository.findWorkerConflicts(eq(7L), any(), any(), anyList()))
                .thenReturn(List.of());
        when(repairOrderRepository.claimOrder(eq(104L), eq(7L), any(), anyString()))
                .thenAnswer(invocation -> {
                    order.setWorkerId(7L);
                    order.setStatus("ASSIGNED");
                    return 1;
                });
        when(assignmentRepository.save(any(Assignment.class))).thenAnswer(invocation -> {
            Assignment assignment = invocation.getArgument(0);
            assignment.setId(3L);
            return assignment;
        });
        when(workerScheduleRepository.incrementCurOrders(30L)).thenReturn(1);

        RepairOrder result = service().reschedule(104L, newTime);

        assertEquals(newTime, result.getAppointmentTime());
        assertEquals("ASSIGNED", result.getStatus());
        assertEquals(7L, result.getWorkerId());
        verify(orderProgressService).recordReschedule(eq(104L), eq("SUBMITTED"), eq("SUBMITTED"),
                anyString(), anyString());
        verify(dispatchWeightService).current();
        verify(orderProgressService).recordAssignment(eq(104L), eq(7L), anyString(),
                eq("assignment:3"));
    }

    @Test
    void rescheduleShouldRejectClosedOrder() {
        AuthContext.set(new LoginPrincipal(1L, "admin", "sid-admin",
                Set.of("ADMIN"), Set.of("dispatch:reschedule")));
        RepairOrder order = order(105L, "COMPLETED", 7L, 5L, "LOW",
                LocalDateTime.now().plusDays(1));

        when(repairOrderRepository.findByIdForUpdate(105L)).thenReturn(Optional.of(order));

        AuthException error = assertThrows(AuthException.class,
                () -> service().reschedule(105L, LocalDateTime.now().plusDays(2)));

        assertEquals(ErrorCode.ORDER_STATE_INVALID, error.getErrorCode());
        verify(repairOrderRepository, never()).save(any(RepairOrder.class));
        verify(orderProgressService, never()).recordReschedule(any(), anyString(), anyString(),
                anyString(), anyString());
    }

    private DispatchServiceImpl service() {
        return new DispatchServiceImpl(repairOrderRepository, workerScheduleRepository,
                workerSpecialtyRepository, assignmentRepository, userRepository,
                orderProgressService, searchSyncService, dispatchWeightService);
    }

    private DispatchWeights defaultWeights() {
        return new DispatchWeights(decimal("0.4"), decimal("0.3"), decimal("0.2"), decimal("0.1"));
    }

    private BigDecimal decimal(String value) {
        return new BigDecimal(value);
    }

    private RepairOrder order(Long id, String status, Long workerId, Long categoryId,
                              String emergencyLevel, LocalDateTime appointmentTime) {
        RepairOrder order = new RepairOrder();
        order.setId(id);
        order.setOrderNo("RO" + id);
        order.setStatus(status);
        order.setWorkerId(workerId);
        order.setStudentId(8L);
        order.setCategoryId(categoryId);
        order.setEmergencyLevel(emergencyLevel);
        order.setBuilding("1栋");
        order.setAppointmentTime(appointmentTime);
        order.setVersion(1);
        order.setIsDeleted(false);
        return order;
    }

    private WorkerSchedule schedule(Long id, Long workerId, LocalDate workDate, String timeSlot,
                                    String area, String status, int maxOrders, int curOrders) {
        WorkerSchedule schedule = new WorkerSchedule();
        schedule.setId(id);
        schedule.setWorkerId(workerId);
        schedule.setWorkDate(workDate);
        schedule.setTimeSlot(timeSlot);
        schedule.setArea(area);
        schedule.setStatus(status);
        schedule.setMaxOrders(maxOrders);
        schedule.setCurOrders(curOrders);
        return schedule;
    }

    private User worker(Long id) {
        User worker = new User();
        worker.setId(id);
        worker.setUsername("worker" + id);
        worker.setRealName("师傅" + id);
        worker.setRole("WORKER");
        worker.setStatus("ACTIVE");
        worker.setIsDeleted(0);
        return worker;
    }
}
