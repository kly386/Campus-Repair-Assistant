package com.example.campusrepair.service;

import com.example.campusrepair.cache.RedisCacheService;
import com.example.campusrepair.websocket.ScreenStateHolder;
import com.example.campusrepair.websocket.ScreenWebSocketHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Slf4j
@Service
@RequiredArgsConstructor
public class ScreenPushService {

    private final DashboardService dashboardService;
    private final StreamDashboardService streamDashboardService;
    private final ScreenWebSocketHandler screenWebSocketHandler;
    private final ScreenStateHolder screenStateHolder;
    private final RedisCacheService cache;
    private final ObjectMapper objectMapper;

    @Value("${app.screen.ws.enabled:true}")
    private boolean enabled;

    @Scheduled(fixedDelayString = "${app.screen.push-interval-ms:5000}", initialDelay = 3000)
    public void push() {
        // 定时推送：仅在功能开启且有在线大屏时执行
        if (!enabled || !screenWebSocketHandler.hasSessions()) {
            return;
        }
        try {
            // 1) 取数 2) 更新内存快照 3) 写Redis热点快照 4) WebSocket广播
            long now = System.currentTimeMillis();
            String dashboard = objectMapper.writeValueAsString(dashboardService.overview());
            String stream = objectMapper.writeValueAsString(streamDashboardService.overview());
            screenStateHolder.update(dashboard, stream, now);
            cache.set("screen:dashboard:latest", dashboard, Duration.ofSeconds(30));
            cache.set("screen:stream:latest", stream, Duration.ofSeconds(10));
            screenWebSocketHandler.broadcast(screenStateHolder.snapshot());
        } catch (Exception e) {
            log.warn("[SCREEN] 推送失败，前端将显示数据延迟: {}", e.getMessage());
        }
    }
}
