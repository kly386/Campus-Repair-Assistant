package com.example.campusrepair.websocket;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
@RequiredArgsConstructor
public class ScreenWebSocketHandler extends TextWebSocketHandler {

    private final ScreenStateHolder holder;
    private final Set<WebSocketSession> sessions = ConcurrentHashMap.newKeySet();

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        // 新连接先发最新快照，避免页面等待下一次5秒定时推送
        sessions.add(session);
        send(session, holder.snapshot());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        // 心跳：前端ping -> 后端pong，便于探活
        if ("ping".equalsIgnoreCase(message.getPayload())) {
            send(session, "{\"type\":\"pong\",\"ts\":" + System.currentTimeMillis() + "}");
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        sessions.remove(session);
        try {
            session.close();
        } catch (IOException ignored) {
        }
    }

    public boolean hasSessions() {
        return !sessions.isEmpty();
    }

    public void broadcast(String message) {
        // 一推多：把同一份快照广播给所有在线大屏
        for (WebSocketSession session : sessions) {
            send(session, message);
        }
    }

    private void send(WebSocketSession session, String message) {
        if (session == null || !session.isOpen()) {
            return;
        }
        synchronized (session) {
            try {
                session.sendMessage(new TextMessage(message));
            } catch (IOException e) {
                sessions.remove(session);
            }
        }
    }
}
