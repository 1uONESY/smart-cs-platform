package com.luonesy.cs.transfer;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;

/**
 * 工单：转人工时自动创建，状态流转 待处理 → 处理中 → 已解决 → 已关闭。
 */
@Service
public class TicketService {

    public static final String PENDING = "PENDING";
    public static final String PROCESSING = "PROCESSING";
    public static final String RESOLVED = "RESOLVED";
    public static final String CLOSED = "CLOSED";

    private final JdbcTemplate jdbc;

    public TicketService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long create(String sessionId, long userId, String type, String summary) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(conn -> {
            PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO ticket(session_id, user_id, type, summary, status) VALUES (?, ?, ?, ?, ?)",
                    PreparedStatement.RETURN_GENERATED_KEYS);
            ps.setString(1, sessionId);
            ps.setLong(2, userId);
            ps.setString(3, type);
            ps.setString(4, summary);
            ps.setString(5, PENDING);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? -1 : key.longValue();
    }

    public void assign(long ticketId, long agentId) {
        jdbc.update("UPDATE ticket SET agent_id = ?, status = ? WHERE id = ?",
                agentId, PROCESSING, ticketId);
    }

    public void updateStatus(long ticketId, String status) {
        jdbc.update("UPDATE ticket SET status = ? WHERE id = ?", status, ticketId);
    }

    public void closeBySession(String sessionId, String status) {
        jdbc.update("UPDATE ticket SET status = ? WHERE session_id = ? AND status NOT IN (?, ?)",
                status, sessionId, RESOLVED, CLOSED);
    }

    public List<Map<String, Object>> listByStatus(String status) {
        return jdbc.queryForList(
                "SELECT id, session_id, user_id, agent_id, type, summary, status, created_at " +
                        "FROM ticket WHERE status = ? ORDER BY id DESC LIMIT 50", status);
    }

    public List<Map<String, Object>> listAll() {
        return jdbc.queryForList(
                "SELECT id, session_id, user_id, agent_id, type, summary, status, created_at " +
                        "FROM ticket ORDER BY id DESC LIMIT 50");
    }
}
