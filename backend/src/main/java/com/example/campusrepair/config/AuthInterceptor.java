package com.example.campusrepair.config;

import com.example.campusrepair.dto.ApiResponse;
import com.example.campusrepair.entity.User;
import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.repository.UserRepository;
import com.example.campusrepair.security.LoginPrincipal;
import com.example.campusrepair.security.RequirePermission;
import com.example.campusrepair.service.AccountLockService;
import com.example.campusrepair.service.ErrorLogService;
import com.example.campusrepair.service.PermissionService;
import com.example.campusrepair.service.TokenSessionService;
import com.example.campusrepair.util.ErrorResponseUtils;
import com.example.campusrepair.util.JwtUtil;
import com.example.campusrepair.util.RequestLogUtils;
import com.example.campusrepair.util.RequestUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;

/**
 * 统一身份认证与接口级 RBAC 拦截器。
 * 鉴权与权限校验核心拦截器
 * 这是后端接口权限管理的**主文件**，`preHandle` 是请求进来的第一道闸。
 * <p>每个受保护请求依次执行：JWT 签名校验 -> 服务端会话/jti 校验 -> 客户端指纹校验
 * -> 账号锁定/禁用校验 -> 实时加载角色权限 -> {@code @RequirePermission} 校验。
 * 因此前端隐藏按钮不是安全边界，直接调用接口同样会被后端拦截。</p>
 */
//交给 Spring 管理，因此前面的配置类可以注入它。
@Component
@RequiredArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    private final JwtUtil jwtUtil;
    private final TokenSessionService tokenSessionService;
    private final AccountLockService accountLockService;
    private final PermissionService permissionService;
    private final UserRepository userRepository;
    private final ErrorLogService errorLogService;
    private final ObjectMapper objectMapper;

    //重写内容：`preHandle()` 返回 `true`，表示放行；返回 `false`，表示拒绝，Controller 不会执行。
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        //浏览器跨域预检请求直接放行
        //ture 放行options
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        try {
            //检查请求头 Authorization: Bearer <JWT>
            Claims claims = parseBearer(request);
            //校验服务端的对话
            TokenSessionService.CurrentSession session = tokenSessionService.validateAccess(
                    claims, RequestUtils.clientInfo(request).fingerprint());
            //查询用户
            User user = userRepository.findByIdAndIsDeleted(session.userId(), 0)
                    .orElseThrow(() -> AuthException.unauthorized("用户不存在或已删除"));
            //检查账号的状态---是否被锁
            accountLockService.assertLoginAllowed(user);

            //实时加载权限
            PermissionService.AccessProfile profile = permissionService.loadProfile(user.getId());
            //创建当前身份
            LoginPrincipal principal = new LoginPrincipal(user.getId(), user.getUsername(),
                    session.sessionId(), profile.roles(), profile.permissions());
            //放进当前线程
            AuthContext.set(principal);
            //日志
            // 供 OperationLogInterceptor 在 afterCompletion 中读取，避免拦截器清理顺序导致取不到操作人
            request.setAttribute(OperationLogInterceptor.ATTR_USER_ID, principal.userId());
            request.setAttribute(OperationLogInterceptor.ATTR_USERNAME, principal.username());
            //检查接口权限
            checkPermission(handler, principal);
            return true;
        } catch (AuthException e) { //失败怎么处理
            // 401/403 时 preHandle 返回 false，Spring 不会再回调本拦截器的 afterCompletion，
            // 必须主动清理线程上下文，避免线程复用时上一个请求的身份泄漏到后续请求。
            AuthContext.clear();
            writeError(request, response, e);
            return false;
        }
    }
    //请求结束清理
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        AuthContext.clear();
    }
     //检查jwt请求头
    private Claims parseBearer(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw AuthException.unauthorized("未登录或会话已过期");
        }
        Claims claims = jwtUtil.parse(header.substring(7).trim());
        if (claims == null) {
            throw AuthException.unauthorized("登录已失效，请重新登录");
        }
        return claims;
    }
    //检查接口权限
    private void checkPermission(Object handler, LoginPrincipal principal) {
        if (!(handler instanceof HandlerMethod method)) {
            return;
        }
        RequirePermission permission = AnnotatedElementUtils.findMergedAnnotation(
                method.getMethod(), RequirePermission.class);
        if (permission == null) {
            permission = AnnotatedElementUtils.findMergedAnnotation(
                    method.getBeanType(), RequirePermission.class);
        }
        if (permission != null && !principal.hasPermission(permission.value())) {
            throw AuthException.forbidden("无权访问该接口：" + permission.value());
        }
    }
    //手写错误响应
    private void writeError(HttpServletRequest request, HttpServletResponse response,
                            AuthException e) throws Exception {
        response.setStatus(e.getStatus().value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        // 把真实错误码/提示挂到请求上，操作日志拦截器可直接复用
        request.setAttribute(RequestLogUtils.ATTR_ERROR_CODE, e.getErrorCode());
        request.setAttribute(RequestLogUtils.ATTR_ERROR_MESSAGE, e.getMessage());
        // 401/403 不会进入 GlobalExceptionHandler，必须在这里补记错误日志并带上 traceId。
        errorLogService.record(e, e.getStatus().value(), e.getErrorCode(), e.getMessage(),
                ErrorLogService.SOURCE_AUTH, false);
        objectMapper.writeValue(response.getWriter(),
                ApiResponse.error(e.getCode(), e.getMessage(),
                        ErrorResponseUtils.build(e.getData(), e.getErrorCode(), e.getChannel(), e.isRetryable())));
    }
}