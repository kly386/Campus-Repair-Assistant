package com.example.campusrepair.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 接口操作日志实体。
 *
 * <p>一行对应一次受保护接口调用，由 {@code OperationLogInterceptor} 在请求结束时写入，
 * 使用独立事务并吞掉自身异常，业务请求失败不会导致日志丢失，日志写入失败也不影响主流程。
 * 对应表结构见 docs/sql/log-audit.sql。</p>
 */
@Data
@Entity
@Table(name = "operation_log")
public class OperationLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 链路追踪ID，与响应头 X-Trace-Id 一致。 */
    @Column(name = "trace_id", nullable = false, length = 64)
    private String traceId;

    @Column(name = "user_id")
    private Long userId;

    @Column(name = "username", length = 100)
    private String username;

    /** 接口码：优先取 @RequirePermission 权限标识，否则为 Controller#method。 */
    @Column(name = "api_code", length = 200)
    private String apiCode;

    /** 接口路径，优先使用 Spring MVC 路由模板（如 /api/orders/{id}）。 */
    @Column(name = "api_path", length = 500)
    private String apiPath;

    @Column(name = "http_method", length = 10)
    private String httpMethod;

    /** 行为描述，如“查询工单”“自动派单”。 */
    @Column(name = "action", length = 200)
    private String action;

    /** 资源类别：ORDER/KNOWLEDGE/USER 等，由接口路径推导。 */
    @Column(name = "resource_type", length = 50)
    private String resourceType;

    /** 资源ID：路由模板变量值。 */
    @Column(name = "resource_id", length = 100)
    private String resourceId;

    /** 前端页面路径，作为点击行为上下文，由 X-Page-Path 请求头传入。 */
    @Column(name = "page_path", length = 200)
    private String pagePath;

    /** 请求参数，敏感字段已脱敏。 */
    @Column(name = "request_params", columnDefinition = "TEXT")
    private String requestParams;

    @Column(name = "ip", length = 50)
    private String ip;

    @Column(name = "user_agent", length = 500)
    private String userAgent;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "success", nullable = false)
    private Boolean success;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "gmt_create", nullable = false)
    private LocalDateTime gmtCreate;
}
