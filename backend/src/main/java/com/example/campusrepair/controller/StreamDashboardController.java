package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.StreamDashboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 实时流计算大屏接口
 *
 * @Description 只读 Flink 结果表，登录即可访问（与 DashboardController 一致）。
 *              结果表缺失或流作业未启动时返回 available=false，前端展示空态。
 * @Author 课程作业（Flink 流计算）
 * @Date 2026-11-30
 * @Version 1.0
 */
//提供接口给前端调用
@RestController
@RequestMapping("/api/stream")
@RequiredArgsConstructor
public class StreamDashboardController {

    private final StreamDashboardService streamDashboardService;

    @GetMapping("/overview")
    @RequirePermission("menu:dashboard")
    public ApiResponse<Map<String, Object>> overview() {
        return ApiResponse.success(streamDashboardService.overview());
    }
}
