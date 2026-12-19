package com.example.campusrepair.dto;

import lombok.Data;

@Data
public class BehaviorEventMessage {

    private String eventId;
    private Long userId;
    private String eventType;
    private String targetType;
    private Long targetId;
    private String page;
    private Integer durationMs;
    private String sessionId;
    private long eventTime;
}
