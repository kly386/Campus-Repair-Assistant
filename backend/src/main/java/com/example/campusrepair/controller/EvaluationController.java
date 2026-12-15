package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.EvaluationRequest;
import com.example.campusrepair.entity.KnowledgeBase;
import com.example.campusrepair.entity.OrderEvaluation;
import com.example.campusrepair.entity.RepairOrder;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.EvaluationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 服务评价接口。 */
@com.example.campusrepair.security.DecryptRequestBody
@RestController
@RequestMapping("/api/evaluations")
@RequiredArgsConstructor
public class EvaluationController {

    private final EvaluationService evaluationService;

    /** 学生评价已完成工单，一单一评。 */
    @PostMapping
    @RequirePermission("order:evaluate")
    public ApiResponse<OrderEvaluation> submit(@Valid @RequestBody EvaluationRequest request) {
        return ApiResponse.success("评价已提交", evaluationService.submit(request));
    }

    /** 查询某工单评价；未评价时 data 为 null。 */
    @GetMapping("/order/{orderId}")
    @RequirePermission("order:read")
    public ApiResponse<OrderEvaluation> findByOrder(@PathVariable Long orderId) {
        return ApiResponse.success(evaluationService.findByOrder(orderId));
    }

    /** 我的评价记录。 */
    @GetMapping("/my")
    @RequirePermission("order:read")
    public ApiResponse<List<OrderEvaluation>> myEvaluations() {
        return ApiResponse.success(evaluationService.myEvaluations());
    }

    /** 待评价工单：已完成且当前学生尚未评价。 */
    @GetMapping("/pending")
    @RequirePermission("order:read")
    public ApiResponse<List<RepairOrder>> pendingOrders() {
        return ApiResponse.success(evaluationService.pendingOrders());
    }

    /** 我的知识贡献：评价达标后回流生成的知识候选及其审核状态。 */
    @GetMapping("/candidates")
    @RequirePermission("order:read")
    public ApiResponse<List<KnowledgeBase>> myKnowledgeCandidates() {
        return ApiResponse.success(evaluationService.myKnowledgeCandidates());
    }
}
