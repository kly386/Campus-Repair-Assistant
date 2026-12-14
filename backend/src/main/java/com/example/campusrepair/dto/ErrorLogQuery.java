package com.example.campusrepair.dto;

import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

/** 错误日志查询条件。page/size 有默认值，直接由 Spring MVC 绑定 query 参数。 */
@Data
public class ErrorLogQuery {

    /** 模糊匹配 traceId / 异常类 / 提示 / 接口 / 账号。 */
    private String keyword;

    private String errorCode;

    private String source;

    private Long userId;

    private String ip;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime start;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime end;

    private int page = 1;

    private int size = 20;
}
