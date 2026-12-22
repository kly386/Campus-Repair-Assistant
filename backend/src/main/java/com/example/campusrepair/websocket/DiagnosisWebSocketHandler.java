package com.example.campusrepair.websocket;

import com.example.campusrepair.exception.AuthException;
import com.example.campusrepair.service.AbortRegistry;
import com.example.campusrepair.service.KnowledgeService;
import com.example.campusrepair.service.TokenSessionService;
import com.example.campusrepair.service.impl.DiagnosisEngine;
import com.example.campusrepair.service.impl.WebSocketEventSink;
import com.example.campusrepair.util.JwtUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.HashMap;
import java.util.Map;

/**
 * /ws/diagnosis message handler.
 *
 * Client messages:
 *   {"type":"ask","question":"...","conversationId":"..."}
 *   {"type":"feedback","sessionId":123,"solved":false}
 *   {"type":"abort","conversationId":"..."}
 *   {"type":"ping"}    -> server replies {"type":"pong","data":{"ts":...}} (heartbeat)
 * Server messages: {"type":"...","data":{...}}
 *
 * <p>自助诊断的 WebSocket 入口：与 SSE /api/knowledge/session/stream 走同一个
 * DiagnosisEngine，只是事件出口换成 WebSocketEventSink（meta/delta/done/error/feedback_ack）。
 * <p>消息处理前会用握手存下的 token + 指纹重新校验登录态（P1-6，会话可能在连接建立后被踢），
 * 校验失败回 error 事件并直接关闭连接。
 * <p>连接关闭时只中止"本连接发起"的会话任务，避免同账号多标签页互相打断。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DiagnosisWebSocketHandler extends TextWebSocketHandler {

    private final DiagnosisEngine diagnosisEngine;
    private final KnowledgeService knowledgeService;
    private final AbortRegistry abortRegistry;
    private final ObjectMapper objectMapper;
    private final JwtUtil jwtUtil;
    private final TokenSessionService tokenSessionService;

    // per-WS-session active conversationIds, so close only aborts this connection's tasks
    private final java.util.concurrent.ConcurrentHashMap<String, java.util.Set<String>> sessionConversations = new java.util.concurrent.ConcurrentHashMap<>();

    /** 连接建立成功：仅记日志（真正的鉴权在握手拦截器完成）。 */
    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        log.info("WS connected session={} userId={}", session.getId(), userId(session));
    }

    /**
     * 收到客户端文本消息的统一分发入口：解析 JSON → 重新校验登录态 → 按 type 分派。
     *
     * <p>ask：登记会话并交给 DiagnosisEngine 异步执行（事件经 sink 实时回推）；
     * feedback：写 is_solved 并回 feedback_ack；abort：标记中止当前会话任务。
     * JSON 解析失败、会话失效、未知 type、业务异常都只回一个 error 事件，
     * 除鉴权失败会顺带关闭连接外，其余情况连接保持可用。
     */
    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        WebSocketEventSink sink = new WebSocketEventSink(session);
        JsonNode node;
        try {
            node = objectMapper.readTree(message.getPayload());
        } catch (Exception e) {
            sink.emit("error", Map.of("message", "Invalid message format"));
            return;
        }

        String type = node.path("type").asText("");
        Long userId = userId(session);
        if (userId == null) {
            sink.emit("error", Map.of("message", "Login expired, please sign in again"));
            return;
        }

        // P1-6: continued auth/permission check on each message (session may be revoked after handshake)
        try {
            validateSession(session, userId);
        } catch (AuthException e) {
            sink.emit("error", Map.of("message", e.getMessage() == null ? "Login expired, please sign in again" : e.getMessage()));
            try { session.close(CloseStatus.NOT_ACCEPTABLE.withReason("auth")); } catch (Exception ignored) {}
            return;
        } catch (Exception e) {
            log.warn("WS auth recheck failed session={}: {}", session.getId(), e.getMessage());
            sink.emit("error", Map.of("message", "Login expired, please sign in again"));
            try { session.close(CloseStatus.NOT_ACCEPTABLE.withReason("auth")); } catch (Exception ignored) {}
            return;
        }

        try {
            switch (type) {
                case "ask" -> {
                    String question = node.path("question").asText("");
                    String conversationId = node.path("conversationId").asText(null);
                    java.util.List<Long> attachmentIds = parseLongList(node.path("attachmentIds"));
                    trackConversation(session, conversationId);
                    diagnosisEngine.submit(userId, question, conversationId, attachmentIds, sink);
                }
                case "feedback" -> handleFeedback(sink, node, userId);
                case "abort" -> {
                    String conversationId = node.path("conversationId").asText(null);
                    abortRegistry.abort(userId, conversationId);
                    log.info("WS abort requested userId={} conversationId={}", userId, conversationId);
                }
                // 心跳应答：前端定时发 ping，后端立即回 pong（走到这里前已顺带做了登录态复检）
                case "ping" -> sink.emit("pong", Map.of("ts", System.currentTimeMillis()));
                default -> sink.emit("error", Map.of("message", "Unsupported message type: " + type));
            }
        } catch (Exception e) {
            log.warn("WS message handling failed type={}: {}", type, e.getMessage());
            sink.emit("error", Map.of("message", "Service temporarily unavailable, please try again later"));
        }
    }

    /**
     * 每条消息的持续鉴权（P1-6）：用握手 attributes 里的 token 与指纹摘要重新解析 JWT、
     * 校验 TokenSessionService 会话是否仍有效且 userId 与握手时一致，否则抛 AuthException。
     */
    private void validateSession(WebSocketSession session, Long expectedUserId) {
        Object tokenObj = session.getAttributes().get(DiagnosisHandshakeInterceptor.ATTR_ACCESS_TOKEN);
        Object fpObj = session.getAttributes().get(DiagnosisHandshakeInterceptor.ATTR_CLIENT_FP);
        if (!(tokenObj instanceof String token) || token.isBlank() || !(fpObj instanceof String fp) || fp.isBlank()) {
            throw AuthException.unauthorized("Login expired, please sign in again");
        }
        Claims claims = jwtUtil.parse(token);
        if (claims == null) {
            throw AuthException.unauthorized("Login expired, please sign in again");
        }
        TokenSessionService.CurrentSession current = tokenSessionService.validateAccess(claims, fp);
        if (current == null || current.userId() == null || !current.userId().equals(expectedUserId)) {
            throw AuthException.unauthorized("Login expired, please sign in again");
        }
    }

    /**
     * feedback 消息：调用 markSolved 写反馈，无论成功失败都回一个 feedback_ack 事件
     * （缺 sessionId 时 ok=false 提示，不抛异常）。
     */
    private void handleFeedback(WebSocketEventSink sink, JsonNode node, Long userId) {
        Long sessionId = node.hasNonNull("sessionId") ? node.get("sessionId").asLong() : null;
        boolean solved = node.path("solved").asBoolean(false);
        Map<String, Object> data = new HashMap<>();
        data.put("sessionId", sessionId);
        data.put("solved", solved);
        if (sessionId == null) {
            data.put("ok", false);
            data.put("message", "sessionId is required");
            sink.emit("feedback_ack", data);
            return;
        }
        try {
            knowledgeService.markSolved(sessionId, userId, solved);
            data.put("ok", true);
        } catch (Exception e) {
            log.warn("WS feedback failed sessionId={}: {}", sessionId, e.getMessage());
            data.put("ok", false);
            data.put("message", "Feedback failed, please retry");
        }
        sink.emit("feedback_ack", data);
    }

    /**
     * 传输层异常（网络中断等）：记日志并以 SERVER_ERROR 关闭连接，
     * 连接关闭后 afterConnectionClosed 会负责中止本连接遗留的诊断任务。
     */
    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("WS transport error session={}: {}", session.getId(), exception.getMessage());
        try {
            session.close(CloseStatus.SERVER_ERROR);
        } catch (Exception ignored) {
            // connection already closed
        }
    }

    /**
     * 连接关闭：只中止本连接 trackConversation 登记过的会话任务，
     * 防止同账号另一标签页正在跑的诊断被误杀；未登记的遗留任务不动（见方法内注释）。
     */
    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        log.info("WS closed session={} status={}", session.getId(), status);
        // Only abort tasks started by this connection to avoid cross-tab interference.
        Long uid = userId(session);
        java.util.Set<String> convs = sessionConversations.remove(session.getId());
        if (convs != null && uid != null) {
            for (String conv : convs) {
                abortRegistry.abort(uid, "__NULL__".equals(conv) ? null : conv);
            }
        }
        // Untracked legacy tasks are not force-killed here to avoid cross-tab side effects.
    }

    /** 不支持分片消息：整条文本一次投递，收到即按完整 JSON 处理。 */
    @Override
    public boolean supportsPartialMessages() {
        return false;
    }

    /**
     * 登记本连接发起的 conversationId（空值用哨兵 "__NULL__" 占位），
     * 关闭连接时据此只中止自己名下的任务。
     */
    private void trackConversation(WebSocketSession session, String conversationId) {
        if (session == null) return;
        String sid = session.getId();
        if (sid == null) return;
        sessionConversations.computeIfAbsent(sid, k -> java.util.concurrent.ConcurrentHashMap.newKeySet());
        if (conversationId != null && !conversationId.isBlank()) {
            sessionConversations.get(sid).add(conversationId);
        } else {
            // null/blank conversationId can't be mapped precisely; track sentinel for best-effort
            sessionConversations.get(sid).add("__NULL__");
        }
    }

    /** 宽松解析 JSON 数组里的 ID：兼容数字与字符串两种写法，解析不了的元素直接跳过；全空返回 null。 */
    private java.util.List<Long> parseLongList(JsonNode node) {
        if (node == null || !node.isArray()) return null;
        java.util.List<Long> ids = new java.util.ArrayList<>();
        for (JsonNode n : node) {
            if (n == null || n.isNull()) continue;
            if (n.isNumber()) ids.add(n.asLong());
            else if (n.isTextual()) {
                try { ids.add(Long.parseLong(n.asText().trim())); } catch (Exception ignored) {}
            }
        }
        return ids.isEmpty() ? null : ids;
    }

    private Long userId(WebSocketSession session) {
        Object value = session.getAttributes().get("userId");
        return value instanceof Long id ? id : null;
    }
}
