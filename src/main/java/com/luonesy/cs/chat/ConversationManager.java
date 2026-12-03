package com.luonesy.cs.chat;

import com.luonesy.cs.config.ChatProperties;
import com.luonesy.cs.util.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 会话上下文：Redis 存对话历史 + 意图状态 + 槽位，30 分钟过期。
 *
 * 为什么放 Redis 而不是内存 Map：多实例部署时上下文要共享，且重启不丢；
 * 滑动窗口只保留最近 N 轮，控制 token 消耗。
 */
@Service
public class ConversationManager {

    private static final Logger log = LoggerFactory.getLogger(ConversationManager.class);
    private static final String HIST_PREFIX = "cs:hist:";
    private static final String STATE_PREFIX = "cs:state:";

    private final StringRedisTemplate redis;
    private final ChatProperties props;
    private final ChatMessageRepository chatMessageRepository;

    public ConversationManager(StringRedisTemplate redis, ChatProperties props,
                               ChatMessageRepository chatMessageRepository) {
        this.redis = redis;
        this.props = props;
        this.chatMessageRepository = chatMessageRepository;
    }

    public record Msg(String role, String content) {
    }

    public List<Msg> history(String sessionId) {
        try {
            List<String> raw = redis.opsForList().range(HIST_PREFIX + sessionId, 0, -1);
            if (raw == null || raw.isEmpty()) {
                return List.of();
            }
            List<Msg> list = new ArrayList<>(raw.size());
            for (String item : raw) {
                String role = JsonUtil.getString(item, "role");
                String content = JsonUtil.getString(item, "content");
                if (role != null && content != null) {
                    list.add(new Msg(role, content));
                }
            }
            return list;
        } catch (Exception e) {
            log.warn("读取会话历史失败 sessionId={}: {}", sessionId, e.getMessage());
            return List.of();
        }
    }

    public void append(String sessionId, String role, String content) {
        // 落库：Redis 是热窗口，MySQL 持久化完整历史；独立 try 保证 DB 故障不影响聊天
        try {
            chatMessageRepository.insertMessage(sessionId, role, content);
        } catch (Exception e) {
            log.warn("消息落库失败 sessionId={}: {}", sessionId, e.getMessage());
        }
        try {
            String key = HIST_PREFIX + sessionId;
            Map<String, String> msg = new LinkedHashMap<>();
            msg.put("role", role);
            msg.put("content", content);
            redis.opsForList().rightPush(key, JsonUtil.toJson(msg));
            // 只保留最近 N 轮（N 轮 = 2N 条消息）
            redis.opsForList().trim(key, -2L * props.historyMaxTurns(), -1);
            redis.expire(key, Duration.ofMinutes(props.sessionTtlMinutes()));
        } catch (Exception e) {
            log.warn("写入会话历史失败 sessionId={}: {}", sessionId, e.getMessage());
        }
    }

    public Map<String, String> state(String sessionId) {
        try {
            Map<Object, Object> entries = redis.opsForHash().entries(STATE_PREFIX + sessionId);
            Map<String, String> result = new HashMap<>();
            entries.forEach((k, v) -> result.put(String.valueOf(k), String.valueOf(v)));
            return result;
        } catch (Exception e) {
            return Map.of();
        }
    }

    public void putState(String sessionId, Map<String, String> values) {
        try {
            String key = STATE_PREFIX + sessionId;
            redis.opsForHash().putAll(key, values);
            redis.expire(key, Duration.ofMinutes(props.sessionTtlMinutes()));
        } catch (Exception e) {
            log.warn("写会话状态失败 sessionId={}: {}", sessionId, e.getMessage());
        }
    }

    public void clearState(String sessionId) {
        try {
            redis.delete(STATE_PREFIX + sessionId);
        } catch (Exception ignored) {
        }
    }

    public void clearAll(String sessionId) {
        try {
            redis.delete(List.of(HIST_PREFIX + sessionId, STATE_PREFIX + sessionId));
        } catch (Exception ignored) {
        }
    }
}
