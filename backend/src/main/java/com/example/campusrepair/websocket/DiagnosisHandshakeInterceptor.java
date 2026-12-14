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
