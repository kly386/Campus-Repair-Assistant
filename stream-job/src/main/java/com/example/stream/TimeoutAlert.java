package com.example.stream;

import java.io.Serializable;

/** 超时预警（写 stream_timeout_alert）。
 * 预警模板 对应数据库stream_timeout_alert每一行 */
public class TimeoutAlert implements Serializable {

    private static final long serialVersionUID = 1L;

    public Long orderId;       // 哪个工单
    public String building;    // 楼栋
    public String status;      // 卡在什么状态
    public long stuckMinutes;  // 卡了多久
    public long alertTime;     // 预警时间

    public TimeoutAlert() {
    }

    public TimeoutAlert(Long orderId, String building, String status, long stuckMinutes, long alertTime) {
        this.orderId = orderId;
        this.building = building;
        this.status = status;
        this.stuckMinutes = stuckMinutes;
        this.alertTime = alertTime;
    }
}
