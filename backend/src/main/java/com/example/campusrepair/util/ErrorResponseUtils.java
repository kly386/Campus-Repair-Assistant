package com.example.campusrepair.util;

import com.example.campusrepair.logging.TraceContext;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一错误响应 data 构造器。
 *
 * <p>{@code GlobalExceptionHandler} 与 {@code AuthInterceptor} 必须输出相同结构，
 * 否则前端刷新 Token、权限不足等场景拿不到 traceId / errorCode。这里集中维护。</p>
 */
public final class ErrorResponseUtils {

    private ErrorResponseUtils() {
    }

    public static Map<String, Object> build(Object rawData, String errorCode,
                                            String channel, boolean retryable) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (rawData instanceof Map<?, ?> map) {
            map.forEach((key, value) -> {
                if (key != null) {
                    data.put(String.valueOf(key), value);
                }
            });
        } else if (rawData != null) {
            data.put("detail", rawData);
        }
        if (errorCode != null && !errorCode.isBlank()) {
            data.put("errorCode", errorCode);
        }
        if (channel != null && !channel.isBlank()) {
            data.put("channel", channel);
        }
        data.put("retryable", retryable);
        String traceId = TraceContext.currentTraceId();
        if (traceId != null && !traceId.isBlank()) {
            data.put("traceId", traceId);
        }
        return data;
    }
}
