package com.example.campusrepair.websocket;

import com.example.campusrepair.service.TokenSessionService;
import com.example.campusrepair.util.JwtUtil;
import com.example.campusrepair.util.RequestUtils;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/**
 * WebSocket handshake auth.
 *
 * Protocol: campus-diag.<base64url(access_token)>.<base64url(client_fp)>
 * Validation path matches HTTP AuthInterceptor: JwtUtil.parse + TokenSessionService.validateAccess.
 *
 * <p>握手鉴权拦截器：/ws/diagnosis 升级请求到达时校验客户端随 Sec-WebSocket-Protocol
 * 上报的登录态（token + 客户端指纹），校验通过才允许建立 WebSocket 连接。
 * <p>鉴权结果（userId / sessionId / token / 指纹摘要）写入握手 attributes，
 * 供 DiagnosisWebSocketHandler 在每条消息上做持续校验（P1-6）复用。
 * <p>校验路径与 HTTP 的 AuthInterceptor 完全一致（JwtUtil.parse + TokenSessionService.validateAccess），
 * 失败返回 401 并通过 X-WS-Error 响应头带回原因。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DiagnosisHandshakeInterceptor implements HandshakeInterceptor {

    private static final String PROTOCOL_PREFIX = "campus-diag.";
    public static final String ATTR_USER_ID = "userId";
    public static final String ATTR_SESSION_ID = "sessionId";
    public static final String ATTR_ACCESS_TOKEN = "accessToken";
    public static final String ATTR_CLIENT_FP = "clientFingerprint";

    private final JwtUtil jwtUtil;
    private final TokenSessionService tokenSessionService;

    /**
     * 握手前鉴权：从 Sec-WebSocket-Protocol 中取出 campus-diag.* 协议，
     * base64url 解出 access_token 与客户端指纹，解析 JWT 并用指纹摘要校验会话有效性。
     *
     * <p>成功：把 userId/sessionId/token/指纹摘要放入 attributes 并按 RFC6455 回显所选协议，返回 true；
     * 失败（缺协议、格式错、token 过期、会话被踢）：置 401 + X-WS-Error，返回 false 拒绝握手。
     */
    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String protocols = request.getHeaders().getFirst("Sec-WebSocket-Protocol");
        if (protocols == null || protocols.isBlank()) {
            reject(response, HttpStatus.UNAUTHORIZED, "Missing WebSocket auth protocol");
            return false;
        }
        String protocol = java.util.Arrays.stream(protocols.split(","))
                .map(String::trim)
                .filter(p -> p.startsWith(PROTOCOL_PREFIX))
                .findFirst()
                .orElse(null);
        if (protocol == null) {
            reject(response, HttpStatus.UNAUTHORIZED, "Invalid WebSocket auth protocol");
            return false;
        }

        try {
            String[] parts = protocol.split("\\.");
            if (parts.length != 3) {
                throw new IllegalArgumentException("Invalid auth protocol format");
            }
            String accessToken = decode(parts[1]);
            String clientFingerprint = decode(parts[2]);
            Claims claims = jwtUtil.parse(accessToken);
            if (claims == null) {
                throw new IllegalArgumentException("Invalid login token");
            }
            // Login uses RequestUtils.clientInfo() which hashes the reported fingerprint.
            TokenSessionService.CurrentSession session =
                    tokenSessionService.validateAccess(claims, RequestUtils.sha256(clientFingerprint));

            attributes.put(ATTR_USER_ID, session.userId());
            attributes.put(ATTR_SESSION_ID, session.sessionId());
            // Store for continued auth checks on each WS message (P1-6).
            attributes.put(ATTR_ACCESS_TOKEN, accessToken);
            attributes.put(ATTR_CLIENT_FP, RequestUtils.sha256(clientFingerprint));
            // Echo selected protocol (required by RFC6455)
            response.getHeaders().set("Sec-WebSocket-Protocol", protocol);
            return true;
        } catch (Exception e) {
            log.warn("WebSocket handshake auth failed: {}", e.getMessage());
            reject(response, HttpStatus.UNAUTHORIZED, "Login expired, please sign in again");
            return false;
        }
    }

    /**
     * 握手完成后回调：本类无需清理或补写响应头，空实现。
     */
    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // no-op
    }

    private String decode(String value) {
        byte[] bytes = Base64.getUrlDecoder().decode(value);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private void reject(ServerHttpResponse response, HttpStatus status, String message) {
        response.setStatusCode(status);
        response.getHeaders().set("X-WS-Error", message);
    }
}
