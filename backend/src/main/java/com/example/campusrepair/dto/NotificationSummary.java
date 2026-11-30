package com.example.campusrepair.dto;

import com.example.campusrepair.entity.Notification;

import java.util.List;

/** 当前用户通知列表和未读数。 */
public record NotificationSummary(long unreadCount, List<Notification> items) {
}