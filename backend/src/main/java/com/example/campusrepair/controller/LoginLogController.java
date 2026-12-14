package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.LoginLogQuery;
import com.example.campusrepair.dto.LoginLogStats;
import com.example.campusrepair.dto.LoginLogView;
import com.example.campusrepair.dto.PageResult;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.LoginLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登录日志查询接口（管理端「登录日志」页）。
 *
 * <p>按账号、IP、登录方式、时间段与成功/失败查询，用于审计和攻击识别；
 * 只有持有 {@code system:login:read} 权限的管理员可访问。</p>
 */
@RestController
@RequestMapping("/api/admin/logs/logins")
@RequiredArgsConstructor
@RequirePermission("system:login:read")
public class LoginLogController {

    private final LoginLogService loginLogService;

    @GetMapping
    public ApiResponse<PageResult<LoginLogView>> list(@ModelAttribute LoginLogQuery query) {
        return ApiResponse.success(loginLogService.search(query));
    }

    @GetMapping("/stats")
    public ApiResponse<LoginLogStats> stats(@ModelAttribute LoginLogQuery query) {
        return ApiResponse.success(loginLogService.stats(query));
    }
}
