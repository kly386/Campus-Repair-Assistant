package com.example.campusrepair.controller;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.OrderStatusTransitionRequest;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.entity.WorkerSchedule;
import com.example.campusrepair.enums.OrderStatus;
import com.example.campusrepair.repository.RepairOrderRepository;
import com.example.campusrepair.repository.WorkerScheduleRepository;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.OrderProgressService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 师傅端接单工作台。
 *
 * <p>状态流转统一委托给 OrderProgressService，严格执行
 * ASSIGNED → ON_THE_WAY → PROCESSING → PENDING_ACCEPT，学生验收后才能 COMPLETED。</p>
 */
@RestController
@RequestMapping("/api/worker/my")
@RequiredArgsConstructor
public class WorkerWorkbenchController {

    private final RepairOrderRepository repairOrderRepository;
    private final WorkerScheduleRepository workerScheduleRepository;
    private final OrderProgressService orderProgressService;

    @GetMapping("/orders")
    @RequirePermission("order:read")
    public List<RepairOrder> myOrders() {
        Long workerId = requireWorkerId();
        List<RepairOrder> orders = repairOrderRepository.findByWorkerId(workerId).stream()
                .filter(order -> !Boolean.TRUE.equals(order.getIsDeleted()))
                .filter(order -> !OrderStatus.CANCELLED.name().equals(order.getStatus()))
                .toList();
        return orders.stream().sorted((a, b) -> {
            int rankA = activeRank(a.getStatus());
            int rankB = activeRank(b.getStatus());
            if (rankA != rankB) {
                return Integer.compare(rankA, rankB);
            }
            if (a.getAppointmentTime() == null || b.getAppointmentTime() == null) {
                return 0;
            }
            return a.getAppointmentTime().compareTo(b.getAppointmentTime());
        }).toList();
    }

    /** 接单并出发：ASSIGNED → ON_THE_WAY。 */
    @PostMapping("/orders/{id}/accept")
    @RequirePermission("order:progress")
    public RepairOrder accept(@PathVariable Long id, @RequestBody(required = false) WorkerActionRequest body) {
        return transition(id, OrderStatus.ON_THE_WAY, null, body);
    }

    /** 兼容旧前端：出发上门与接单语义一致。 */
    @PostMapping("/orders/{id}/depart")
    @RequirePermission("order:progress")
    public RepairOrder depart(@PathVariable Long id, @RequestBody(required = false) WorkerActionRequest body) {
        return transition(id, OrderStatus.ON_THE_WAY, null, body);
    }

    /** 开始维修：ON_THE_WAY → PROCESSING。 */
    @PostMapping("/orders/{id}/start")
    @RequirePermission("order:progress")
    public RepairOrder start(@PathVariable Long id, @RequestBody(required = false) WorkerActionRequest body) {
        return transition(id, OrderStatus.PROCESSING, null, body);
    }

    /** 完成维修：PROCESSING → PENDING_ACCEPT，等待学生验收。 */
    @PostMapping("/orders/{id}/complete")
    @RequirePermission("order:progress")
    public RepairOrder complete(@PathVariable Long id, @Valid @RequestBody WorkerCompleteRequest body) {
        WorkerActionRequest action = new WorkerActionRequest();
        action.setExpectedVersion(body.getExpectedVersion());
        return transition(id, OrderStatus.PENDING_ACCEPT, body.getResult(), action);
    }

    @GetMapping("/schedule")
    @RequirePermission("order:read")
    public List<WorkerSchedule> mySchedule() {
        return workerScheduleRepository.findByWorkerIdAndWorkDateBetween(
                requireWorkerId(), LocalDate.now(), LocalDate.now().plusDays(7));
    }

    private RepairOrder transition(Long id, OrderStatus target, String result, WorkerActionRequest body) {
        if (body == null || body.getExpectedVersion() == null) {
            throw new IllegalArgumentException("expectedVersion 不能为空");
        }
        OrderStatusTransitionRequest request = new OrderStatusTransitionRequest();
        request.setTargetStatus(target.name());
        request.setIdempotencyKey(UUID.randomUUID().toString().replace("-", ""));
        request.setExpectedVersion(body.getExpectedVersion());
        request.setResult(result);
        return orderProgressService.transition(id, request);
    }

    private Long requireWorkerId() {
        Long userId = AuthContext.userId();
        if (userId == null) {
            throw new IllegalArgumentException("未登录或会话已失效");
        }
        return userId;
    }

    private int activeRank(String status) {
        return switch (status == null ? "" : status) {
            case "PROCESSING", "ON_THE_WAY" -> 0;
            case "PENDING_ACCEPT" -> 1;
            case "ASSIGNED" -> 2;
            default -> 3;
        };
    }

    @Data
    public static class WorkerActionRequest {
        @NotNull(message = "工单版本号不能为空")
        private Integer expectedVersion;
    }

    @Data
    public static class WorkerCompleteRequest {
        @NotBlank(message = "维修结论不能为空")
        @Size(max = 500, message = "维修结论不能超过500个字符")
        private String result;
        @NotNull(message = "工单版本号不能为空")
        private Integer expectedVersion;
    }
}