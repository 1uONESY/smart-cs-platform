package com.luonesy.cs.chat;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/**
 * 会话与消息的落库：Redis 只是 30 分钟热窗口，MySQL 持久化完整历史。
 * 坐席接单回放、工单溯源都从 chat_message 查，不依赖 Redis 窗口。
 */
@Repository
public class ChatMessageRepository {

    private final JdbcTemplate jdbc;

    public ChatMessageRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertSession(String sessionId, long userId) {
        jdbc.update("INSERT INTO chat_session(id, user_id, status) VALUES (?, ?, 'BOT')",
                sessionId, userId);
    }

    public void updateSessionStatus(String sessionId, String status) {
        jdbc.update("UPDATE chat_session SET status = ? WHERE id = ?", status, sessionId);
    }

    public void insertMessage(String sessionId, String role, String content) {
        jdbc.update("INSERT INTO chat_message(session_id, role, content) VALUES (?, ?, ?)",
                sessionId, role, content);
    }

    public List<Map<String, Object>> listMessages(String sessionId) {
        return jdbc.queryForList(
                "SELECT role, content FROM chat_message WHERE session_id = ? ORDER BY id", sessionId);
    }
}
