package com.example.campusrepair.dto;

import com.example.campusrepair.entity.OperationLog;
import lombok.Data;

import java.time.LocalDateTime;

/** 操作日志列表项。请求参数、UA 等大字段只在详情接口返回。 */
@Data
public class OperationLogSummaryView {

    private Long id;
    private String traceId;
    private Long userId;
    private String username;
    private String apiCode;
    private String apiPath;
    private String httpMethod;
    private String action;
    private String resourceType;
    private String resourceId;
    private String pagePath;
    private String ip;
    private Long durationMs;
    private Boolean success;
    private Integer httpStatus;
    private String errorCode;
    private String errorMessage;
    private LocalDateTime gmtCreate;

    public static OperationLogSummaryView from(OperationLog log) {
        OperationLogSummaryView view = new OperationLogSummaryView();
        view.id = log.getId();
        view.traceId = log.getTraceId();
        view.userId = log.getUserId();
        view.username = log.getUsername();
        view.apiCode = log.getApiCode();
        view.apiPath = log.getApiPath();
        view.httpMethod = log.getHttpMethod();
        view.action = log.getAction();
        view.resourceType = log.getResourceType();
        view.resourceId = log.getResourceId();
        view.pagePath = log.getPagePath();
        view.ip = log.getIp();
        view.durationMs = log.getDurationMs();
        view.success = log.getSuccess();
        view.httpStatus = log.getHttpStatus();
        view.errorCode = log.getErrorCode();
        view.errorMessage = log.getErrorMessage();
        view.gmtCreate = log.getGmtCreate();
        return view;
    }
}
