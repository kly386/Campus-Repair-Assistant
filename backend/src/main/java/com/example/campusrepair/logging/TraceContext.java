package com.example.campusrepair.logging;

import org.slf4j.MDC;

/**
 * 链路追踪上下文。
 *
 * <p>一次 HTTP 请求由 {@link TraceIdFilter} 生成（或沿用网关注入的）traceId，写入 SLF4J MDC，
 * 日志格式、统一错误响应和 error_log 表都读取同一个值，便于把“用户看到的报错”
 * 和“服务端堆栈”对应起来。异步线程需要显式传递时使用 {@link #wrap(Runnable)}。</p>
 */
public final class TraceContext {

    /** MDC 中 traceId 的键名，与 logback-spring.xml 的 %X{traceId} 对应。 */
    public static final String TRACE_ID = "traceId";

    /** traceId 响应头，前端错误提示可直接展示。 */
    public static final String TRACE_HEADER = "X-Trace-Id";

    /** 请求开始时间（纳秒）在 request attribute 中的键，用于统计接口耗时。 */
    public static final String START_NANOS_ATTRIBUTE = TraceContext.class.getName() + ".startNanos";

    private TraceContext() {
    }

    public static void setTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            MDC.remove(TRACE_ID);
        } else {
            MDC.put(TRACE_ID, traceId);
        }
    }

    public static String currentTraceId() {
        return MDC.get(TRACE_ID);
    }

    public static void clear() {
        MDC.remove(TRACE_ID);
    }

    /** 让子线程沿用父线程 traceId，避免异步任务日志断链。 */
    public static Runnable wrap(Runnable task) {
        String traceId = currentTraceId();
        return () -> {
            String previous = currentTraceId();
            setTraceId(traceId);
            try {
                task.run();
            } finally {
                setTraceId(previous);
            }
        };
    }
}
