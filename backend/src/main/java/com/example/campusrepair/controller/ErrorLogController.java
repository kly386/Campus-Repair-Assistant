package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.ErrorLogDetailView;
import com.example.campusrepair.dto.ErrorLogQuery;
import com.example.campusrepair.dto.ErrorLogStats;
import com.example.campusrepair.dto.ErrorLogSummaryView;
import com.example.campusrepair.dto.PageResult;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.ErrorLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 异常日志查询接口（管理端「异常日志」页）。
 *
 * <p>按用户、IP、时间段、接口、错误码和 traceId 查询，供审计与排障使用；
 * 只有持有 {@code system:error:read} 权限的管理员可访问。</p>
 */
@RestController
@RequestMapping("/api/admin/logs/errors")
@RequiredArgsConstructor
@RequirePermission("system:error:read")
public class ErrorLogController {

    private final ErrorLogService errorLogService;

    @GetMapping
    public ApiResponse<PageResult<ErrorLogSummaryView>> list(@ModelAttribute ErrorLogQuery query) {
        return ApiResponse.success(errorLogService.search(query));
    }

    @GetMapping("/stats")
    public ApiResponse<ErrorLogStats> stats(@ModelAttribute ErrorLogQuery query) {
        return ApiResponse.success(errorLogService.stats(query));
    }

    @GetMapping("/{id}")
    public ApiResponse<ErrorLogDetailView> detail(@PathVariable Long id) {
        ErrorLogDetailView detail = errorLogService.detail(id);
        if (detail == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "错误日志不存在");
        }
        return ApiResponse.success(detail);
    }
}
