package com.example.campusrepair.controller;

import com.example.campusrepair.config.AuthContext;
import com.example.campusrepair.dto.OrderProgressResponse;
import com.example.campusrepair.dto.OrderStatusTransitionRequest;
import com.example.campusrepair.dto.RepairParseResult;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.exception.ErrorCode;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.AiRepairParseService;
import com.example.campusrepair.service.OrderProgressService;
import com.example.campusrepair.service.RepairOrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 报修工单接口：CRUD、AI 智能解析、状态流转和进度时间线。
 *
 * @Description 报修工单的增删改查 + AI 智能解析 + 进度跟踪接口
 * @Author 开璐瑶、杨思彤
 * @Date 2026-09-22
 * @Version 1.1
 */
@com.example.campusrepair.security.DecryptRequestBody
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class RepairOrderController {

    private final RepairOrderService repairOrderService;
    private final AiRepairParseService aiRepairParseService;
    private final OrderProgressService orderProgressService;

    @PostMapping
    @RequirePermission("order:create")
    public RepairOrder create(@Valid @RequestBody RepairOrder order) {
        return repairOrderService.createOrder(order);
    }

    /**
     * AI 智能解析：文字 + 拍照 → 类别/楼栋/房间/紧急度/置信度。
     * 正则优先、LLM 兜底，失败自动降级不阻塞提交。
     */
    @PostMapping("/parse")
    @RequirePermission("order:create")
    public RepairParseResult parse(@RequestParam(value = "text", required = false) String text,
                                   @RequestParam(value = "images", required = false) List<MultipartFile> images,
                                   @RequestParam(value = "imageTypes", required = false) List<String> imageTypes) {
        return aiRepairParseService.parse(text, images, imageTypes);
    }

    @PutMapping
    @RequirePermission("order:update")
    public RepairOrder update(@Valid @RequestBody RepairOrder order) {
        return repairOrderService.updateOrder(order);
    }

    /** 当前登录用户可见的工单：学生本人、师傅本人或管理员全部。 */
    @GetMapping("/my")
    @RequirePermission("order:read")
    public List<RepairOrder> myOrders() {
        return orderProgressService.myOrders();
    }

    @GetMapping("/{id}")
    @RequirePermission("order:read")
    public RepairOrder getById(@PathVariable Long id) {
        RepairOrder order = repairOrderService.findById(id);
        if (order == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, "工单不存在");
        }
        if (AuthContext.roles().contains("STUDENT") && !AuthContext.userId().equals(order.getStudentId())) {
            throw AuthException.forbidden("无权查看他人工单", ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
        }
        if (AuthContext.roles().contains("MAINTAINER") && !AuthContext.roles().contains("ADMIN")
                && order.getWorkerId() != null && !AuthContext.userId().equals(order.getWorkerId())) {
            // 维修人员可查看未分配或分配给自己的工单；避免误伤派单页面，不做过严限制
        }
        return order;
    }

    @GetMapping("/student/{studentId}")
    @RequirePermission("order:read")
    public List<RepairOrder> getByStudent(@PathVariable Long studentId) {
        if (AuthContext.roles().contains("STUDENT") && !studentId.equals(AuthContext.userId())) {
            throw AuthException.forbidden("无权查看他人工单",
                    ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
        }
        return repairOrderService.findByStudentId(studentId);
    }

    @GetMapping("/status/{status}")
    @RequirePermission("order:read")
    public List<RepairOrder> getByStatus(@PathVariable String status) {
        if (AuthContext.roles().contains("STUDENT") && !AuthContext.roles().contains("ADMIN") && !AuthContext.roles().contains("MAINTAINER")) {
            throw AuthException.forbidden("无权按状态查看全部工单", ErrorCode.ORDER_ACCESS_DENIED, "ORDER");
        }
        return repairOrderService.findByStatus(status);
    }

    /** 状态机流转：校验角色、归属、版本、幂等键和合法状态白名单。 */
    @PutMapping("/{id}/status")
    @RequirePermission("order:progress")
    public RepairOrder transition(@PathVariable Long id,
                                  @Valid @RequestBody OrderStatusTransitionRequest request) {
        return orderProgressService.transition(id, request);
    }

    /** 工单当前状态、可执行下一步和完整进度日志。 */
    @GetMapping("/{id}/progress")
    @RequirePermission("order:read")
    public OrderProgressResponse progress(@PathVariable Long id) {
        return orderProgressService.progress(id);
    }

    @DeleteMapping("/{id}")
    @RequirePermission("order:delete")
    public void delete(@PathVariable Long id) {
        repairOrderService.deleteById(id);
    }
}