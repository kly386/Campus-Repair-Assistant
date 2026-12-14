package com.example.campusrepair.util;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 日志字段清洗工具。
 *
 * <p>错误日志与操作日志都需要截断超长字段、脱敏密码/令牌并获取当前请求，
 * 集中在这里避免两套实现出现遗漏。</p>
 */
public final class RequestLogUtils {

    /** 统一异常处理器/鉴权拦截器写入的真实业务错误码，供操作日志读取。 */
    public static final String ATTR_ERROR_CODE = RequestLogUtils.class.getName() + ".errorCode";

    /** 统一异常处理器/鉴权拦截器写入的中文错误提示，供操作日志读取。 */
    public static final String ATTR_ERROR_MESSAGE = RequestLogUtils.class.getName() + ".errorMessage";

    /** 参数名命中即脱敏，覆盖密码、令牌、验证码与授权头。 */
    private static final Pattern SENSITIVE_KEY = Pattern.compile(
            "(?i)(password|passwd|pwd|token|secret|authorization|credential|captcha)");

    private RequestLogUtils() {
    }

    public static HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return attributes.getRequest();
        }
        return null;
    }

    public static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    public static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 查询串按 key=value 拆分，敏感 key 的值统一替换为 ***。 */
    public static String maskQueryString(String queryString) {
        if (queryString == null || queryString.isBlank()) {
            return null;
        }
        String[] pairs = queryString.split("&");
        StringBuilder builder = new StringBuilder();
        for (String pair : pairs) {
            if (!builder.isEmpty()) {
                builder.append('&');
            }
            int index = pair.indexOf('=');
            if (index <= 0) {
                builder.append(pair);
                continue;
            }
            String key = pair.substring(0, index);
            builder.append(key).append('=');
            builder.append(SENSITIVE_KEY.matcher(key).find() ? "***" : pair.substring(index + 1));
        }
        return builder.toString();
    }

    /** 请求参数同样脱敏；文件上传等二进制内容不会出现在 parameterMap 中。 */
    public static String maskParams(Map<String, String[]> params) {
        if (params == null || params.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        params.forEach((key, values) -> {
            if (!builder.isEmpty()) {
                builder.append('&');
            }
            builder.append(key).append('=');
            if (SENSITIVE_KEY.matcher(key).find()) {
                builder.append("***");
            } else if (values != null && values.length > 0) {
                builder.append(String.join(",", values));
            }
        });
        return builder.toString();
    }

    public static String stackTrace(Throwable ex) {
        if (ex == null) {
            return null;
        }
        StringWriter writer = new StringWriter();
        ex.printStackTrace(new PrintWriter(writer));
        return writer.toString();
    }
}
