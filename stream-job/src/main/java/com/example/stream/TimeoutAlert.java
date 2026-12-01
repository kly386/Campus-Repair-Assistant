package com.example.stream;

import java.io.Serializable;

/** 超时预警（写 stream_timeout_alert）。 */
public class TimeoutAlert implements Serializable {

    private static final long serialVersionUID = 1L;

    public Long orderId;
    public String building;
    public String status;
    public long stuckMinutes;
    public long alertTime;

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
