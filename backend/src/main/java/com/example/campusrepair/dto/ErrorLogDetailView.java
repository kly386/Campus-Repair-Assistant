package com.example.campusrepair.dto;

import com.example.campusrepair.entity.ErrorLog;
import lombok.Data;

import java.time.LocalDateTime;

/** 错误日志详情：包含堆栈、查询串、脱敏参数与 UA。 */
@Data
public class ErrorLogDetailView {

    private Long id;
    private String traceId;
    private String errorCode;
    private String errorType;
    private String message;
    private String stackTrace;
    private String requestMethod;
    private String requestUri;
    private String queryString;
    private String requestParams;
    private Long userId;
    private String username;
    private String ip;
    private String userAgent;
    private Integer httpStatus;
    private String source;
    private Long durationMs;
    private LocalDateTime gmtCreate;

    public static ErrorLogDetailView from(ErrorLog log) {
        ErrorLogDetailView view = new ErrorLogDetailView();
        view.id = log.getId();
        view.traceId = log.getTraceId();
        view.errorCode = log.getErrorCode();
        view.errorType = log.getErrorType();
        view.message = log.getMessage();
        view.stackTrace = log.getStackTrace();
        view.requestMethod = log.getRequestMethod();
        view.requestUri = log.getRequestUri();
        view.queryString = log.getQueryString();
        view.requestParams = log.getRequestParams();
        view.userId = log.getUserId();
        view.username = log.getUsername();
        view.ip = log.getIp();
        view.userAgent = log.getUserAgent();
        view.httpStatus = log.getHttpStatus();
        view.source = log.getSource();
        view.durationMs = log.getDurationMs();
        view.gmtCreate = log.getGmtCreate();
        return view;
    }
}
