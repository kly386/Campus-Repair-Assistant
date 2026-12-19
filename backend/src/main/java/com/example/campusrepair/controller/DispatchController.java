package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ManualAssignRequest;
import com.example.campusrepair.entity.Assignment;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.DispatchService;
import com.example.campusrepair.service.DispatchWeightService;
import com.example.campusrepair.service.DispatchWeightService.DispatchWeights;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * 调度 Agent REST 接口
 *
 * @Description 自动派单、批量派单、人工派单、改约、派单审计与评分权重查询
 * @Author 开璐瑶
 * @Date 2026-11-17
 * @Version 1.0
 */
@RestController
@RequestMapping("/api/dispatch")
@RequiredArgsConstructor
public class DispatchController {

    private final DispatchService dispatchService;
    private final DispatchWeightService dispatchWeightService;

    /** 当前生效的评分权重（来自 system_config，便于答辩现场核对） */
    @GetMapping("/weights")
    @RequirePermission("dispatch:read")
    public DispatchWeights weights() {
        return dispatchWeightService.current();
    }

    /** 单张工单自动派单 */
    @PostMapping("/orders/{orderId}/auto")
    @RequirePermission("dispatch:auto")
    public Assignment autoAssign(@PathVariable Long orderId) {
        return dispatchService.autoAssign(orderId);
    }

    /** 全部待派工单批量自动派单 */
    @PostMapping("/batch")
    @RequirePermission("dispatch:auto")
    public List<DispatchService.BatchResult> batchAssign() {
        return dispatchService.batchAutoAssign();
    }

    /** 人工干预派单：管理员直接指定师傅（仍做排班/冲突校验） */
    @PostMapping("/orders/{orderId}/assign")
    @RequirePermission("dispatch:assign")
    public Assignment manualAssign(@PathVariable Long orderId,
                                   @Valid @RequestBody ManualAssignRequest body) {
        return dispatchService.manualAssign(orderId, body.getWorkerId(), body.getReason());
    }

    /** 人工派单候选：目标时段可用/不可用的师傅列表 */
    @GetMapping("/orders/{orderId}/candidates")
    @RequirePermission("dispatch:assign")
    public List<DispatchService.ManualCandidate> manualCandidates(@PathVariable Long orderId) {
        return dispatchService.manualCandidates(orderId);
    }

    /** 改约（学生/师傅/管理员），带师傅时段冲突检测与重新派单 */
    @PutMapping("/orders/{orderId}/reschedule")
    @RequirePermission("dispatch:reschedule")
    public RepairOrder reschedule(@PathVariable Long orderId, @RequestBody Map<String, String> body) {
        String raw = body == null ? null : body.get("appointmentTime");
        if (!StringUtils.hasText(raw)) {
            throw AuthException.badRequest("appointmentTime 不能为空");
        }
        LocalDateTime newTime;
        try {
            newTime = LocalDateTime.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw AuthException.badRequest("预约时间格式不正确，应为 yyyy-MM-ddTHH:mm:ss");
        }
        return dispatchService.reschedule(orderId, newTime);
    }

    /** 工单派单决策审计 */
    @GetMapping("/orders/{orderId}/assignments")
    @RequirePermission("dispatch:read")
    public List<Assignment> assignments(@PathVariable Long orderId) {
        return dispatchService.findAssignments(orderId);
    }

    /**
     * 手动触发一次"超时未接单改派"扫描（演示/联调用，和定时任务调用的是同一个 Service 方法）。
     * 例：POST /api/dispatch/timeout/reassign/run?timeoutMinutes=30
     */
    @PostMapping("/timeout/reassign/run")
    @RequirePermission("dispatch:auto")
    public Map<String, Object> runTimeoutReassign(
            @RequestParam(defaultValue = "30") int timeoutMinutes) {
        int reassigned = dispatchService.reassignTimedOutOrders(timeoutMinutes);
        return Map.of("timeoutMinutes", timeoutMinutes, "reassigned", reassigned);
    }
}
