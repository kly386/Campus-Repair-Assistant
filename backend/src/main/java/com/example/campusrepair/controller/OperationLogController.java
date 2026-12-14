package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.OperationLogDetailView;
import com.example.campusrepair.dto.OperationLogQuery;
import com.example.campusrepair.dto.OperationLogStats;
import com.example.campusrepair.dto.OperationLogSummaryView;
import com.example.campusrepair.dto.PageResult;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.OperationLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 操作日志查询接口（管理端「操作日志」页）。
 *
 * <p>按用户、IP、时间段、接口、资源类型/ID 与页面路径查询，供审计使用；
 * 只有持有 {@code system:operation:read} 权限的管理员可访问。</p>
 */
@RestController
@RequestMapping("/api/admin/logs/operations")
@RequiredArgsConstructor
@RequirePermission("system:operation:read")
public class OperationLogController {

    private final OperationLogService operationLogService;

    @GetMapping
    public ApiResponse<PageResult<OperationLogSummaryView>> list(@ModelAttribute OperationLogQuery query) {
        return ApiResponse.success(operationLogService.search(query));
    }

    @GetMapping("/stats")
    public ApiResponse<OperationLogStats> stats(@ModelAttribute OperationLogQuery query) {
        return ApiResponse.success(operationLogService.stats(query));
    }

    @GetMapping("/{id}")
    public ApiResponse<OperationLogDetailView> detail(@PathVariable Long id) {
        OperationLogDetailView detail = operationLogService.detail(id);
        if (detail == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "操作日志不存在");
        }
        return ApiResponse.success(detail);
    }
}
