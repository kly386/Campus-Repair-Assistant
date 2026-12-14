package com.example.campusrepair.config;

import com.example.campusrepair.entity.OperationLog;
import com.example.campusrepair.logging.TraceContext;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.OperationLogService;
import com.example.campusrepair.util.RequestLogUtils;
import com.example.campusrepair.util.RequestUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 操作日志拦截器。
 *
 * <p>注册在 {@link AuthInterceptor} 之前（order 更小），这样 401/403 被鉴权拦截器提前拒绝的请求
 * 也能记录一条操作日志。用户信息由 {@link AuthInterceptor} 在鉴权成功后写入请求属性，
 * 避免两个拦截器 afterCompletion 的清理顺序导致拿不到操作人。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OperationLogInterceptor implements HandlerInterceptor {

    /** 鉴权成功后由 AuthInterceptor 写入，供本拦截器在 afterCompletion 中读取。 */
    public static final String ATTR_USER_ID = OperationLogInterceptor.class.getName() + ".userId";
    public static final String ATTR_USERNAME = OperationLogInterceptor.class.getName() + ".username";

    private static final String PAGE_PATH_HEADER = "X-Page-Path";
    private static final String START_ATTRIBUTE = OperationLogInterceptor.class.getName() + ".startNanos";

    private static final int MAX_API_CODE = 200;
    private static final int MAX_API_PATH = 500;
    private static final int MAX_PARAMS = 4000;
    private static final int MAX_PAGE_PATH = 200;
    private static final int MAX_RESOURCE_TYPE = 50;
    private static final int MAX_RESOURCE_ID = 100;

    private final OperationLogService operationLogService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        request.setAttribute(START_ATTRIBUTE, System.nanoTime());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return;
        }
        try {
            operationLogService.record(build(request, response, handler, ex));
        } catch (Exception logError) {
            // 日志绝不能影响主流程
            log.warn("操作日志组装失败 traceId={}: {}",
                    TraceContext.currentTraceId(), logError.getMessage());
        }
    }

    private OperationLog build(HttpServletRequest request, HttpServletResponse response,
                               Object handler, Exception ex) {
        OperationLog entry = new OperationLog();
        String traceId = TraceContext.currentTraceId();
        entry.setTraceId(traceId == null ? "-" : RequestLogUtils.truncate(traceId, 64));

        Object userId = request.getAttribute(ATTR_USER_ID);
        if (userId instanceof Long id) {
            entry.setUserId(id);
        } else {
            entry.setUserId(AuthContext.userId());
        }
        Object username = request.getAttribute(ATTR_USERNAME);
        entry.setUsername(RequestLogUtils.truncate(
                username instanceof String name ? name : AuthContext.username(), 100));

        entry.setHttpMethod(RequestLogUtils.truncate(request.getMethod(), 10));
        String apiPath = resolveApiPath(request);
        entry.setApiPath(RequestLogUtils.truncate(apiPath, MAX_API_PATH));
        entry.setApiCode(RequestLogUtils.truncate(resolveApiCode(handler), MAX_API_CODE));

        String resourceType = resolveResourceType(apiPath);
        entry.setResourceType(RequestLogUtils.truncate(resourceType, MAX_RESOURCE_TYPE));
        entry.setResourceId(RequestLogUtils.truncate(resolveResourceId(request), MAX_RESOURCE_ID));
        entry.setAction(RequestLogUtils.truncate(describeAction(request.getMethod(), resourceType), 200));
        entry.setPagePath(RequestLogUtils.truncate(request.getHeader(PAGE_PATH_HEADER), MAX_PAGE_PATH));

        entry.setRequestParams(RequestLogUtils.truncate(
                RequestLogUtils.maskParams(request.getParameterMap()), MAX_PARAMS));
        entry.setIp(RequestLogUtils.truncate(RequestUtils.clientIp(request), 50));
        entry.setUserAgent(RequestLogUtils.truncate(request.getHeader("User-Agent"), 500));

        Object start = request.getAttribute(START_ATTRIBUTE);
        if (start instanceof Long nanos) {
            entry.setDurationMs(Math.max(0, (System.nanoTime() - nanos) / 1_000_000));
        }

        int status = ex == null ? response.getStatus() : HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
        boolean success = ex == null && status < 400;
        entry.setHttpStatus(status);
        entry.setSuccess(success);
        if (!success) {
            // 优先使用统一异常处理写入的真实业务错误码/中文提示
            Object errorCode = request.getAttribute(RequestLogUtils.ATTR_ERROR_CODE);
            Object errorMessage = request.getAttribute(RequestLogUtils.ATTR_ERROR_MESSAGE);
            entry.setErrorCode(RequestLogUtils.truncate(
                    errorCode instanceof String code ? code : resolveErrorCode(status), 64));
            entry.setErrorMessage(RequestLogUtils.truncate(
                    errorMessage instanceof String message && !message.isBlank()
                            ? message : resolveErrorMessage(ex, status), 500));
        }
        entry.setGmtCreate(LocalDateTime.now());
        return entry;
    }

    /** 优先使用路由模板，避免把真实 ID 写进接口路径造成高基数。 */
    private String resolveApiPath(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern != null) {
            String value = pattern.toString();
            if (!value.isBlank()) {
                return value;
            }
        }
        return request.getRequestURI();
    }

    private String resolveApiCode(Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return null;
        }
        RequirePermission permission = AnnotatedElementUtils.findMergedAnnotation(
                method.getMethod(), RequirePermission.class);
        if (permission == null) {
            permission = AnnotatedElementUtils.findMergedAnnotation(
                    method.getBeanType(), RequirePermission.class);
        }
        if (permission != null && !permission.value().isBlank()) {
            return permission.value();
        }
        return method.getBeanType().getSimpleName() + "#" + method.getMethod().getName();
    }

    /** 资源类型由接口路径推导：/api/orders/{id} -> ORDER，/api/admin/logs -> LOG。 */
    private String resolveResourceType(String apiPath) {
        if (apiPath == null || apiPath.isBlank()) {
            return null;
        }
        String path = apiPath;
        int queryIndex = path.indexOf('?');
        if (queryIndex >= 0) {
            path = path.substring(0, queryIndex);
        }
        String[] segments = path.split("/");
        String candidate = null;
        for (String segment : segments) {
            if (segment.isBlank()) {
                continue;
            }
            if ("api".equalsIgnoreCase(segment)) {
                continue;
            }
            if ("admin".equalsIgnoreCase(segment)) {
                continue;
            }
            if (segment.startsWith("{")) {
                continue;
            }
            candidate = segment;
            break;
        }
        if (candidate == null) {
            return "API";
        }
        String normalized = candidate.toUpperCase();
        if (normalized.endsWith("S")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /** 取路由模板中第一个路径变量值作为资源 ID。 */
    @SuppressWarnings("unchecked")
    private String resolveResourceId(HttpServletRequest request) {
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (variables instanceof Map<?, ?> map && !map.isEmpty()) {
            for (Object value : map.values()) {
                if (value != null && !value.toString().isBlank()) {
                    return value.toString();
                }
            }
        }
        return null;
    }

    private String describeAction(String httpMethod, String resourceType) {
        String verb;
        if ("POST".equalsIgnoreCase(httpMethod)) {
            verb = "创建/提交";
        } else if ("PUT".equalsIgnoreCase(httpMethod) || "PATCH".equalsIgnoreCase(httpMethod)) {
            verb = "更新";
        } else if ("DELETE".equalsIgnoreCase(httpMethod)) {
            verb = "删除";
        } else {
            verb = "查询";
        }
        String noun = switch (resourceType == null ? "" : resourceType) {
            case "ORDER" -> "工单";
            case "KNOWLEDGE" -> "知识库";
            case "USER" -> "用户";
            case "ROLE" -> "角色";
            case "PERMISSION" -> "权限";
            case "FILE" -> "文件";
            case "AUTH" -> "认证";
            case "LOG" -> "日志";
            case "SEARCH" -> "搜索";
            case "TRACK" -> "埋点";
            default -> "资源";
        };
        return verb + noun;
    }

    private String resolveErrorCode(int status) {
        return switch (status) {
            case 400 -> "VALIDATION_ERROR";
            case 401 -> "INVALID_CREDENTIALS";
            case 403 -> "ACCESS_DENIED";
            case 404 -> "REQUEST_FAILED";
            case 405 -> "REQUEST_FAILED";
            case 409 -> "REQUEST_FAILED";
            case 413 -> "REQUEST_FAILED";
            case 415 -> "REQUEST_FAILED";
            case 429 -> "RATE_LIMITED";
            default -> status >= 500 ? "INTERNAL_ERROR" : "REQUEST_FAILED";
        };
    }

    private String resolveErrorMessage(Exception ex, int status) {
        if (ex != null && ex.getMessage() != null && !ex.getMessage().isBlank()) {
            return ex.getMessage();
        }
        return switch (status) {
            case 400 -> "请求参数不正确";
            case 401 -> "未登录或会话已过期";
            case 403 -> "无权访问该接口";
            case 404 -> "接口不存在";
            case 405 -> "请求方法不被支持";
            case 409 -> "数据冲突";
            case 413 -> "上传文件过大";
            case 415 -> "请求类型不被支持";
            case 429 -> "请求过于频繁";
            default -> status >= 500 ? "服务器内部错误" : "请求处理失败";
        };
    }
}
