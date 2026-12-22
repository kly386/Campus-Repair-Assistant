package com.example.campusrepair.websocket;

import org.springframework.stereotype.Component;

@Component
public class ScreenStateHolder {

    // 内存快照：保存最近一次大屏数据，供新连接立即获取
    private volatile String dashboard = "{}";
    private volatile String stream = "{}";
    private volatile long dashboardAt = 0L;
    private volatile long streamAt = 0L;

    public void update(String dashboard, String stream, long now) {
        if (dashboard != null) {
            this.dashboard = dashboard;
            this.dashboardAt = now;
        }
        if (stream != null) {
            this.stream = stream;
            this.streamAt = now;
        }
    }

    public String snapshot() {
        // 统一快照格式，前端只需处理type=snapshot
        return "{\"type\":\"snapshot\",\"ts\":" + System.currentTimeMillis()
                + ",\"dashboardAt\":" + dashboardAt
                + ",\"streamAt\":" + streamAt
                + ",\"data\":{\"dashboard\":" + dashboard
                + ",\"stream\":" + stream + "}}";
    }
}
