package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.EvaluationRequest;
import com.example.campusrepair.entity.OrderEvaluation;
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
}
