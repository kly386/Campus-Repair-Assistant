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
 * 系统错误日志实体。
 *
 * <p>与业务表完全隔离，只追加不修改：一次请求发生异常时由
 * {@code ErrorLogService} 用 REQUIRES_NEW 独立事务写入，主业务回滚不影响日志落库。
 * 对应表结构见 docs/sql/error-log.sql。</p>
 */
@Data
@Entity
@Table(name = "error_log")
public class ErrorLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 链路追踪ID，与响应头 X-Trace-Id 一致。 */
    @Column(name = "trace_id", nullable = false, length = 64)
    private String traceId;

    /** 稳定业务错误码，便于按错误类型统计与审计。 */
    @Column(name = "error_code", length = 64)
    private String errorCode;

    /** 异常类名。 */
    @Column(name = "error_type", length = 200)
    private String errorType;

    /** 已转成中文的错误提示。 */
    @Column(name = "message", length = 1000)
    private String message;

    /** 异常堆栈，仅服务端 5xx 记录，避免 4xx 造成日志膨胀。 */
    @Column(name = "stack_trace", columnDefinition = "TEXT")
    private String stackTrace;

    @Column(name = "request_method", length = 10)
    private String requestMethod;

    @Column(name = "request_uri", length = 500)
    private String requestUri;

    /** 查询串，敏感字段已脱敏。 */
    @Column(name = "query_string", length = 1000)
    private String queryString;

    /** 请求参数，敏感字段已脱敏。 */
    @Column(name = "request_params", columnDefinition = "TEXT")
    private String requestParams;

    @Column(name = "user_id")
    private Long userId;

    @Column(name = "username", length = 100)
    private String username;

    @Column(name = "ip", length = 50)
    private String ip;

    @Column(name = "user_agent", length = 500)
    private String userAgent;

    @Column(name = "http_status")
    private Integer httpStatus;

    /** 来源：GLOBAL_EXCEPTION_HANDLER / AUTH_INTERCEPTOR。 */
    @Column(name = "source", length = 50)
    private String source;

    /** 请求耗时毫秒，来自 TraceIdFilter 记录的请求开始时间。 */
    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "gmt_create", nullable = false)
    private LocalDateTime gmtCreate;
}
