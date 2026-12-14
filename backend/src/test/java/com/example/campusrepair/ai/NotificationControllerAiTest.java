package com.example.campusrepair.ai;

import com.example.campusrepair.controller.NotificationController;
import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.dto.NotificationSummary;
import com.example.campusrepair.entity.Notification;
import com.example.campusrepair.service.OrderProgressService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** AI 测试：通知消息接口的三个 REST 入口。 */
@ExtendWith(MockitoExtension.class)
class NotificationControllerAiTest {

    @Mock
    private OrderProgressService orderProgressService;

    @Test
    void listShouldReturnCurrentUserNotifications() {
        NotificationSummary summary = new NotificationSummary(2, List.of(new Notification()));
        when(orderProgressService.myNotifications()).thenReturn(summary);
        NotificationController controller = new NotificationController(orderProgressService);

        ApiResponse<NotificationSummary> response = controller.list();

        assertEquals(200, response.getCode());
        assertSame(summary, response.getData());
        assertEquals(2, response.getData().unreadCount());
    }

    @Test
    void markReadShouldDelegateToServiceAndReturnNotification() {
        Notification notification = new Notification();
        notification.setId(5L);
        notification.setIsRead(true);
        when(orderProgressService.markRead(5L)).thenReturn(notification);
        NotificationController controller = new NotificationController(orderProgressService);

        ApiResponse<Notification> response = controller.markRead(5L);

        assertEquals(200, response.getCode());
        assertSame(notification, response.getData());
        verify(orderProgressService).markRead(5L);
    }

    @Test
    void markAllReadShouldReturnUpdatedCountAndMessage() {
        when(orderProgressService.markAllRead()).thenReturn(3);
        NotificationController controller = new NotificationController(orderProgressService);

        ApiResponse<Integer> response = controller.markAllRead();

        assertEquals(200, response.getCode());
        assertEquals("已全部标记为已读", response.getMessage());
        assertEquals(3, response.getData());
    }
}
