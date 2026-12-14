package com.example.campusrepair.dto;

import com.example.campusrepair.entity.ErrorLog;
import lombok.Data;

import java.time.LocalDateTime;

/** 错误日志列表项。列表不返回堆栈等大字段，详情接口再按需加载。 */
@Data
public class ErrorLogSummaryView {

    private Long id;
    private String traceId;
    private String errorCode;
    private String errorType;
    private String message;
    private String requestMethod;
    private String requestUri;
    private Long userId;
    private String username;
    private String ip;
    private Integer httpStatus;
    private String source;
    private Long durationMs;
    private LocalDateTime gmtCreate;

    public static ErrorLogSummaryView from(ErrorLog log) {
        ErrorLogSummaryView view = new ErrorLogSummaryView();
        view.id = log.getId();
        view.traceId = log.getTraceId();
        view.errorCode = log.getErrorCode();
        view.errorType = log.getErrorType();
        view.message = log.getMessage();
        view.requestMethod = log.getRequestMethod();
        view.requestUri = log.getRequestUri();
        view.userId = log.getUserId();
        view.username = log.getUsername();
        view.ip = log.getIp();
        view.httpStatus = log.getHttpStatus();
        view.source = log.getSource();
        view.durationMs = log.getDurationMs();
        view.gmtCreate = log.getGmtCreate();
        return view;
    }
}
