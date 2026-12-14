package com.example.campusrepair.ai;

import com.example.campusrepair.dto.ScheduleRequest;
import com.example.campusrepair.dto.ScheduleView;
import com.example.campusrepair.entity.User;
import com.example.campusrepair.entity.WorkerSchedule;
import com.example.campusrepair.repository.UserRepository;
import com.example.campusrepair.repository.WorkerScheduleRepository;
import com.example.campusrepair.repository.WorkerSpecialtyRepository;
import com.example.campusrepair.service.impl.ScheduleServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AI 测试：排班管理服务的合法性校验、重复排班、删除保护和筛选。 */
@ExtendWith(MockitoExtension.class)
class ScheduleServiceAiTest {

    @Mock
    private WorkerScheduleRepository scheduleRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private WorkerSpecialtyRepository specialtyRepository;

    private ScheduleServiceImpl service() {
        return new ScheduleServiceImpl(scheduleRepository, userRepository, specialtyRepository);
    }

    @Test
    void createShouldUppercaseSlotAndStatusAndReturnView() {
        LocalDate date = LocalDate.of(2026, 12, 20);
        ScheduleRequest request = request(1L, date, "morning", "free", 3);
        User worker = worker(1L, "张师傅", "WORKER");
        when(userRepository.findById(1L)).thenReturn(Optional.of(worker));
        when(scheduleRepository.findByWorkerIdAndWorkDateAndTimeSlot(1L, date, "MORNING"))
                .thenReturn(Optional.empty());
        WorkerSchedule saved = new WorkerSchedule();
        saved.setId(100L);
        saved.setWorkerId(1L);
        saved.setWorkDate(date);
        saved.setTimeSlot("MORNING");
        saved.setStatus("FREE");
        saved.setMaxOrders(3);
        saved.setCurOrders(0);
        when(scheduleRepository.save(any(WorkerSchedule.class))).thenReturn(saved);
        when(scheduleRepository.findById(100L)).thenReturn(Optional.of(saved));
        when(userRepository.findAll()).thenReturn(List.of(worker));
        when(specialtyRepository.findAll()).thenReturn(List.of());

        ScheduleView view = service().create(request);

        assertEquals(100L, view.getId());
        assertEquals("MORNING", view.getTimeSlot());
        assertEquals("FREE", view.getStatus());
        assertEquals("张师傅", view.getWorkerName());
    }

    @Test
    void createShouldRejectDuplicateSlot() {
        LocalDate date = LocalDate.of(2026, 12, 20);
        when(userRepository.findById(1L)).thenReturn(Optional.of(worker(1L, "张师傅", "WORKER")));
        when(scheduleRepository.findByWorkerIdAndWorkDateAndTimeSlot(1L, date, "MORNING"))
                .thenReturn(Optional.of(new WorkerSchedule()));

        assertThrows(IllegalArgumentException.class,
                () -> service().create(request(1L, date, "MORNING", "FREE", 2)));
    }

    @Test
    void createShouldRejectNonWorkerAccount() {
        LocalDate date = LocalDate.of(2026, 12, 20);
        when(userRepository.findById(8L)).thenReturn(Optional.of(worker(8L, "学生", "STUDENT")));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service().create(request(8L, date, "MORNING", "FREE", 2)));
        assertEquals("所选账号不是维修师傅", error.getMessage());
    }

    @Test
    void createShouldRejectInvalidTimeSlot() {
        ScheduleRequest request = request(1L, LocalDate.of(2026, 12, 20), "NIGHT", "FREE", 2);

        assertThrows(IllegalArgumentException.class, () -> service().create(request));
    }

    @Test
    void deleteShouldRejectScheduleWithOrders() {
        WorkerSchedule schedule = new WorkerSchedule();
        schedule.setId(5L);
        schedule.setCurOrders(2);
        when(scheduleRepository.findById(5L)).thenReturn(Optional.of(schedule));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service().delete(5L));
        assertEquals("该排班已接 2 单，不能删除；请先改约或调整负载", error.getMessage());
    }

    @Test
    void deleteShouldRemoveScheduleWhenNoOrders() {
        WorkerSchedule schedule = new WorkerSchedule();
        schedule.setId(6L);
        schedule.setCurOrders(0);
        when(scheduleRepository.findById(6L)).thenReturn(Optional.of(schedule));

        service().delete(6L);

        verify(scheduleRepository).delete(schedule);
    }

    @Test
    void listShouldFilterByStatus() {
        WorkerSchedule free = schedule(1L, LocalDate.of(2026, 12, 20), "MORNING", "FREE");
        WorkerSchedule rest = schedule(2L, LocalDate.of(2026, 12, 20), "AFTERNOON", "REST");
        when(scheduleRepository.findAll()).thenReturn(List.of(rest, free));
        when(userRepository.findAll()).thenReturn(List.of(worker(1L, "张师傅", "WORKER")));
        when(specialtyRepository.findAll()).thenReturn(List.of());

        List<ScheduleView> result = service().list(null, null, null, "free");

        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).getId());
    }

    private ScheduleRequest request(Long workerId, LocalDate date, String slot, String status, int maxOrders) {
        ScheduleRequest request = new ScheduleRequest();
        request.setWorkerId(workerId);
        request.setWorkDate(date);
        request.setTimeSlot(slot);
        request.setStatus(status);
        request.setMaxOrders(maxOrders);
        request.setCurOrders(0);
        return request;
    }

    private User worker(Long id, String name, String role) {
        User user = new User();
        user.setId(id);
        user.setRealName(name);
        user.setRole(role);
        user.setIsDeleted(0);
        return user;
    }

    private WorkerSchedule schedule(Long id, LocalDate date, String slot, String status) {
        WorkerSchedule schedule = new WorkerSchedule();
        schedule.setId(id);
        schedule.setWorkerId(1L);
        schedule.setWorkDate(date);
        schedule.setTimeSlot(slot);
        schedule.setStatus(status);
        schedule.setMaxOrders(5);
        schedule.setCurOrders(0);
        return schedule;
    }
}
