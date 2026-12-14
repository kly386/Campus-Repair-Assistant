package com.example.campusrepair.dto;

import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

/** 操作日志查询条件。 */
@Data
public class OperationLogQuery {

    /** 模糊匹配 traceId / 接口码 / 接口路径 / 账号 / 资源ID / 页面路径。 */
    private String keyword;

    private String apiCode;

    private String resourceType;

    private String resourceId;

    private Long userId;

    private String ip;

    private String pagePath;

    /** 只查失败请求。 */
    private Boolean success;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime start;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime end;

    private int page = 1;

    private int size = 20;
}
