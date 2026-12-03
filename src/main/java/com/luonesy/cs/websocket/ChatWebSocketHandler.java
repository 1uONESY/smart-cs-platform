package com.luonesy.cs.websocket;

import com.luonesy.cs.chat.ChatMessageRepository;
import com.luonesy.cs.chat.ChatService;
import com.luonesy.cs.chat.ConversationManager;
import com.luonesy.cs.config.ChatProperties;
import com.luonesy.cs.filter.SensitiveWordFilter;
import com.luonesy.cs.transfer.TicketService;
import com.luonesy.cs.transfer.TransferRequestEvent;
import com.luonesy.cs.util.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

/**
 * 聊天长连接处理器，同时承载两种角色：
 * - USER：走机器人对话，必要时转人工
 * - AGENT：订阅坐席队列、接单、与用户互发消息
 *
 * 三个高频考点：
 * 1. 会话池：ConcurrentMap 管理连接（用户 + 坐席两套）
 * 2. 心跳：定时 ping，超时主动 close（NAT/Nginx 断连不一定触发 onClose）
 * 3. 并发写：同一 WebSocketSession 多线程写会抛异常，发送必须 synchronized
 */
@Component
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHandler.class);

    private final ChatService chatService;
    private final ChatProperties props;
    private final ConversationManager conversation;
    private final TicketService ticketService;
    private final SensitiveWordFilter sensitiveWordFilter;
    private final ChatMessageRepository chatMessageRepository;

    /** 业务会话 id -> 用户连接 */
    private final ConcurrentMap<String, WsConn> bySessionId = new ConcurrentHashMap<>();
    /** WebSocket session id -> 用户连接 */
    private final ConcurrentMap<String, WsConn> byWsId = new ConcurrentHashMap<>();
    /** WebSocket session id -> 坐席连接 */
    private final ConcurrentMap<String, WsConn> agentConns = new ConcurrentHashMap<>();
    /** 业务会话 id -> 会话状态 */
    private final ConcurrentMap<String, SessionState> states = new ConcurrentHashMap<>();

    public ChatWebSocketHandler(ChatService chatService, ChatProperties props,
                                ConversationManager conversation, TicketService ticketService,
                                SensitiveWordFilter sensitiveWordFilter,
                                ChatMessageRepository chatMessageRepository) {
        this.chatService = chatService;
        this.props = props;
        this.conversation = conversation;
        this.ticketService = ticketService;
        this.sensitiveWordFilter = sensitiveWordFilter;
        this.chatMessageRepository = chatMessageRepository;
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

    static final class SessionState {
        final String sessionId;
        final long userId;
        final String userName;
        volatile String status = "BOT";   // BOT / WAITING / HUMAN / CLOSED
        volatile String agentWsId;
        volatile long ticketId = -1;
        volatile long waitingSince;
        volatile String summary = "";

        SessionState(String sessionId, long userId, String userName) {
            this.sessionId = sessionId;
            this.userId = userId;
            this.userName = userName;
        }
    }

    // ==================== 连接生命周期 ====================

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Map<String, Object> attrs = session.getAttributes();
        long uid = attrs.get("userId") == null ? 0L : ((Number) attrs.get("userId")).longValue();
        String name = attrs.get("username") == null ? "unknown" : attrs.get("username").toString();
        String role = attrs.get("role") == null ? "USER" : attrs.get("role").toString();
        String sessionId = UUID.randomUUID().toString().replace("-", "");

        WsConn conn = new WsConn(sessionId, session, uid, name, role);
        if ("AGENT".equals(role) || "ADMIN".equals(role)) {
            agentConns.put(session.getId(), conn);
            log.info("坐席上线 {} 当前坐席数={}", name, agentConns.size());
            sendEvent(conn, "ready", Map.of("sessionId", sessionId, "username", name, "role", "AGENT"));
            sendQueue(conn);
            return;
        }

        bySessionId.put(sessionId, conn);
        byWsId.put(session.getId(), conn);
        states.put(sessionId, new SessionState(sessionId, uid, name));
        chatMessageRepository.insertSession(sessionId, uid);
        log.info("用户连接 sessionId={} user={} 当前在线={}", sessionId, name, bySessionId.size());
        sendEvent(conn, "ready", Map.of("sessionId", sessionId, "username", name, "role", "USER"));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        WsConn agent = agentConns.remove(session.getId());
        if (agent != null) {
            log.info("坐席下线 {} 剩余={}", agent.username, agentConns.size());
            return;
        }
        WsConn conn = byWsId.remove(session.getId());
        if (conn != null) {
            chatService.cancel(conn.sessionId);
            bySessionId.remove(conn.sessionId);
            SessionState st = states.get(conn.sessionId);
            if (st != null && "HUMAN".equals(st.status)) {
                WsConn agentConn = agentConns.get(st.agentWsId);
                if (agentConn != null) {
                    sendEvent(agentConn, "user_left", Map.of("sessionId", st.sessionId, "userName", st.userName));
                }
            }
            log.info("用户断开 sessionId={} code={} 剩余在线={}", conn.sessionId, status.getCode(), bySessionId.size());
        }
    }

    // ==================== 消息分发 ====================

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String payload = message.getPayload();
        WsConn agent = agentConns.get(session.getId());
        if (agent != null) {
            agent.lastActive = System.currentTimeMillis();
            handleAgentMessage(agent, payload);
            return;
        }
        WsConn conn = byWsId.get(session.getId());
        if (conn == null) {
            return;
        }
        conn.lastActive = System.currentTimeMillis();
        String type = JsonUtil.getString(payload, "type");
        if (type == null) {
            type = "message";
        }
        switch (type) {
            case "ping" -> sendEvent(conn, "pong", Map.of("ts", System.currentTimeMillis()));
            case "pong" -> {
            }
            case "message" -> handleUserMessage(conn, JsonUtil.getString(payload, "content"));
            default -> sendEvent(conn, "error", Map.of("message", "未知消息类型: " + type));
        }
    }

    private void handleUserMessage(WsConn conn, String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            return;
        }
        // 用户输入先过一遍敏感词，命中就屏蔽并提示
        String filtered = rawContent;
        if (sensitiveWordFilter.contains(rawContent)) {
            filtered = sensitiveWordFilter.filter(rawContent);
            sendEvent(conn, "system", Map.of("content", "消息里包含不当内容，已自动屏蔽"));
        }
        final String content = filtered;
        SessionState st = states.get(conn.sessionId);

        // 已接入人工：直接转发给坐席，不再经过机器人
        if (st != null && "HUMAN".equals(st.status)) {
            conversation.append(conn.sessionId, "user", content);
            sendEvent(conn, "routed", Map.of());
            WsConn agentConn = agentConns.get(st.agentWsId);
            if (agentConn != null) {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("sessionId", st.sessionId);
                data.put("userName", st.userName);
                data.put("content", content);
                sendEvent(agentConn, "user_message", data);
            } else {
                sendEvent(conn, "system", Map.of("content", "坐席暂时离线，消息已记录，请稍候…"));
            }
            return;
        }

        if (st != null && "WAITING".equals(st.status)) {
            conversation.append(conn.sessionId, "user", content);
            sendEvent(conn, "routed", Map.of());
            sendEvent(conn, "system", Map.of("content", "你前面还有排队，坐席接入后会第一时间回复，请稍等～"));
            return;
        }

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

    private void handleAgentMessage(WsConn agent, String payload) {
        String type = JsonUtil.getString(payload, "type");
        String targetSession = JsonUtil.getString(payload, "sessionId");
        if (type == null) {
            return;
        }
        switch (type) {
            case "ping" -> sendEvent(agent, "pong", Map.of("ts", System.currentTimeMillis()));
            case "pong" -> {
            }
            case "accept" -> acceptSession(agent, targetSession);
            case "message" -> agentSendMessage(agent, targetSession, JsonUtil.getString(payload, "content"));
            case "close" -> closeSession(agent, targetSession);
            case "queue" -> sendQueue(agent);
            default -> sendEvent(agent, "error", Map.of("message", "未知消息类型: " + type));
        }
    }

    // ==================== 转人工流程 ====================

    /** 对话服务判断该转人工时发事件，这里负责工单、排队、通知 */
    @EventListener
    public void onTransferRequest(TransferRequestEvent event) {
        SessionState st = states.get(event.sessionId());
        if (st == null || "HUMAN".equals(st.status) || "WAITING".equals(st.status)) {
            return;
        }
        String summary = buildSummary(event.sessionId());
        long ticketId = ticketService.create(event.sessionId(), event.userId(), "HUMAN_TRANSFER", summary);
        st.summary = summary;
        st.ticketId = ticketId;
        st.status = "WAITING";
        st.waitingSince = System.currentTimeMillis();
        chatMessageRepository.updateSessionStatus(event.sessionId(), "WAITING");
        log.info("转人工 sessionId={} reason={} ticket={}", event.sessionId(), event.reason(), ticketId);

        WsConn userConn = bySessionId.get(event.sessionId());
        if (userConn != null) {
            sendEvent(userConn, "system", Map.of("content",
                    "好的，正在为你转接人工坐席（工单 #" + ticketId + "），请稍候…"));
        }
        broadcastQueue();
    }

    private void acceptSession(WsConn agent, String sessionId) {
        SessionState st = states.get(sessionId);
        if (st == null || !"WAITING".equals(st.status)) {
            sendEvent(agent, "error", Map.of("message", "该会话已被接走或不存在"));
            return;
        }
        st.agentWsId = agent.ws.getId();
        st.status = "HUMAN";
        chatMessageRepository.updateSessionStatus(sessionId, "HUMAN");
        if (st.ticketId > 0) {
            ticketService.assign(st.ticketId, agent.userId);
        }
        log.info("坐席接单 agent={} sessionId={}", agent.username, sessionId);

        WsConn userConn = bySessionId.get(sessionId);
        if (userConn != null) {
            sendEvent(userConn, "agent_joined", Map.of(
                    "agentName", agent.username, "ticketId", st.ticketId));
            sendEvent(userConn, "system", Map.of("content",
                    "坐席「" + agent.username + "」已接入，直接说你的问题就行～"));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("sessionId", sessionId);
        data.put("userName", st.userName);
        data.put("ticketId", st.ticketId);
        data.put("history", buildHistoryText(sessionId));
        sendEvent(agent, "session_joined", data);
        broadcastQueue();
    }

    private void agentSendMessage(WsConn agent, String sessionId, String content) {
        SessionState st = states.get(sessionId);
        if (st == null || content == null || content.isBlank()) {
            return;
        }
        conversation.append(sessionId, "assistant", content);
        WsConn userConn = bySessionId.get(sessionId);
        if (userConn != null) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("content", content);
            data.put("agentName", agent.username);
            sendEvent(userConn, "agent", data);
        } else {
            sendEvent(agent, "system", Map.of("content", "用户已离线，消息未送达"));
        }
    }

    private void closeSession(WsConn agent, String sessionId) {
        SessionState st = states.get(sessionId);
        if (st == null) {
            return;
        }
        st.status = "CLOSED";
        chatMessageRepository.updateSessionStatus(sessionId, "CLOSED");
        if (st.ticketId > 0) {
            ticketService.updateStatus(st.ticketId, TicketService.RESOLVED);
        }
        WsConn userConn = bySessionId.get(sessionId);
        if (userConn != null) {
            sendEvent(userConn, "closed", Map.of("content", "本次会话已结束，感谢你的咨询～"));
        }
        sendEvent(agent, "session_closed", Map.of("sessionId", sessionId, "ticketId", st.ticketId));
        log.info("会话关闭 sessionId={} ticket={}", sessionId, st.ticketId);
        broadcastQueue();
    }

    private String buildSummary(String sessionId) {
        List<ConversationManager.Msg> history = conversation.history(sessionId);
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, history.size() - 6);
        for (int i = from; i < history.size(); i++) {
            ConversationManager.Msg m = history.get(i);
            sb.append("assistant".equals(m.role()) ? "客服：" : "用户：")
                    .append(m.content().replace('\n', ' ')).append("\n");
        }
        String s = sb.toString().trim();
        return s.length() > 500 ? s.substring(0, 500) + "…" : s;
    }

    private String buildHistoryText(String sessionId) {
        List<Map<String, Object>> messages = chatMessageRepository.listMessages(sessionId);
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> m : messages) {
            String role = String.valueOf(m.get("role"));
            String content = String.valueOf(m.get("content"));
            sb.append("assistant".equals(role) ? "客服：" : "用户：")
                    .append(content).append("\n");
        }
        return sb.toString();
    }

    // ==================== 队列与心跳 ====================

    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
    public void pushQueue() {
        if (!agentConns.isEmpty()) {
            broadcastQueue();
        }
    }

    private void broadcastQueue() {
        for (WsConn agent : agentConns.values()) {
            sendQueue(agent);
        }
    }

    private void sendQueue(WsConn agent) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (SessionState s : states.values()) {
            if (!"WAITING".equals(s.status)) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sessionId", s.sessionId);
            m.put("userName", s.userName);
            m.put("ticketId", s.ticketId);
            m.put("summary", s.summary);
            m.put("waitingSeconds", (System.currentTimeMillis() - s.waitingSince) / 1000);
            list.add(m);
        }
        sendEvent(agent, "queue", Map.of("sessions", list));
    }

    @Scheduled(fixedDelayString = "${chat.heartbeat-seconds:25}", timeUnit = TimeUnit.SECONDS)
    public void heartbeat() {
        long now = System.currentTimeMillis();
        long idleTimeout = props.idleTimeoutSeconds() * 1000L;
        for (WsConn conn : bySessionId.values()) {
            checkAndPing(conn, now, idleTimeout);
        }
        for (WsConn conn : agentConns.values()) {
            checkAndPing(conn, now, idleTimeout);
        }
    }

    private void checkAndPing(WsConn conn, long now, long idleTimeout) {
        if (!conn.ws.isOpen()) {
            return;
        }
        if (now - conn.lastActive > idleTimeout) {
            log.info("心跳超时，关闭 {}", conn.username);
            try {
                conn.ws.close(CloseStatus.SESSION_NOT_RELIABLE);
            } catch (Exception ignored) {
            }
            return;
        }
        sendEvent(conn, "ping", Map.of("ts", now));
    }

    // ==================== 发送 ====================

    public boolean sendToSession(String sessionId, String type, Map<String, Object> data) {
        WsConn conn = bySessionId.get(sessionId);
        if (conn == null) {
            return false;
        }
        sendEvent(conn, type, data);
        return true;
    }

    public int onlineCount() {
        return bySessionId.size();
    }

    public int agentCount() {
        return agentConns.size();
    }

    private void sendEvent(WsConn conn, String type, Map<String, Object> data) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", type);
        msg.putAll(data);
        sendRaw(conn.ws, JsonUtil.toJson(msg));
    }

    /** 并发写串行化：WebSocketSession 非线程安全，多线程同时写会抛 IllegalStateException */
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
