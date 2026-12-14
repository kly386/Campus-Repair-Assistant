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
 * Server messages: {"type":"...","data":{...}}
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

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        log.info("WS connected session={} userId={}", session.getId(), userId(session));
    }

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
                default -> sink.emit("error", Map.of("message", "Unsupported message type: " + type));
            }
        } catch (Exception e) {
            log.warn("WS message handling failed type={}: {}", type, e.getMessage());
            sink.emit("error", Map.of("message", "Service temporarily unavailable, please try again later"));
        }
    }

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

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.warn("WS transport error session={}: {}", session.getId(), exception.getMessage());
        try {
            session.close(CloseStatus.SERVER_ERROR);
        } catch (Exception ignored) {
            // connection already closed
        }
    }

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

    @Override
    public boolean supportsPartialMessages() {
        return false;
    }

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
