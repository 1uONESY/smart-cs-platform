package com.luonesy.cs.websocket;

import com.luonesy.cs.chat.ChatService;
import com.luonesy.cs.config.ChatProperties;
import com.luonesy.cs.util.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

/**
 * 聊天长连接处理器。
 *
 * 三个高频考点都在这里：
 * 1. 会话池：ConcurrentMap 管理连接，key 同时有 wsSessionId 和业务 sessionId
 * 2. 心跳：定时 ping，超时未活跃则主动 close（NAT/Nginx 断连不一定触发 onClose）
 * 3. 并发写：同一个 WebSocketSession 多线程写会抛异常，发送必须 synchronized
 */
@Component
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHandler.class);

    private final ChatService chatService;
    private final ChatProperties props;

    /** 业务会话 id -> 连接 */
    private final ConcurrentMap<String, WsConn> bySessionId = new ConcurrentHashMap<>();
    /** WebSocket 层 session id -> 连接（消息到达时反查） */
    private final ConcurrentMap<String, WsConn> byWsId = new ConcurrentHashMap<>();

    public ChatWebSocketHandler(ChatService chatService, ChatProperties props) {
        this.chatService = chatService;
        this.props = props;
    }

    static final class WsConn {
        final String sessionId;
        final WebSocketSession ws;
        final long userId;
        final String username;
        final String role;
        volatile long lastActive = System.currentTimeMillis();

        WsConn(String sessionId, WebSocketSession ws, long userId, String username, String role) {
            this.sessionId = sessionId;
            this.ws = ws;
            this.userId = userId;
            this.username = username;
            this.role = role;
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Object uid = session.getAttributes().get("userId");
        Object name = session.getAttributes().get("username");
        Object role = session.getAttributes().get("role");
        String sessionId = UUID.randomUUID().toString().replace("-", "");
        WsConn conn = new WsConn(sessionId, session,
                uid == null ? 0L : ((Number) uid).longValue(),
                name == null ? "unknown" : name.toString(),
                role == null ? "USER" : role.toString());
        bySessionId.put(sessionId, conn);
        byWsId.put(session.getId(), conn);
        log.info("WS 建立 sessionId={} user={} 当前在线={}", sessionId, conn.username, bySessionId.size());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sessionId", sessionId);
        data.put("username", conn.username);
        data.put("role", conn.role);
        sendEvent(conn, "ready", data);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        WsConn conn = byWsId.get(session.getId());
        if (conn == null) {
            return;
        }
        conn.lastActive = System.currentTimeMillis();
        String payload = message.getPayload();
        String type = JsonUtil.getString(payload, "type");
        if (type == null) {
            type = "message";
        }
        switch (type) {
            case "ping" -> sendEvent(conn, "pong", Map.of("ts", System.currentTimeMillis()));
            case "pong" -> {
                // 心跳回执，lastActive 已在上面刷新
            }
            case "message" -> handleUserMessage(conn, JsonUtil.getString(payload, "content"));
            default -> sendEvent(conn, "error", Map.of("message", "未知消息类型: " + type));
        }
    }

    private void handleUserMessage(WsConn conn, String content) {
        if (content == null || content.isBlank()) {
            return;
        }
        // 生成是阻塞的（等大模型 token），必须扔到独立线程，不能占住 WS IO 线程
        Thread.startVirtualThread(() -> {
            try {
                chatService.stream(conn.sessionId, conn.userId, content,
                        delta -> sendEvent(conn, "delta", Map.of("content", delta)),
                        () -> sendEvent(conn, "done", Map.of()),
                        err -> sendEvent(conn, "error", Map.of("message", err == null ? "生成失败" : err)));
            } catch (Exception e) {
                log.warn("生成失败 sessionId={}", conn.sessionId, e);
                sendEvent(conn, "error", Map.of("message", "服务异常，请稍后再试"));
            }
        });
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        WsConn conn = byWsId.remove(session.getId());
        if (conn != null) {
            // 连接断了就别让上游大模型继续生成，白烧 token
            chatService.cancel(conn.sessionId);
            bySessionId.remove(conn.sessionId);
            log.info("WS 关闭 sessionId={} code={} 剩余在线={}", conn.sessionId, status.getCode(), bySessionId.size());
        }
    }

    /**
     * 心跳巡检：到点 ping，超过空闲阈值直接关闭。
     * 注意：客户端掉线时 Tomcat 未必立刻感知，靠这里兜底回收连接。
     */
    @Scheduled(fixedDelayString = "${chat.heartbeat-seconds:25}", timeUnit = TimeUnit.SECONDS)
    public void heartbeat() {
        long now = System.currentTimeMillis();
        long idleTimeout = props.idleTimeoutSeconds() * 1000L;
        for (WsConn conn : bySessionId.values()) {
            if (!conn.ws.isOpen()) {
                continue;
            }
            if (now - conn.lastActive > idleTimeout) {
                log.info("心跳超时，关闭 sessionId={}", conn.sessionId);
                try {
                    conn.ws.close(CloseStatus.SESSION_NOT_RELIABLE);
                } catch (Exception ignored) {
                }
                continue;
            }
            sendEvent(conn, "ping", Map.of("ts", now));
        }
    }

    /** 供转人工等场景按业务会话发消息 */
    public boolean sendToSession(String sessionId, String type, Map<String, Object> data) {
        WsConn conn = bySessionId.get(sessionId);
        if (conn == null) {
            return false;
        }
        sendEvent(conn, type, data);
        return true;
    }

    public boolean isOnline(String sessionId) {
        WsConn conn = bySessionId.get(sessionId);
        return conn != null && conn.ws.isOpen();
    }

    public int onlineCount() {
        return bySessionId.size();
    }

    private void sendEvent(WsConn conn, String type, Map<String, Object> data) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", type);
        msg.putAll(data);
        sendRaw(conn.ws, JsonUtil.toJson(msg));
    }

    /**
     * 并发写串行化：WebSocketSession 不是线程安全的，
     * 多个线程（大模型回调线程 + 心跳线程）同时 sendMessage 会抛 IllegalStateException。
     */
    private void sendRaw(WebSocketSession ws, String json) {
        if (!ws.isOpen()) {
            return;
        }
        synchronized (ws) {
            try {
                ws.sendMessage(new TextMessage(json));
            } catch (Exception e) {
                log.debug("发送失败: {}", e.getMessage());
            }
        }
    }
}
