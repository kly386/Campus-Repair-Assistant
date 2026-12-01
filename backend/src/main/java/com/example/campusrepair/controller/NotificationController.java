package com.example.campusrepair.controller;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.NotificationSummary;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.OrderProgressService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 当前用户站内通知接口。 */
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final OrderProgressService orderProgressService;

    @GetMapping
    @RequirePermission("order:read")
    public ApiResponse<NotificationSummary> list() {
        return ApiResponse.success(orderProgressService.myNotifications());
    }

    @PutMapping("/{id}/read")
    @RequirePermission("order:read")
    public ApiResponse<Notification> markRead(@PathVariable Long id) {
        return ApiResponse.success(orderProgressService.markRead(id));
    }

    /** 一键将当前用户全部未读通知标记为已读。 */
    @PutMapping("/read-all")
    @RequirePermission("order:read")
    public ApiResponse<Integer> markAllRead() {
        return ApiResponse.success("已全部标记为已读", orderProgressService.markAllRead());
    }
}