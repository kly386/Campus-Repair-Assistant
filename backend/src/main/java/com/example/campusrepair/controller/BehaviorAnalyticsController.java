package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.BehaviorOverviewView;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.BehaviorAnalyticsService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 行为分析接口（管理端「行为分析」页）。
 *
 * <p>从旁路埋点 track_event 与画像快照 user_profile 聚合行为趋势、页面/资源热度、
 * 活跃用户和兴趣标签，为推荐与运营提供依据；只有持有
 * {@code system:behavior:read} 权限的管理员可访问。</p>
 */
@RestController
@RequestMapping("/api/admin/analytics/behavior")
@RequiredArgsConstructor
@RequirePermission("system:behavior:read")
public class BehaviorAnalyticsController {

    private final BehaviorAnalyticsService behaviorAnalyticsService;

    @GetMapping("/overview")
    public ApiResponse<BehaviorOverviewView> overview(
            @RequestParam(defaultValue = "7") int days) {
        return ApiResponse.success(behaviorAnalyticsService.overview(days));
    }
}
