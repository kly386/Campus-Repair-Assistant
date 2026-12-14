package com.example.campusrepair.dto;

import com.example.campusrepair.entity.OperationLog;
import lombok.Data;

import java.time.LocalDateTime;

/** 操作日志详情：额外包含请求参数与 UA，便于定位一次具体操作。 */
@Data
public class OperationLogDetailView {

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
    private String requestParams;
    private String ip;
    private String userAgent;
    private Long durationMs;
    private Boolean success;
    private Integer httpStatus;
    private String errorCode;
    private String errorMessage;
    private LocalDateTime gmtCreate;

    public static OperationLogDetailView from(OperationLog log) {
        OperationLogDetailView view = new OperationLogDetailView();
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
        view.requestParams = log.getRequestParams();
        view.ip = log.getIp();
        view.userAgent = log.getUserAgent();
        view.durationMs = log.getDurationMs();
        view.success = log.getSuccess();
        view.httpStatus = log.getHttpStatus();
        view.errorCode = log.getErrorCode();
        view.errorMessage = log.getErrorMessage();
        view.gmtCreate = log.getGmtCreate();
        return view;
    }
}
